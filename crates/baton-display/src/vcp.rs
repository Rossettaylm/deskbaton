//! 用到的 MCCS VCP 编码，以及与平台无关的读数。

#[cfg_attr(not(any(target_os = "macos", target_os = "windows")), allow(dead_code))]
pub const INPUT_SOURCE: u8 = 0x60;
pub const BRIGHTNESS: u8 = 0x10;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct VcpValue {
    pub current: u16,
    pub max: u16,
}

/// 显示器明确回「不支持」与读到值分开；读写失败走 `Err`。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VcpRead {
    Value(VcpValue),
    #[cfg_attr(
        not(any(target_os = "macos", target_os = "windows", test)),
        allow(dead_code)
    )]
    Unsupported,
}
