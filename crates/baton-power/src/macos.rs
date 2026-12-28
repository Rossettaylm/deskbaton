use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::mpsc::{self, RecvTimeoutError, Sender};
use std::sync::{Mutex, Once};
use std::thread;
use std::time::Duration;

use baton_core::event::Event;
use baton_core::ports::{AwakeGuard, PowerControl};
use baton_core::{Error, Result};
use baton_macos_sys as sys;

use crate::sleep_helper;
use crate::switch::SharedSwitch;
use crate::wake_reason::WakeWatch;

static WAKE_TX: Mutex<Option<Sender<(bool, i64)>>> = Mutex::new(None);
static WATCH: Once = Once::new();

static STAY_AWAKE: SharedSwitch = SharedSwitch::new(begin, end);

/// 合盖 MacBook 的睡眠控制：经 sudoers 规则置 `SleepDisabled`，并持有防空闲睡眠与防显示器睡眠断言。
pub struct MacPower;

/// IOKit 在专用线程的 CFRunLoop 上调用；只向通道发信号。
unsafe extern "C" fn on_power_change(sleeping: i32, stamp: i64) {
    if let Ok(guard) = WAKE_TX.lock()
        && let Some(tx) = guard.as_ref()
    {
        let _ = tx.send((sleeping != 0, stamp));
    }
}

pub(crate) fn spawn_network_wake_watch(events: Sender<Event>) {
    let (tx, rx) = mpsc::channel();
    *WAKE_TX.lock().unwrap_or_else(|e| e.into_inner()) = Some(tx);
    WATCH.call_once(|| {
        thread::spawn(|| {
            // SAFETY: 回调只向通道发信号，进程内只有一个 IOKit 订阅。
            let rc = unsafe { sys::deskbaton_watch_wake(Some(on_power_change)) };
            if rc != sys::OK {
                log::warn!("无法订阅系统唤醒：原生错误码 {rc}");
            }
        });
    });
    thread::spawn(move || {
        while let Ok((sleeping, stamp)) = rx.recv() {
            if !sleeping {
                continue;
            }
            let mut watch = WakeWatch(stamp);
            loop {
                let (finished, stamp) = match rx.recv_timeout(Duration::from_secs(1)) {
                    Ok((true, baseline)) => {
                        watch = WakeWatch(baseline);
                        continue;
                    }
                    Ok((false, stamp)) => (true, stamp),
                    Err(RecvTimeoutError::Disconnected) => return,
                    // SAFETY: 无参数，返回内核最近一次唤醒时间或 -1。
                    Err(RecvTimeoutError::Timeout) => {
                        (false, unsafe { sys::deskbaton_wake_time() })
                    }
                };
                if watch.network_wake(stamp, kern_wakereason)
                    && events.send(Event::NetworkWake).is_err()
                {
                    return;
                }
                if finished {
                    break;
                }
            }
        }
    });
}

fn kern_wakereason() -> String {
    Command::new("/usr/sbin/sysctl")
        .args(["-n", "kern.wakereason"])
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).trim().to_owned())
        .unwrap_or_default()
}

impl PowerControl for MacPower {
    fn stay_awake(&self, duration: Duration) -> Result<AwakeGuard> {
        if duration.is_zero() {
            return Ok(AwakeGuard::noop());
        }
        STAY_AWAKE.hold(duration)
    }

    fn wake_display(&self) -> Result<()> {
        // SAFETY: 无参数。
        check(unsafe { sys::deskbaton_wake_display() }, "显示唤醒")
    }

    fn sleep_protected(&self) -> bool {
        STAY_AWAKE.is_on()
    }

    fn request_sleep(&self) -> Result<()> {
        if self.sleep_protected() {
            return Err(Error::Power("正在保持唤醒".into()));
        }
        // SAFETY: 原生函数自行获取并释放本次调用的电源管理端口。
        check(unsafe { sys::deskbaton_request_sleep() }, "请求睡眠")
    }

    fn restore_sleep(&self) -> Result<()> {
        if STAY_AWAKE.is_on() {
            return Ok(());
        }
        restore_lid(
            &marker(),
            sleep_helper::sleep_disabled,
            sleep_helper::set_sleep_disabled,
        )
    }
}

/// `SleepDisabled` 重启后仍然保留，标记必须放在不会被清理的位置，进程异常退出、甚至重启后才能据此恢复。
fn marker() -> PathBuf {
    let home = std::env::var_os("HOME").map(PathBuf::from);
    marker_in(home.as_deref())
}

