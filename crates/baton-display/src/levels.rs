//! 显示器亮度经系统、DDC 或软件调光控制，音量与静音跟随本机默认输出。

use std::collections::HashMap;

use baton_core::ids::DisplayId;
use baton_core::{Error, Result};

use crate::vcp::{self, VcpRead};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Source {
    Ddc,
    Gamma,
    System,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Slider {
    pub percent: u8,
    pub source: Source,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct LevelsView {
    /// `None`：DDC 不支持，且读不到这台显示器的 gamma 表。
    pub brightness: Option<Slider>,
    pub brightness_error: Option<String>,
    pub volume: Option<Slider>,
    pub volume_error: Option<String>,
    pub muted: Option<bool>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Control {
    Brightness,
    Volume,
    Mute,
}

/// 归一化到 0–1 的 gamma 表，三个通道等长。
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct GammaTable {
    pub red: Vec<f32>,
    pub green: Vec<f32>,
    pub blue: Vec<f32>,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct EndpointVolume {
    /// 0–1，系统音量滑条的刻度。
    pub level: f32,
    pub muted: Option<bool>,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) enum DimCurve {
    /// 整体乘一个系数，0% 对应 `floor`。
    #[cfg_attr(all(target_os = "windows", not(test)), allow(dead_code))]
    Linear { floor: f32 },
    /// Windows 静默拒绝过暗的表：峰值不低于 70%，更暗时只压中间调。
    #[cfg_attr(not(any(target_os = "windows", test)), allow(dead_code))]
    PeakPinned,
}

/// 平台相关的读写；调用方负责串行化。
pub(crate) trait Backend: Send {
    fn system_brightness(&self, _: &DisplayId) -> Result<Option<f32>> {
        Ok(None)
    }
    fn set_system_brightness(&self, _: &DisplayId, _: f32) -> Result<()> {
        Err(Error::Unsupported("系统亮度"))
    }
    fn get_vcp(&self, display: &DisplayId, code: u8) -> Result<VcpRead>;
    fn set_vcp(&self, display: &DisplayId, code: u8, value: u16) -> Result<()>;
    /// 读不到这台显示器的 gamma 表时为 `None`。
    fn gamma(&self, display: &DisplayId) -> Option<GammaTable>;
    /// 写入后系统没有采用时返回错误。
    fn set_gamma(&self, display: &DisplayId, table: &GammaTable) -> Result<()>;
    fn dim_curve(&self) -> DimCurve;
    fn endpoint(&self) -> Result<Option<EndpointVolume>>;
    fn set_endpoint_level(&self, level: f32) -> Result<()>;
    fn set_endpoint_mute(&self, muted: bool) -> Result<()>;
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum BrightnessPath {
    System,
    Ddc { max: u16 },
    Gamma,
    Unsupported,
}

struct Dimmed {
    base: GammaTable,
    written: GammaTable,
    percent: u8,
}

/// 面板进程内唯一一份，持有路径判定结果和软件调光的基准表。
pub struct Levels {
    backend: Box<dyn Backend>,
    brightness: HashMap<DisplayId, BrightnessPath>,
    dimmed: HashMap<DisplayId, Dimmed>,
}

impl Default for Levels {
    fn default() -> Self {
        Self::with_backend(crate::platform_levels_backend())
    }
}

impl Levels {
    pub fn simulated() -> Self {
        Self::with_backend(Box::new(Simulated {
            brightness: std::cell::Cell::new(65),
            volume: std::cell::Cell::new(0.35),
            muted: std::cell::Cell::new(false),
        }))
    }

    fn with_backend(backend: Box<dyn Backend>) -> Self {
        Self {
            backend,
            brightness: HashMap::new(),
            dimmed: HashMap::new(),
        }
    }

    pub fn read(&mut self, id: &DisplayId) -> LevelsView {
        let mut view = LevelsView::default();
        match self.read_brightness(id) {
            Ok(slider) => view.brightness = slider,
            Err(e) => view.brightness_error = Some(e.to_string()),
        }
        match self.backend.endpoint() {
            Ok(Some(endpoint)) => {
                view.volume = Some(Slider {
                    percent: (endpoint.level.clamp(0.0, 1.0) * 100.0).round() as u8,
                    source: Source::System,
                });
                view.muted = endpoint.muted;
            }
            Ok(None) => {}
            Err(e) => view.volume_error = Some(e.to_string()),
        }
        view
    }

    /// 亮度和音量为百分比，静音为 0 / 1。
    pub fn set(&mut self, id: &DisplayId, control: Control, value: u8) -> Result<()> {
        let percent = value.min(100);
        match control {
            Control::Volume => self.backend.set_endpoint_level(f32::from(percent) / 100.0),
            Control::Mute => self.backend.set_endpoint_mute(value != 0),
            Control::Brightness => {
                if !self.brightness.contains_key(id) {
                    self.read_brightness(id)?;
                }
                match self.brightness.get(id) {
                    Some(BrightnessPath::System) => self
                        .backend
                        .set_system_brightness(id, f32::from(percent) / 100.0),
                    Some(BrightnessPath::Ddc { max }) => {
                        self.backend
                            .set_vcp(id, vcp::BRIGHTNESS, to_raw(percent, *max))
                    }
                    Some(BrightnessPath::Gamma) => self.dim(id, percent),
                    _ => Err(Error::Unsupported("调这台显示器的亮度")),
                }
            }
        }
    }

    /// 下次 `read` 重新判定亮度路径；不影响软件调光。
    pub fn forget(&mut self) {
        self.brightness.clear();
    }

    /// 当前由本进程调暗的显示器。
    pub fn dimmed(&self) -> Vec<DisplayId> {
        let mut ids: Vec<DisplayId> = self.dimmed.keys().cloned().collect();
        ids.sort_by(|a, b| a.0.cmp(&b.0));
        ids
    }

    /// 复原本进程调过的所有 gamma；已被系统或其它应用改掉的不动。
    pub fn restore_all(&mut self) {
        let dimmed: Vec<(DisplayId, Dimmed)> = self.dimmed.drain().collect();
        for (id, dimmed) in dimmed {
            if let Err(e) = self.restore(&id, &dimmed) {
                log::warn!("复原 {} 的软件调光失败：{e}", id.0);
            }
        }
    }

    fn read_brightness(&mut self, id: &DisplayId) -> Result<Option<Slider>> {
        // 显示模式改变时，同一块屏幕可能获得或失去系统亮度控制。
        if let Some(level) = self.backend.system_brightness(id)? {
            if let Some(dimmed) = self.dimmed.get(id) {
                self.restore(id, dimmed)?;
                self.dimmed.remove(id);
            }
            self.brightness.insert(id.clone(), BrightnessPath::System);
            return Ok(Some(Slider {
                percent: (level.clamp(0.0, 1.0) * 100.0).round() as u8,
                source: Source::System,
            }));
        }
        let path = match self.brightness.get(id) {
            Some(BrightnessPath::Unsupported) => return Ok(None),
            Some(BrightnessPath::Gamma) => return Ok(Some(self.gamma_slider(id))),
            _ => self.backend.get_vcp(id, vcp::BRIGHTNESS)?,
        };
        let (path, slider) = match path {
            VcpRead::Value(value) => {
                let max = effective_max(value.max);
                let slider = Slider {
                    percent: to_percent(value.current, max),
                    source: Source::Ddc,
                };
                (BrightnessPath::Ddc { max }, Some(slider))
            }
            VcpRead::Unsupported if self.backend.gamma(id).is_some() => {
                (BrightnessPath::Gamma, Some(self.gamma_slider(id)))
            }
            VcpRead::Unsupported => (BrightnessPath::Unsupported, None),
        };
        self.brightness.insert(id.clone(), path);
        Ok(slider)
    }

    /// 回读到的表已不是我们最后一次写的，说明被系统或其它应用改了：放手，按 100% 显示。
    fn gamma_slider(&mut self, id: &DisplayId) -> Slider {
        let percent = match self.dimmed.get(id) {
            None => 100,
            Some(dimmed) => match self.backend.gamma(id) {
                Some(current) if tables_close(&current, &dimmed.written) => dimmed.percent,
                _ => {
                    self.dimmed.remove(id);
                    100
                }
            },
        };
        Slider {
            percent,
            source: Source::Gamma,
        }
    }

    fn dim(&mut self, id: &DisplayId, percent: u8) -> Result<()> {
        if percent >= 100 {
            return match self.dimmed.remove(id) {
                Some(dimmed) => self.restore(id, &dimmed),
                None => Ok(()),
            };
        }
        let current = self
            .backend
            .gamma(id)
            .ok_or_else(|| Error::Levels("读不到这台显示器的 gamma 表".into()))?;
        let base = match self.dimmed.get(id) {
            Some(dimmed) if tables_close(&current, &dimmed.written) => dimmed.base.clone(),
            _ => current,
        };
        let written = dim_table(&base, percent, self.backend.dim_curve());
        self.backend.set_gamma(id, &written)?;
        self.dimmed.insert(
            id.clone(),
            Dimmed {
                base,
                written,
                percent,
            },
        );
        Ok(())
    }

    fn restore(&self, id: &DisplayId, dimmed: &Dimmed) -> Result<()> {
        match self.backend.gamma(id) {
            Some(current) if tables_close(&current, &dimmed.written) => {
                self.backend.set_gamma(id, &dimmed.base)
            }
            _ => Ok(()),
        }
    }
}

/// 不少显示器报的最大值不可信：截到 100，报 0 时按 100 算。
fn effective_max(max: u16) -> u16 {
    if max == 0 { 100 } else { max.min(100) }
}

fn to_percent(current: u16, max: u16) -> u8 {
    let (current, max) = (u32::from(current.min(max)), u32::from(max));
    ((current * 100 + max / 2) / max) as u8
}

fn to_raw(percent: u8, max: u16) -> u16 {
    ((u32::from(percent) * u32::from(max) + 50) / 100) as u16
}

fn dim_table(base: &GammaTable, percent: u8, curve: DimCurve) -> GammaTable {
    let p = f32::from(percent.min(100)) / 100.0;
    let map: Box<dyn Fn(f32) -> f32> = match curve {
        DimCurve::Linear { floor } => {
            let scale = floor + (1.0 - floor) * p;
            Box::new(move |v| v * scale)
        }
        DimCurve::PeakPinned => {
            const PEAK_FLOOR: f32 = 0.70;
            let requested = 0.20 + 0.80 * p;
            let peak = requested.max(PEAK_FLOOR);
            let exponent = if requested < PEAK_FLOOR {
                (requested * 0.5 / peak).ln() / 0.5f32.ln()
            } else {
                1.0
            };
            Box::new(move |v| (peak * v.max(0.0).powf(exponent)).min(1.0))
        }
    };
    let apply = |channel: &[f32]| channel.iter().map(|&v| map(v)).collect();
    GammaTable {
        red: apply(&base.red),
        green: apply(&base.green),
        blue: apply(&base.blue),
    }
}

/// 两张表在 17 个等距采样点上逐通道相差都不超过 0.01；项数不同时按线性插值比较。
fn tables_close(a: &GammaTable, b: &GammaTable) -> bool {
    const POINTS: usize = 17;
    const TOLERANCE: f32 = 0.01;
    [(&a.red, &b.red), (&a.green, &b.green), (&a.blue, &b.blue)]
        .iter()
        .all(|(x, y)| {
            (0..POINTS).all(|i| {
                let t = i as f32 / (POINTS - 1) as f32;
                match (sample(x, t), sample(y, t)) {
                    (Some(p), Some(q)) => (p - q).abs() <= TOLERANCE,
                    _ => false,
                }
            })
        })
}

fn sample(channel: &[f32], t: f32) -> Option<f32> {
    let last = channel.len().checked_sub(1)?;
    let pos = t * last as f32;
    let lo = pos.floor() as usize;
    let hi = (lo + 1).min(last);
    let frac = pos - lo as f32;
    Some(channel[lo] + (channel[hi] - channel[lo]) * frac)
}

struct Simulated {
    brightness: std::cell::Cell<u16>,
    volume: std::cell::Cell<f32>,
    muted: std::cell::Cell<bool>,
}

impl Backend for Simulated {
    fn get_vcp(&self, _: &DisplayId, _: u8) -> Result<VcpRead> {
        Ok(VcpRead::Value(vcp::VcpValue {
            current: self.brightness.get(),
            max: 100,
        }))
    }

    fn set_vcp(&self, _: &DisplayId, _: u8, value: u16) -> Result<()> {
        self.brightness.set(value);
        Ok(())
    }

    fn gamma(&self, _: &DisplayId) -> Option<GammaTable> {
        None
    }
    fn set_gamma(&self, _: &DisplayId, _: &GammaTable) -> Result<()> {
        Err(Error::Unsupported("模拟调光"))
    }
    fn dim_curve(&self) -> DimCurve {
        DimCurve::Linear { floor: 0.0 }
    }
    fn endpoint(&self) -> Result<Option<EndpointVolume>> {
        Ok(Some(EndpointVolume {
            level: self.volume.get(),
            muted: Some(self.muted.get()),
        }))
    }
    fn set_endpoint_level(&self, level: f32) -> Result<()> {
        self.volume.set(level);
        Ok(())
    }
    fn set_endpoint_mute(&self, muted: bool) -> Result<()> {
        self.muted.set(muted);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use std::sync::{Arc, Mutex};

    use super::*;
    use crate::vcp::VcpValue;

    #[derive(Clone, Copy)]
    enum FakeVcp {
        Value(u16, u16),
        Unsupported,
        Fail,
    }

    struct FakeState {
        system_brightness: Option<f32>,
        fail_system: bool,
        vcp: HashMap<u8, FakeVcp>,
        vcp_reads: Vec<u8>,
        vcp_writes: Vec<(u8, u16)>,
        gamma: Option<GammaTable>,
        gamma_writes: usize,
        reject_gamma: bool,
        endpoint: Option<EndpointVolume>,
        audio_failure: bool,
        endpoint_writes: Vec<String>,
    }

    #[derive(Clone)]
    struct Fake(Arc<Mutex<FakeState>>);

    impl Fake {
        fn new() -> Self {
            Self(Arc::new(Mutex::new(FakeState {
                system_brightness: None,
                fail_system: false,
                vcp: HashMap::new(),
                vcp_reads: Vec::new(),
                vcp_writes: Vec::new(),
                gamma: Some(identity(4)),
                gamma_writes: 0,
                reject_gamma: false,
                endpoint: None,
                audio_failure: false,
                endpoint_writes: Vec::new(),
            })))
        }

        fn vcp(self, code: u8, value: FakeVcp) -> Self {
            self.state().vcp.insert(code, value);
            self
        }

        fn state(&self) -> std::sync::MutexGuard<'_, FakeState> {
            self.0.lock().unwrap()
        }

        fn levels(&self) -> Levels {
            Levels::with_backend(Box::new(self.clone()))
        }
    }

    impl Backend for Fake {
        fn system_brightness(&self, _: &DisplayId) -> Result<Option<f32>> {
            let s = self.state();
            if s.fail_system {
                return Err(Error::Levels("读取系统亮度失败".into()));
            }
            Ok(s.system_brightness)
        }
        fn set_system_brightness(&self, _: &DisplayId, level: f32) -> Result<()> {
            let mut s = self.state();
            if s.fail_system {
                return Err(Error::Levels("设置系统亮度失败".into()));
            }
            s.system_brightness = Some(level);
            Ok(())
        }
        fn get_vcp(&self, _: &DisplayId, code: u8) -> Result<VcpRead> {
            let mut s = self.state();
            s.vcp_reads.push(code);
            match s.vcp.get(&code).copied().unwrap_or(FakeVcp::Unsupported) {
                FakeVcp::Value(current, max) => Ok(VcpRead::Value(VcpValue { current, max })),
                FakeVcp::Unsupported => Ok(VcpRead::Unsupported),
                FakeVcp::Fail => Err(Error::Ddc("I2C 读写失败".into())),
            }
        }
        fn set_vcp(&self, _: &DisplayId, code: u8, value: u16) -> Result<()> {
            self.state().vcp_writes.push((code, value));
            Ok(())
        }
        fn gamma(&self, _: &DisplayId) -> Option<GammaTable> {
            self.state().gamma.clone()
        }
        fn set_gamma(&self, _: &DisplayId, table: &GammaTable) -> Result<()> {
            let mut s = self.state();
            if s.reject_gamma {
                return Err(Error::Levels("软件调光没有生效".into()));
            }
            s.gamma = Some(table.clone());
            s.gamma_writes += 1;
            Ok(())
        }
        fn dim_curve(&self) -> DimCurve {
            DimCurve::Linear { floor: 0.15 }
        }
        fn endpoint(&self) -> Result<Option<EndpointVolume>> {
            let s = self.state();
            if s.audio_failure {
                return Err(Error::Levels("系统音量读取失败".into()));
            }
            Ok(s.endpoint)
        }
        fn set_endpoint_level(&self, level: f32) -> Result<()> {
            self.state()
                .endpoint_writes
                .push(format!("level {level:.2}"));
            Ok(())
        }
        fn set_endpoint_mute(&self, muted: bool) -> Result<()> {
            self.state().endpoint_writes.push(format!("mute {muted}"));
            Ok(())
        }
    }

    fn identity(n: usize) -> GammaTable {
        let channel: Vec<f32> = (0..n).map(|i| i as f32 / (n - 1) as f32).collect();
        GammaTable {
            red: channel.clone(),
            green: channel.clone(),
            blue: channel,
        }
    }

    fn display() -> DisplayId {
        DisplayId("A".into())
    }

    fn slider(percent: u8, source: Source) -> Option<Slider> {
        Some(Slider { percent, source })
    }

    #[test]
    fn native_brightness_takes_priority_over_readable_ddc() {
        let fake = Fake::new().vcp(vcp::BRIGHTNESS, FakeVcp::Value(66, 100));
        fake.state().system_brightness = Some(1.0);
        let mut levels = fake.levels();
        assert_eq!(
            levels.read(&display()).brightness,
            slider(100, Source::System)
        );
        levels.set(&display(), Control::Brightness, 50).unwrap();
        assert_eq!(fake.state().system_brightness, Some(0.5));
        assert!(fake.state().vcp_reads.is_empty());
        assert!(fake.state().vcp_writes.is_empty());
        assert_eq!(fake.state().gamma_writes, 0);

        fake.state().system_brightness = None;
        assert_eq!(levels.read(&display()).brightness, slider(66, Source::Ddc));
        fake.state().system_brightness = Some(0.42);
        assert_eq!(
            levels.read(&display()).brightness,
            slider(42, Source::System)
        );
    }

    #[test]
    fn native_brightness_errors_do_not_fall_through_to_ddc() {
        let fake = Fake::new().vcp(vcp::BRIGHTNESS, FakeVcp::Value(66, 100));
        fake.state().system_brightness = Some(1.0);
        let mut levels = fake.levels();
        levels.read(&display());
        fake.state().fail_system = true;
        assert!(levels.set(&display(), Control::Brightness, 25).is_err());
        assert!(levels.read(&display()).brightness_error.is_some());
        assert!(fake.state().vcp_writes.is_empty());
        assert!(fake.state().vcp_reads.is_empty());
    }

    #[test]
    fn native_brightness_releases_previous_software_dimming() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        levels.set(&display(), Control::Brightness, 40).unwrap();
        fake.state().system_brightness = Some(0.7);
        assert_eq!(
            levels.read(&display()).brightness,
            slider(70, Source::System)
        );
        assert!(levels.dimmed().is_empty());
        assert_eq!(fake.state().gamma, Some(identity(4)));
    }

    #[test]
    fn default_output_wins_even_when_monitor_reports_audio() {
        let fake = Fake::new()
            .vcp(vcp::BRIGHTNESS, FakeVcp::Value(64, 100))
            .vcp(0x62, FakeVcp::Value(27, 100))
            .vcp(0x8d, FakeVcp::Value(0, 65535));
        fake.state().endpoint = Some(EndpointVolume {
            level: 0.42,
            muted: Some(true),
        });
        let mut levels = fake.levels();
        let view = levels.read(&display());
        assert_eq!(view.volume, slider(42, Source::System));
        assert_eq!(view.muted, Some(true));
        levels.set(&display(), Control::Volume, 70).unwrap();
        levels.set(&display(), Control::Mute, 0).unwrap();
        assert_eq!(fake.state().endpoint_writes, ["level 0.70", "mute false"]);
        assert_eq!(fake.state().vcp_reads, [vcp::BRIGHTNESS]);
        assert!(fake.state().vcp_writes.is_empty());
    }

    #[test]
    fn broken_monitor_audio_cannot_block_brightness() {
        let fake = Fake::new()
            .vcp(vcp::BRIGHTNESS, FakeVcp::Value(64, 100))
            .vcp(0x62, FakeVcp::Fail);
        let mut levels = fake.levels();
        assert_eq!(levels.read(&display()).brightness, slider(64, Source::Ddc));
        levels.set(&display(), Control::Brightness, 60).unwrap();
        assert_eq!(fake.state().vcp_writes, [(vcp::BRIGHTNESS, 60)]);
    }

    #[test]
    fn volume_write_needs_no_ddc() {
        let fake = Fake::new().vcp(vcp::BRIGHTNESS, FakeVcp::Fail);
        fake.levels().set(&display(), Control::Volume, 35).unwrap();
        assert_eq!(fake.state().endpoint_writes, ["level 0.35"]);
        assert!(fake.state().vcp_reads.is_empty());
    }

    #[test]
    fn system_output_is_rechecked_and_mute_is_optional() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        assert_eq!(levels.read(&display()).volume, None);
        fake.state().endpoint = Some(EndpointVolume {
            level: 0.7,
            muted: None,
        });
        let view = levels.read(&display());
        assert_eq!(view.volume, slider(70, Source::System));
        assert_eq!(view.muted, None);
        fake.state().audio_failure = true;
        let view = levels.read(&display());
        assert!(view.volume_error.is_some());
        assert_eq!(view.brightness, slider(100, Source::Gamma));
    }

    #[test]
    fn io_failure_reports_error_without_caching_or_falling_back() {
        let fake = Fake::new().vcp(vcp::BRIGHTNESS, FakeVcp::Fail);
        let mut levels = fake.levels();
        fake.state().endpoint = Some(EndpointVolume {
            level: 0.3,
            muted: Some(false),
        });
        let view = levels.read(&display());
        assert!(view.brightness_error.is_some());
        assert_eq!(view.volume, slider(30, Source::System));
        assert_eq!(fake.state().gamma_writes, 0);

        fake.state()
            .vcp
            .insert(vcp::BRIGHTNESS, FakeVcp::Value(40, 100));
        let view = levels.read(&display());
        assert_eq!(view.brightness, slider(40, Source::Ddc));
    }

    #[test]
    fn unsupported_paths_are_cached_until_forget() {
        let fake = Fake::new();
        fake.state().gamma = None;
        let mut levels = fake.levels();
        let view = levels.read(&display());
        assert_eq!(view, LevelsView::default());
        levels.read(&display());
        assert_eq!(fake.state().vcp_reads, [vcp::BRIGHTNESS]);

        levels.forget();
        levels.read(&display());
        assert_eq!(fake.state().vcp_reads.len(), 2);
        assert!(levels.set(&display(), Control::Brightness, 50).is_err());
    }

    #[test]
    fn ddc_writes_scale_to_reported_max() {
        let fake = Fake::new().vcp(vcp::BRIGHTNESS, FakeVcp::Value(25, 50));
        let mut levels = fake.levels();
        assert_eq!(levels.read(&display()).brightness, slider(50, Source::Ddc));
        levels.set(&display(), Control::Brightness, 80).unwrap();
        assert_eq!(fake.state().vcp_writes, [(vcp::BRIGHTNESS, 40)]);
    }

    #[test]
    fn set_probes_paths_when_not_read_yet() {
        let fake = Fake::new().vcp(vcp::BRIGHTNESS, FakeVcp::Value(10, 100));
        fake.levels()
            .set(&display(), Control::Brightness, 30)
            .unwrap();
        assert_eq!(fake.state().vcp_writes, [(vcp::BRIGHTNESS, 30)]);
    }

    #[test]
    fn max_is_clamped_to_100_and_zero_means_100() {
        assert_eq!(effective_max(0), 100);
        assert_eq!(effective_max(255), 100);
        assert_eq!(effective_max(64), 64);
    }

    #[test]
    fn percent_round_trips_and_rounds() {
        assert_eq!(to_percent(62, 100), 62);
        assert_eq!(to_percent(1, 3), 33);
        assert_eq!(to_percent(2, 3), 67);
        assert_eq!(to_percent(500, 100), 100);
        for p in 0..=100 {
            assert_eq!(to_percent(to_raw(p, 100), 100), p);
        }
        assert_eq!(to_raw(50, 3), 2);
    }

    #[test]
    fn linear_curve_keeps_floor_at_zero_percent() {
        let base = identity(5);
        let dark = dim_table(&base, 0, DimCurve::Linear { floor: 0.15 });
        assert!((dark.red[4] - 0.15).abs() < 1e-6);
        let half = dim_table(&base, 50, DimCurve::Linear { floor: 0.15 });
        assert!((half.green[4] - 0.575).abs() < 1e-6);
        assert_eq!(
            dim_table(&base, 100, DimCurve::Linear { floor: 0.15 }),
            base
        );
    }

    #[test]
    fn peak_pinned_curve_keeps_peak_and_darkens_midtones() {
        let base = identity(257);
        let dark = dim_table(&base, 0, DimCurve::PeakPinned);
        assert!((dark.red[256] - 0.70).abs() < 1e-4);
        assert!((dark.red[128] - 0.10).abs() < 1e-3);
        let half = dim_table(&base, 50, DimCurve::PeakPinned);
        assert!((half.green[256] - 0.70).abs() < 1e-4);
        assert!((half.green[128] - 0.30).abs() < 1e-3);
        let bright = dim_table(&base, 75, DimCurve::PeakPinned);
        assert!((bright.blue[256] - 0.80).abs() < 1e-4);
        assert!((bright.blue[128] - 0.40).abs() < 1e-3);
        let full = dim_table(&base, 100, DimCurve::PeakPinned);
        assert!(tables_close(&full, &base));
    }

    #[test]
    fn gamma_fallback_dims_and_restores_base() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        assert_eq!(
            levels.read(&display()).brightness,
            slider(100, Source::Gamma)
        );

        levels.set(&display(), Control::Brightness, 40).unwrap();
        assert_eq!(levels.dimmed(), [DisplayId("A".into())]);
        assert_eq!(
            levels.read(&display()).brightness,
            slider(40, Source::Gamma)
        );

        levels.set(&display(), Control::Brightness, 20).unwrap();
        let expected = dim_table(&identity(4), 20, DimCurve::Linear { floor: 0.15 });
        assert!(tables_close(
            fake.state().gamma.as_ref().unwrap(),
            &expected
        ));

        levels.set(&display(), Control::Brightness, 100).unwrap();
        assert_eq!(fake.state().gamma, Some(identity(4)));
        assert!(levels.dimmed().is_empty());
    }

    #[test]
    fn gamma_changed_by_others_reads_as_full_and_is_released() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        levels.set(&display(), Control::Brightness, 30).unwrap();
        fake.state().gamma = Some(identity(4));

        assert_eq!(
            levels.read(&display()).brightness,
            slider(100, Source::Gamma)
        );
        assert!(levels.dimmed().is_empty());
        let writes = fake.state().gamma_writes;
        levels.set(&display(), Control::Brightness, 100).unwrap();
        assert_eq!(fake.state().gamma_writes, writes);
    }

    #[test]
    fn redimming_after_reset_takes_current_table_as_base() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        levels.set(&display(), Control::Brightness, 30).unwrap();
        let other = dim_table(&identity(4), 90, DimCurve::Linear { floor: 0.0 });
        fake.state().gamma = Some(other.clone());

        levels.set(&display(), Control::Brightness, 50).unwrap();
        levels.restore_all();
        assert_eq!(fake.state().gamma, Some(other));
    }

    #[test]
    fn rejected_gamma_keeps_previous_state() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        levels.set(&display(), Control::Brightness, 30).unwrap();
        fake.state().reject_gamma = true;
        assert!(levels.set(&display(), Control::Brightness, 10).is_err());
        assert_eq!(
            levels.read(&display()).brightness,
            slider(30, Source::Gamma)
        );
    }

    #[test]
    fn restore_all_returns_every_dimmed_display() {
        let fake = Fake::new();
        let mut levels = fake.levels();
        levels.set(&display(), Control::Brightness, 10).unwrap();
        levels.restore_all();
        assert_eq!(fake.state().gamma, Some(identity(4)));
        assert!(levels.dimmed().is_empty());
    }

    #[test]
    fn tables_compare_across_sample_counts() {
        assert!(tables_close(&identity(4), &identity(256)));
        let dimmed = dim_table(&identity(4), 0, DimCurve::Linear { floor: 0.15 });
        assert!(!tables_close(&identity(4), &dimmed));
        let empty = GammaTable {
            red: Vec::new(),
            green: Vec::new(),
            blue: Vec::new(),
        };
        assert!(!tables_close(&empty, &identity(4)));
    }
}
