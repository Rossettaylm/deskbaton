use std::sync::Mutex;
use std::time::Duration;

use baton_core::ports::{AwakeGuard, PowerControl};
use baton_core::{Error, Result};
use windows::Win32::Foundation::{CloseHandle, HANDLE};
use windows::Win32::System::Power::{
    ES_DISPLAY_REQUIRED, ES_SYSTEM_REQUIRED, PowerClearRequest, PowerCreateRequest,
    PowerRequestSystemRequired, PowerSetRequest, SetThreadExecutionState,
};
use windows::Win32::System::Threading::{
    POWER_REQUEST_CONTEXT_SIMPLE_STRING, REASON_CONTEXT, REASON_CONTEXT_0,
};
use windows::core::w;

use crate::switch::SharedSwitch;

/// 拦住系统睡眠；显示输出由共用屏另一台电脑负责，不额外要求显示器常亮。
pub struct WinPower;

/// PowerRequest 句柄是进程内对象，经 Mutex 串行访问。
struct Request(HANDLE);

// SAFETY: 只经 `REQUEST` 这把锁读写，跨线程传递句柄值本身。
unsafe impl Send for Request {}
// SAFETY: 同上，从不在锁外同时使用。
unsafe impl Sync for Request {}

static REQUEST: Mutex<Option<Request>> = Mutex::new(None);
static STAY_AWAKE: SharedSwitch = SharedSwitch::new(begin, end);

impl PowerControl for WinPower {
    fn stay_awake(&self, duration: Duration) -> Result<AwakeGuard> {
        if duration.is_zero() {
            return Ok(AwakeGuard::noop());
        }
        STAY_AWAKE.hold(duration)
    }

    fn wake_display(&self) -> Result<()> {
        // SAFETY: 只传标志位；不带 ES_CONTINUOUS，只重置一次空闲计时，不改变持续状态。
        let previous = unsafe { SetThreadExecutionState(ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED) };
        if previous.0 == 0 {
            return Err(Error::Power("点亮显示失败".into()));
        }
        Ok(())
    }

    fn sleep_protected(&self) -> bool {
        STAY_AWAKE.is_on()
    }

    fn request_sleep(&self) -> Result<()> {
        if self.sleep_protected() {
            return Err(Error::Power("正在保持唤醒".into()));
        }
        suspend().map_err(|e| Error::Power(format!("请求睡眠失败：{e}")))
    }

    fn restore_sleep(&self) -> Result<()> {
        Ok(())
    }
}

fn suspend() -> windows::core::Result<()> {
    use windows::Win32::Foundation::{ERROR_NOT_ALL_ASSIGNED, GetLastError, LUID};
    use windows::Win32::Security::{
        AdjustTokenPrivileges, ImpersonateSelf, LUID_AND_ATTRIBUTES, LookupPrivilegeValueW,
        RevertToSelf, SE_PRIVILEGE_ENABLED, SE_SHUTDOWN_NAME, SecurityImpersonation,
        TOKEN_ADJUST_PRIVILEGES, TOKEN_PRIVILEGES,
    };
    use windows::Win32::System::Power::SetSuspendState;
    use windows::Win32::System::Threading::{GetCurrentThread, OpenThreadToken};

    let mut luid = LUID::default();
    // SAFETY: 常量名称有静态生命周期，luid 在调用期间可写。仅调整当前线程的临时令牌。
    unsafe {
        LookupPrivilegeValueW(None, SE_SHUTDOWN_NAME, &mut luid)?;
        ImpersonateSelf(SecurityImpersonation)?;
    }
    let mut token = HANDLE::default();
    let mut operation = || -> windows::core::Result<()> {
        let privileges = TOKEN_PRIVILEGES {
            PrivilegeCount: 1,
            Privileges: [LUID_AND_ATTRIBUTES {
                Luid: luid,
                Attributes: SE_PRIVILEGE_ENABLED,
            }],
        };
        // SAFETY: 令牌只供本线程使用，结构体包含且仅包含一个有效条目。保留全部唤醒源。
        unsafe {
            OpenThreadToken(
                GetCurrentThread(),
                TOKEN_ADJUST_PRIVILEGES,
                true,
                &mut token,
            )?;
            AdjustTokenPrivileges(token, false, Some(&privileges), 0, None, None)?;
            if GetLastError() == ERROR_NOT_ALL_ASSIGNED || !SetSuspendState(false, false, false) {
                return Err(windows::core::Error::from_thread());
            }
        }
        Ok(())
    };
    let result = operation();
    // SAFETY: 已模拟本进程身份，所有错误路径均恢复线程令牌，只关闭成功打开的句柄。
    unsafe {
        if !token.is_invalid() {
            let _ = CloseHandle(token);
        }
        RevertToSelf()?;
    }
    result
}

