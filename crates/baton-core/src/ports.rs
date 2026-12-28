//! 端口接口：核心层依赖的外部能力。各平台 crate 实现这些 trait，由 agent 组装后注入 [`crate::coordinator::Coordinator`]。

use std::net::IpAddr;
use std::time::Duration;

use crate::channel::ChannelId;
use crate::config::WakeMethod;
use crate::ids::{DeviceId, DisplayId, HandoffId, InputCode, MacAddr};
use crate::participant::Payload;
use crate::protocol::Message;
use crate::state::AgentState;
use crate::{Error, Result};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DisplayInfo {
    pub id: DisplayId,
    pub vendor: String,
    pub model: String,
    pub serial: Option<String>,
}

impl DisplayInfo {
    /// `matcher` 为 `"auto"` 时要求恰好一台显示器，否则按型号子串匹配。
    pub fn select(displays: Vec<DisplayInfo>, matcher: &str) -> Result<DisplayInfo> {
        if matcher == "auto" {
            return match <[DisplayInfo; 1]>::try_from(displays) {
                Ok([only]) => Ok(only),
                Err(displays) if displays.is_empty() => {
                    Err(Error::Ddc("未发现支持 DDC/CI 的外接显示器".into()))
                }
                Err(_) => Err(Error::Config(
                    "发现多台显示器，请指定型号（display.match）".into(),
                )),
            };
        }
        displays
            .into_iter()
            .find(|d| d.model.contains(matcher))
            .ok_or_else(|| Error::Config(format!("没有型号包含「{matcher}」的显示器")))
    }
}

/// 显示器输入源控制（DDC/CI）。
pub trait DisplayControl: Send + Sync {
    fn list(&self) -> Result<Vec<DisplayInfo>>;
    /// 多数显示器只在本机是当前活跃输入时才响应。
    fn get_input(&self, display: &DisplayId) -> Result<InputCode>;
    fn set_input(&self, display: &DisplayId, input: InputCode) -> Result<()>;
}

/// 本机电源控制。
pub trait PowerControl: Send + Sync {
    /// 在 `duration` 内阻止本机睡眠（包括合盖睡眠）。到期或 guard 被释放后恢复系统原有策略。
    /// `Duration::MAX` 表示一直保持到 guard 被释放。多个 guard 可以重叠，最后一个结束时才恢复。
    fn stay_awake(&self, duration: Duration) -> Result<AwakeGuard>;
    /// 点亮本机显示输出，接棒前调用。
    fn wake_display(&self) -> Result<()>;
    /// 恢复上次运行（可能异常退出）残留的睡眠设置，agent 启动时调用。
    fn restore_sleep(&self) -> Result<()>;
    fn sleep_protected(&self) -> bool {
        false
    }
    /// 仅请求本机进入睡眠，不改变系统策略或禁用唤醒源。
    fn request_sleep(&self) -> Result<()> {
        Err(crate::Error::Unsupported("本机睡眠"))
    }
}

/// 释放时恢复系统睡眠策略。
pub struct AwakeGuard {
    release: Option<Box<dyn FnOnce() + Send>>,
}

impl AwakeGuard {
    pub fn new(release: impl FnOnce() + Send + 'static) -> Self {
        Self {
            release: Some(Box::new(release)),
        }
    }

    pub fn noop() -> Self {
        Self { release: None }
    }
}

impl Drop for AwakeGuard {
    fn drop(&mut self) {
        if let Some(release) = self.release.take() {
            release();
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WakeTarget {
    pub device_id: DeviceId,
    pub wol_mac: Option<MacAddr>,
    /// 对端最后已知的 IP，用于单播魔术包。
    pub last_ip: Option<IpAddr>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WakeOutcome {
    /// 唤醒信号已发出，需等待对端心跳恢复来确认。
    Sent,
    /// 无法自动唤醒，需要用户操作（附提示文案）。
    NeedsUser(String),
}

/// 唤醒睡眠中的对端。
pub trait Waker: Send + Sync {
    fn method(&self) -> WakeMethod;
    fn wake(&self, target: &WakeTarget) -> Result<WakeOutcome>;
}

/// 键鼠路由：控制权移动时让键鼠跟随。
pub trait InputRouter: Send + Sync {
    /// 本机成为持棒方后调用。
    fn acquire(&self) -> Result<()>;
    /// 本机把控制权交给 `to` 之前调用。
    fn release(&self, to: &DeviceId) -> Result<()>;
}

/// 本机键鼠活动。显示器 KVM 让键鼠跟着画面走，本机刚收到输入说明画面此刻在本机。
pub trait InputActivity: Send + Sync {
    /// 距离最近一次键鼠输入的时长。
    fn idle(&self) -> Result<Duration>;
}

/// 与其他 agent 的通信链路。握手和心跳由链路自己维护，收到的内容以 [`crate::event::Event`] 交给协调器。
pub trait PeerLink: Send + Sync {
    /// 经控制通道发送，优先于数据通道。
    fn send(&self, to: &DeviceId, msg: &Message) -> Result<()>;
    /// 经数据通道发送：排队后立即返回，不等传输完成。
    fn send_data(
        &self,
        to: &DeviceId,
        channel: ChannelId,
        handoff_id: HandoffId,
        payload: Payload,
    ) -> Result<()>;
    /// 本机当前状态，随心跳发给对端。
    fn set_local_state(&self, state: AgentState);
}

/// 面向用户的提示（首版输出到终端，后续接托盘通知）。
pub trait Notifier: Send + Sync {
    fn notify(&self, message: &str);

    fn handoff_changed(&self, progress: &crate::coordinator::HandoffProgress) {
        if let Some(message) = &progress.message {
            self.notify(message);
        }
    }
}

/// 系统剪贴板上的一份内容；交棒时只带其中一种。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClipboardContent {
    Text(String),
    ImagePng(Vec<u8>),
}

impl ClipboardContent {
    pub fn format(&self) -> &'static str {
        match self {
            Self::Text(_) => "text/plain",
            Self::ImagePng(_) => "image/png",
        }
    }

    pub fn bytes(&self) -> &[u8] {
        match self {
            Self::Text(text) => text.as_bytes(),
            Self::ImagePng(bytes) => bytes,
        }
    }
}

/// 一次系统剪贴板读取的结果。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClipboardRead {
    Empty,
    Sensitive,
    Content(ClipboardContent),
}

/// 本机系统剪贴板。
pub trait ClipboardAccess: Send + Sync {
    /// 系统复制序号。同值再次复制也会改变；无序号的后端回退为内容比较。
    fn revision(&self) -> Option<u64> {
        None
    }

    fn read(&self) -> Result<ClipboardRead>;
    fn write(&self, content: &ClipboardContent) -> Result<()>;
    /// 原生实现完成图片解码后，在写入前再核对复制序号。
    fn write_at(&self, content: &ClipboardContent, revision: Option<u64>) -> Result<()> {
        if self.revision() != revision {
            return Err(crate::Error::Clipboard("本机已有新复制".into()));
        }
        self.write(content)
    }
}

/// 只读采集，不唤醒显示器、不申请保持唤醒。
pub trait StatusSource: Send + Sync {
    fn sample(&self) -> Result<crate::state::DeviceStatus>;
}

/// 只读系统默认播放设备名称，不推断外部音箱的实际输入。
pub trait AudioOutput: Send + Sync {
    fn output_name(&self) -> Result<String>;
}
