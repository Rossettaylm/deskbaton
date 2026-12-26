use baton_core::ids::{DisplayId, InputCode};
use baton_core::ports::{DisplayControl, DisplayInfo};
use baton_core::{Error, Result};
use baton_macos_sys::{self as sys, RawDisplayInfo, RawScreenMode};

use crate::levels::{Backend, DimCurve, EndpointVolume, GammaTable};
use crate::vcp::{self, VcpRead};
use crate::{ScreenMode, mccs, retry};

/// DDC/CI 要求主机发完请求后至少等 40 毫秒再读回包。
const REPLY_DELAY_MS: u32 = 50;
/// P275MV 只收到一次请求时回 Null Message，连发两次才回值；对其它显示器重复请求无副作用。
const WRITE_CYCLES: u32 = 2;
/// CoreGraphics 的 gamma 表最多 1024 项，通常是 256。
const GAMMA_CAPACITY: usize = 1024;

/// Apple Silicon 上经 IOAVService 读写 DDC。`DisplayId` 为 EDID UUID，同一 UUID 的后续显示器追加 `#序号`。
pub struct MacDdc;

impl DisplayControl for MacDdc {
    fn list(&self) -> Result<Vec<DisplayInfo>> {
        Ok(to_display_infos(&list_raw()?))
    }

    fn get_input(&self, display: &DisplayId) -> Result<InputCode> {
        match get_vcp(display, vcp::INPUT_SOURCE)? {
            // 输入源是 MCCS 非连续值，只有低字节有效；部分显示器会在高字节放非零值。
            VcpRead::Value(value) => Ok(InputCode(value.current & 0xFF)),
            VcpRead::Unsupported => Err(Error::Ddc("显示器不支持 VCP 0x60".into())),
        }
    }

    fn set_input(&self, display: &DisplayId, input: InputCode) -> Result<()> {
        set_vcp(display, vcp::INPUT_SOURCE, input.0)
    }
}

fn get_vcp(display: &DisplayId, code: u8) -> Result<VcpRead> {
    let index = index_of(display)?;
    retry(|| read_once(index, code))
}

fn read_once(index: u32, code: u8) -> Result<VcpRead> {
    let request = mccs::get_vcp_request(code);
    let mut reply = [0u8; mccs::VCP_REPLY_LEN];
    transact(index, &request, &mut reply)?;
    match mccs::classify_vcp_reply(code, &reply)? {
        mccs::VcpReply::Ready(value) => Ok(VcpRead::Value(value)),
        mccs::VcpReply::Unsupported => Ok(VcpRead::Unsupported),
        mccs::VcpReply::NotReady => Err(Error::Ddc(format!(
            "显示器回了空消息，没有给出 VCP 0x{code:02X} 的值"
        ))),
    }
}

fn set_vcp(display: &DisplayId, code: u8, value: u16) -> Result<()> {
    let index = index_of(display)?;
    let request = mccs::set_vcp_request(code, value);
    retry(|| {
        write(index, &request)?;
        if code == vcp::BRIGHTNESS {
            // I2C 写成功只保证报文已发出。等显示器处理后才查询，避免读到旧值。
            std::thread::sleep(std::time::Duration::from_millis(50));
            confirm_brightness(value, read_once(index, code)?)?;
        }
        Ok(())
    })
}

fn confirm_brightness(requested: u16, read: VcpRead) -> Result<()> {
    match read {
        VcpRead::Value(value) if value.current == requested => Ok(()),
        VcpRead::Value(value) => Err(Error::Levels(format!(
            "显示器未采用亮度设置（写入 {requested}，读回 {}）",
            value.current
        ))),
        VcpRead::Unsupported => Err(Error::Levels("显示器无法回读亮度".into())),
    }
}

pub struct MacLevels;

impl Backend for MacLevels {
    fn system_brightness(&self, display: &DisplayId) -> Result<Option<f32>> {
        let index = index_of(display)?;
        let mut level = 0.0;
        // SAFETY: level 是可写的局部变量，原生函数不保留指针。
        match unsafe { sys::deskbaton_brightness_get(index, &mut level) } {
            sys::OK => Ok(Some(level)),
            sys::ERR_UNIMPLEMENTED | sys::ERR_NOT_FOUND => Ok(None),
            rc => Err(Error::Levels(format!(
                "读取系统亮度失败（原生错误码 {rc}）"
            ))),
        }
    }

    fn set_system_brightness(&self, display: &DisplayId, level: f32) -> Result<()> {
        let index = index_of(display)?;
        // SAFETY: 显示器序号和 0–1 范围的亮度均按值传入。
        match unsafe { sys::deskbaton_brightness_set(index, level.clamp(0.0, 1.0)) } {
            sys::OK => Ok(()),
            sys::ERR_UNIMPLEMENTED | sys::ERR_NOT_FOUND => {
                Err(Error::Levels("系统亮度已不可用，请刷新面板".into()))
            }
            rc => Err(Error::Levels(format!(
                "调节系统亮度失败（原生错误码 {rc}）"
            ))),
        }
    }