fn begin() -> Result<()> {
    let context = REASON_CONTEXT {
        Version: 0,
        Flags: POWER_REQUEST_CONTEXT_SIMPLE_STRING,
        Reason: REASON_CONTEXT_0 {
            SimpleReasonString: windows::core::PWSTR(w!("DeskBaton").as_ptr().cast_mut()),
        },
    };
    // SAFETY: context 只在本次调用有效；字符串是程序生命周期内的字面量。
    let handle = unsafe { PowerCreateRequest(&raw const context) }
        .map_err(|e| Error::Power(format!("无法创建唤醒请求：{e}")))?;
    // SAFETY: handle 刚由 PowerCreateRequest 返回。
    if let Err(e) = unsafe { PowerSetRequest(handle, PowerRequestSystemRequired) } {
        // SAFETY: 尚未交给其它代码，失败则关掉。
        unsafe {
            let _ = CloseHandle(handle);
        }
        return Err(Error::Power(format!("无法阻止系统睡眠：{e}")));
    }
    *lock() = Some(Request(handle));
    Ok(())
}

fn end() {
    let Some(Request(handle)) = lock().take() else {
        return;
    };
    // SAFETY: handle 由 begin 创建且尚未关闭。
    unsafe {
        let _ = PowerClearRequest(handle, PowerRequestSystemRequired);
        let _ = CloseHandle(handle);
    }
}

fn lock() -> std::sync::MutexGuard<'static, Option<Request>> {
    REQUEST.lock().unwrap_or_else(|e| e.into_inner())
}

pub(super) fn device_status() -> baton_core::state::DeviceStatus {
    use windows::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
    let mut status = baton_core::state::DeviceStatus {
        locked: session_locked(),
        ..Default::default()
    };
    let mut power = SYSTEM_POWER_STATUS::default();
    // SAFETY: 指针在调用期间指向可写的 SYSTEM_POWER_STATUS。
    if unsafe { GetSystemPowerStatus(&mut power) }.is_ok() {
        status.ac = match power.ACLineStatus {
            0 => Some(false),
            1 => Some(true),
            _ => None,
        };
        // 255 表示未知，位 7 表示未安装系统电池。
        if power.BatteryFlag != 255 && power.BatteryFlag & 128 == 0 {
            status.battery = (power.BatteryLifePercent <= 100).then_some(power.BatteryLifePercent);
            status.charging = Some(power.BatteryFlag & 8 != 0);
        }
    }
    status
}

fn session_locked() -> Option<bool> {
    use windows::Win32::System::RemoteDesktop::{
        WTS_CURRENT_SESSION, WTS_SESSIONSTATE_LOCK, WTS_SESSIONSTATE_UNLOCK, WTSFreeMemory,
        WTSINFOEXW, WTSQuerySessionInformationW, WTSSessionInfoEx,
    };
    let mut ptr = windows::core::PWSTR::null();
    let mut size = 0;
    // SAFETY: 查询本进程所在会话，两个输出参数在调用期间有效。
    unsafe {
        WTSQuerySessionInformationW(
            None,
            WTS_CURRENT_SESSION,
            WTSSessionInfoEx,
            &mut ptr,
            &mut size,
        )
    }
    .ok()?;
    if ptr.is_null() {
        return None;
    }
    // SAFETY: WTS 为该类查询返回 WTSINFOEXW，先核对长度和联合体层级，复制标志后释放一次。
    let flag = unsafe {
        let info = ptr.0.cast::<WTSINFOEXW>();
        let value = (size as usize >= size_of::<WTSINFOEXW>() && (*info).Level == 1)
            .then(|| (*info).Data.WTSInfoExLevel1.SessionFlags as u32);
        WTSFreeMemory(ptr.0.cast());
        value
    };
    match flag? {
        WTS_SESSIONSTATE_LOCK => Some(true),
        WTS_SESSIONSTATE_UNLOCK => Some(false),
        _ => None,
    }
}
