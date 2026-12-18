/// `kern.wakereason` 是否表示网络（Wi-Fi / 魔术包）唤醒。`rtc` 定时暗唤醒不含此前缀。
pub fn is_network_wake_reason(reason: &str) -> bool {
    reason.contains("wifibt")
}

/// 从系统同意睡眠到恢复图形输出，期间可能发生多次暗唤醒。
#[cfg(any(target_os = "macos", test))]
pub(crate) struct WakeWatch(pub i64);

#[cfg(any(target_os = "macos", test))]
impl WakeWatch {
    pub fn network_wake(&mut self, stamp: i64, reason: impl FnOnce() -> String) -> bool {
        if stamp < 0 || stamp == self.0 {
            return false;
        }
        if self.0 < 0 {
            self.0 = stamp;
            return false;
        }
        let reason = reason();
        if reason.is_empty() {
            return false;
        }
        self.0 = stamp;
        log::info!("系统唤醒原因：{reason}");
        is_network_wake_reason(&reason)
    }
}

#[cfg(test)]
mod tests {
    use super::{WakeWatch, is_network_wake_reason};

    #[test]
    fn maintenance_then_wifi_then_full_wake_is_one_network_wake() {
        let mut watch = WakeWatch(12);
        let wifi = || "smc.sysState.Wake(0x70070000) wifibt".into();
        assert!(!watch.network_wake(12, wifi));
        assert!(!watch.network_wake(13, || "rtc".into()));
        assert!(!watch.network_wake(14, String::new));
        assert!(watch.network_wake(14, wifi));
        assert!(!watch.network_wake(14, wifi));
        assert!(watch.network_wake(15, wifi));
    }

    #[test]
    fn missing_timestamp_never_replays_old_reason() {
        let mut watch = WakeWatch(-1);
        for stamp in [-1, 21, -1, 21] {
            assert!(!watch.network_wake(stamp, || "wifibt".into()));
        }
    }

    #[test]
    fn wifi_magic_packet_counts() {
        assert!(is_network_wake_reason(
            "smc.70070000 wifibt SMC.OutboxNotEmpty nub-spmi-a0.0x0B"
        ));
    }

    #[test]
    fn rtc_maintenance_does_not() {
        assert!(!is_network_wake_reason("rtc"));
        assert!(!is_network_wake_reason(""));
    }
}