    fn get_vcp(&self, display: &DisplayId, code: u8) -> Result<VcpRead> {
        get_vcp(display, code)
    }

    fn set_vcp(&self, display: &DisplayId, code: u8, value: u16) -> Result<()> {
        set_vcp(display, code, value)
    }

    fn gamma(&self, display: &DisplayId) -> Option<GammaTable> {
        let index = index_of(display).ok()?;
        let mut channels = [
            vec![0f32; GAMMA_CAPACITY],
            vec![0f32; GAMMA_CAPACITY],
            vec![0f32; GAMMA_CAPACITY],
        ];
        let [red, green, blue] = &mut channels;
        // SAFETY: 三个缓冲区各有 `GAMMA_CAPACITY` 项，原生函数最多写入这么多。
        let rc = unsafe {
            sys::deskbaton_gamma_get(
                index,
                red.as_mut_ptr(),
                green.as_mut_ptr(),
                blue.as_mut_ptr(),
                GAMMA_CAPACITY as u32,
            )
        };
        let count = usize::try_from(rc).ok().filter(|&n| n > 1)?;
        let [mut red, mut green, mut blue] = channels;
        for channel in [&mut red, &mut green, &mut blue] {
            channel.truncate(count);
        }
        Some(GammaTable { red, green, blue })
    }

    fn set_gamma(&self, display: &DisplayId, table: &GammaTable) -> Result<()> {
        let index = index_of(display)?;
        let count = table.red.len();
        if table.green.len() != count || table.blue.len() != count {
            return Err(Error::Levels("gamma 表三个通道长度不一致".into()));
        }
        // SAFETY: 三个通道各有 `count` 项，原生函数只读取这么多。
        let rc = unsafe {
            sys::deskbaton_gamma_set(
                index,
                table.red.as_ptr(),
                table.green.as_ptr(),
                table.blue.as_ptr(),
                count as u32,
            )
        };
        match rc {
            sys::OK => Ok(()),
            sys::ERR_NOT_FOUND => Err(Error::Levels("系统显示列表里找不到这台显示器".into())),
            rc => Err(Error::Levels(format!(
                "写入 gamma 表失败（原生错误码 {rc}）"
            ))),
        }
    }

    fn dim_curve(&self) -> DimCurve {
        DimCurve::Linear { floor: 0.15 }
    }

    fn endpoint(&self) -> Result<Option<EndpointVolume>> {
        let (mut level, mut muted) = (0.0, -1);
        // SAFETY: 两个局部变量在调用期间均可写，原生函数不保留指针。
        let rc = unsafe { sys::deskbaton_audio_get(&mut level, &mut muted) };
        if matches!(rc, sys::ERR_UNIMPLEMENTED | sys::ERR_NOT_FOUND) {
            return Ok(None);
        }
        audio_result(rc, "读取系统音量")?;
        Ok(Some(EndpointVolume {
            level,
            muted: (muted >= 0).then_some(muted != 0),
        }))
    }

    fn set_endpoint_level(&self, level: f32) -> Result<()> {
        // SAFETY: 标量按值传入，范围为 0–1。
        let rc = unsafe { sys::deskbaton_audio_set_level(level.clamp(0.0, 1.0)) };
        audio_result(rc, "调节系统音量")
    }

    fn set_endpoint_mute(&self, muted: bool) -> Result<()> {
        // SAFETY: 静音状态按值传入，只可能为 0 或 1。
        let rc = unsafe { sys::deskbaton_audio_set_mute(u32::from(muted)) };
        audio_result(rc, "设置系统静音")
    }
}

fn audio_result(rc: i32, action: &'static str) -> Result<()> {
    match rc {
        sys::OK => Ok(()),
        sys::ERR_NOT_FOUND => Err(Error::Levels("找不到系统默认音频输出".into())),
        sys::ERR_UNIMPLEMENTED => Err(Error::Unsupported(action)),
        _ => Err(Error::Levels(format!("{action}失败（原生错误码 {rc}）"))),
    }
}

pub(crate) fn restore_all_gamma() {
    // SAFETY: 无参数，只调用 CoreGraphics。
    unsafe { sys::deskbaton_gamma_restore_all() }
}

pub(crate) fn screen_mode(display: &DisplayId) -> Result<ScreenMode> {
    let index = index_of(display)?;
    let mut raw = RawScreenMode::default();
    // SAFETY: `raw` 是局部变量，原生函数只写入这一个结构体。
    match unsafe { sys::deskbaton_screen_mode(index, &mut raw) } {
        sys::OK => Ok(ScreenMode {
            width: raw.width,
            height: raw.height,
            pixel_width: raw.pixel_width,
            pixel_height: raw.pixel_height,
            refresh_hz: (raw.refresh_hz > 0.0).then_some(raw.refresh_hz),
            scale_percent: None,
        }),
        sys::ERR_NOT_FOUND => Err(Error::Ddc(format!(
            "系统显示列表里找不到显示器 {}",
            display.0
        ))),
        rc => Err(Error::Ddc(format!("读取显示模式失败（原生错误码 {rc}）"))),
    }
}

