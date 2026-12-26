use std::net::IpAddr;

use crate::channel::ChannelId;
use crate::ids::{DeviceId, HandoffId, InputCode, MacAddr, Platform};
use crate::participant::Payload;
use crate::protocol::Message;

/// 对端在握手时声明的信息，或设备档案里记下的信息。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PeerInfo {
    pub device_id: DeviceId,
    pub platform: Option<Platform>,
    pub input_code: Option<InputCode>,
    pub wol_mac: Option<MacAddr>,
    /// 对端最后已知的 IP，用于单播魔术包。
    pub ip: Option<IpAddr>,
}

/// 驱动协调器的全部输入：热键、链路事件、对端消息。
#[derive(Debug, Clone, PartialEq)]
pub enum Event {
    Hotkey,
    /// 用户在面板上点了某台电脑：与热键走同一流程，目标由用户指定。
    HandoffTo(DeviceId),
    /// 显式复核画面，不改变输入源或键鼠。
    CheckPosition(u64),
    /// 在目标电脑点亮输出，等待显示器搜源。不能改变输入源或键鼠。
    PrepareDisplay {
        revision: u64,
        expires: std::time::Instant,
    },
    /// 选择授权的外部预设。网络请求不能提供接口编码。
    SelectHdmi1 {
        request: u64,
        expires: std::time::Instant,
    },
    /// 本机输入源编码学到了，或被重新识别清空。
    LocalInputCode(Option<InputCode>),
    /// 本机名称在面板里改了；不是线上消息。
    LocalName(DeviceId),
    /// 握手完成。
    PeerOnline(PeerInfo),
    /// 在线对端的信息变了（如输入源编码）。`input_code` 按原值替换，其余字段为空时保留旧值。
    PeerUpdated(PeerInfo),
    /// 连续 3 次没收到心跳，或连接断开。
    PeerOffline(DeviceId),
    /// 用户取消了与该设备的配对。
    PeerRemoved(DeviceId),
    /// 本机因网络原因从睡眠醒来（如 Wi-Fi 魔术包）。平台已过滤 `rtc` 等定时暗唤醒。
    NetworkWake,
    /// 要给离线的对端发文件：只跑唤醒链，不进入交棒。
    WakeFor(DeviceId),
    Message {
        from: DeviceId,
        message: Message,
    },
    /// 数据通道上一次完整、校验通过的传输。
    Data {
        from: DeviceId,
        channel: ChannelId,
        handoff_id: HandoffId,
        payload: Payload,
    },
    Shutdown,
}