fn marker_in(home: Option<&Path>) -> PathBuf {
    match home {
        Some(home) => home.join("Library/Application Support/DeskBaton/stay-awake"),
        None => std::env::temp_dir().join("deskbaton-stay-awake"),
    }
}

fn begin() -> Result<()> {
    // SAFETY: 无参数。
    check(unsafe { sys::deskbaton_stay_awake_begin() }, "保持唤醒")?;
    if let Err(e) = protect_lid(
        &marker(),
        sleep_helper::sleep_disabled(),
        sleep_helper::set_sleep_disabled,
    ) {
        log::warn!("只确认了防空闲睡眠，合盖切回时可能睡眠：{e}");
    }
    Ok(())
}

fn protect_lid(
    marker: &Path,
    disabled: Result<bool>,
    set: impl FnOnce(bool) -> Result<()>,
) -> Result<()> {
    if disabled? {
        return Ok(());
    }
    let write_error = |e| Error::Power(format!("写入睡眠恢复标记失败：{e}"));
    if let Some(dir) = marker.parent() {
        fs::create_dir_all(dir).map_err(write_error)?;
    }
    fs::write(marker, std::process::id().to_string()).map_err(write_error)?;
    // 助手超时可能发生在 pmset 生效之后，保留标记供释放或启动时复核。
    set(true)
}

fn end() {
    // SAFETY: 无参数，可重复调用。
    unsafe { sys::deskbaton_stay_awake_end() };
    if let Err(e) = restore_lid(
        &marker(),
        sleep_helper::sleep_disabled,
        sleep_helper::set_sleep_disabled,
    ) {
        log::warn!("恢复 SleepDisabled 失败，下次启动时重试：{e}");
    }
}

fn restore_lid(
    marker: &Path,
    read: impl FnOnce() -> Result<bool>,
    set: impl FnOnce(bool) -> Result<()>,
) -> Result<()> {
    if !marker.is_file() {
        return Ok(());
    }
    if !matches!(read(), Ok(false)) {
        set(false)?;
    }
    fs::remove_file(marker).map_err(|e| Error::Power(format!("清理睡眠恢复标记失败：{e}")))
}

fn check(rc: i32, what: &'static str) -> Result<()> {
    match rc {
        sys::OK => Ok(()),
        sys::ERR_UNIMPLEMENTED => Err(Error::Unsupported(what)),
        other => Err(Error::Power(format!("{what}：原生错误码 {other}"))),
    }
}

pub(super) fn device_status() -> baton_core::state::DeviceStatus {
    let (mut ac, mut battery, mut charging, mut locked) = (-1, -1, -1, -1);
    // SAFETY: 四个输出指针均指向独立的栈变量，原生函数只在调用期间写入。
    unsafe { sys::deskbaton_device_status(&mut ac, &mut battery, &mut charging, &mut locked) };
    let flag = |value| match value {
        0 => Some(false),
        1 => Some(true),
        _ => None,
    };
    baton_core::state::DeviceStatus {
        ac: flag(ac),
        battery: u8::try_from(battery).ok().filter(|n| *n <= 100),
        charging: flag(charging),
        locked: flag(locked),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lid_protection_requires_known_policy_and_durable_marker() {
        let dir = tempfile::tempdir().unwrap();
        let marker = dir.path().join("marker");
        let forbidden = |_| unreachable!();
        protect_lid(&marker, Ok(true), forbidden).unwrap();
        assert!(protect_lid(&marker, Err(Error::Timeout), forbidden).is_err());
        assert!(protect_lid(dir.path(), Ok(false), forbidden).is_err());
        assert!(!marker.exists());
        assert!(
            protect_lid(&marker, Ok(false), |value| {
                assert!(value && marker.is_file());
                Err(Error::Timeout)
            })
            .is_err()
        );
        assert!(restore_lid(&marker, || Ok(true), |_| Err(Error::Timeout)).is_err());
        assert!(marker.exists());
        restore_lid(
            &marker,
            || Ok(true),
            |value| {
                assert!(!value);
                Ok(())
            },
        )
        .unwrap();
        assert!(!marker.exists());
        protect_lid(&marker, Ok(false), |_| Ok(())).unwrap();
        restore_lid(&marker, || Ok(false), forbidden).unwrap();
        assert!(!marker.exists());
    }

    #[test]
    fn marker_survives_reboot_when_home_is_known() {
        assert_eq!(
            marker_in(Some(Path::new("/Users/me"))),
            Path::new("/Users/me/Library/Application Support/DeskBaton/stay-awake")
        );
        assert!(marker_in(None).starts_with(std::env::temp_dir()));
    }
}