fn index_of(display: &DisplayId) -> Result<u32> {
    to_display_infos(&list_raw()?)
        .iter()
        .position(|d| d.id == *display)
        .map(|i| i as u32)
        .ok_or_else(|| Error::Ddc(format!("找不到显示器 {}", display.0)))
}

fn list_raw() -> Result<Vec<RawDisplayInfo>> {
    let mut buf = vec![RawDisplayInfo::EMPTY; 4];
    loop {
        let capacity = buf.len() as u32;
        // SAFETY: `buf` 有 `capacity` 个元素，原生函数最多写入这么多项。
        let count = check(unsafe { sys::deskbaton_ddc_list(buf.as_mut_ptr(), capacity) })? as usize;
        if count <= buf.len() {
            buf.truncate(count);
            return Ok(buf);
        }
        buf.resize(count, RawDisplayInfo::EMPTY);
    }
}

fn to_display_infos(raw: &[RawDisplayInfo]) -> Vec<DisplayInfo> {
    raw.iter()
        .enumerate()
        .map(|(i, r)| {
            let uuid = text(&r.edid_uuid);
            let earlier = raw[..i]
                .iter()
                .filter(|p| p.edid_uuid == r.edid_uuid)
                .count();
            let id = match earlier {
                0 => uuid,
                n => format!("{uuid}#{}", n + 1),
            };
            let serial = text(&r.serial);
            DisplayInfo {
                id: DisplayId(id),
                vendor: text(&r.vendor),
                model: text(&r.model),
                serial: (!serial.is_empty()).then_some(serial),
            }
        })
        .collect()
}

pub(crate) fn output_name() -> Result<String> {
    let mut name = [0; 1024];
    // SAFETY: name 在调用期间可写，提供了数组实际容量，原生侧不保留指针。
    let rc = unsafe { sys::deskbaton_audio_output(name.as_mut_ptr(), name.len() as u32) };
    audio_result(rc, "读取默认音频输出")?;
    Ok(text(&name))
}

fn text(field: &[std::ffi::c_char]) -> String {
    let bytes: Vec<u8> = field
        .iter()
        .map(|&c| c as u8)
        .take_while(|&b| b != 0)
        .collect();
    String::from_utf8_lossy(&bytes).into_owned()
}

fn write(index: u32, data: &[u8]) -> Result<()> {
    // SAFETY: `data` 在调用期间有效，原生函数只读取 `data.len()` 字节。
    check(unsafe {
        sys::deskbaton_ddc_write(index, data.as_ptr(), data.len() as u32, WRITE_CYCLES)
    })
    .map(drop)
}

/// 每次调用都重新发请求：不重发而再读，读到的不是回包而是总线上的残留数据。
fn transact(index: u32, request: &[u8], reply: &mut [u8]) -> Result<()> {
    // SAFETY: `request` 只被读取 `request.len()` 字节，`reply` 最多被写入 `reply.len()` 字节，两者在调用期间有效。
    check(unsafe {
        sys::deskbaton_ddc_transact(
            index,
            request.as_ptr(),
            request.len() as u32,
            WRITE_CYCLES,
            REPLY_DELAY_MS,
            reply.as_mut_ptr(),
            reply.len() as u32,
        )
    })
    .map(drop)
}

fn check(rc: i32) -> Result<u32> {
    match rc {
        sys::ERR_UNIMPLEMENTED => Err(Error::Unsupported("macOS DDC/CI")),
        sys::ERR_NOT_FOUND => Err(Error::Ddc("显示器已断开".into())),
        sys::ERR_IO => Err(Error::Ddc("I2C 读写失败".into())),
        rc if rc >= 0 => Ok(rc as u32),
        other => Err(Error::Ddc(format!("原生错误码 {other}"))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn raw(uuid: &str, model: &str, serial: &str) -> RawDisplayInfo {
        let mut r = RawDisplayInfo::EMPTY;
        for (dst, src) in [
            (&mut r.edid_uuid[..], uuid),
            (&mut r.model[..], model),
            (&mut r.serial[..], serial),
        ] {
            for (d, s) in dst.iter_mut().zip(src.bytes()) {
                *d = s as std::ffi::c_char;
            }
        }
        r
    }

    #[test]
    fn brightness_requires_matching_readback() {
        let reading = |current| VcpRead::Value(vcp::VcpValue { current, max: 100 });
        assert!(confirm_brightness(60, reading(64)).is_err());
        assert!(confirm_brightness(60, VcpRead::Unsupported).is_err());
        assert!(confirm_brightness(60, reading(60)).is_ok());
    }

    #[test]
    fn duplicate_uuids_get_suffixed_ids() {
        let infos = to_display_infos(&[
            raw("AAAA", "HP D27k", "S1"),
            raw("BBBB", "HP D27k", ""),
            raw("AAAA", "HP D27k", "S2"),
        ]);
        let ids: Vec<&str> = infos.iter().map(|d| d.id.0.as_str()).collect();
        assert_eq!(ids, ["AAAA", "BBBB", "AAAA#2"]);
        assert_eq!(infos[0].serial.as_deref(), Some("S1"));
        assert_eq!(infos[1].serial, None);
    }
}
