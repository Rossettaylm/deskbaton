use serde::{Deserialize, Serialize};

use crate::ids::HandoffId;

/// 本机在交棒流程中的状态。持棒方 = 当前同时拥有画面和键鼠的机器。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "state", content = "handoff_id", rename_all = "snake_case")]
pub enum AgentState {
    Holding,
    Idle,
    HandingOff(HandoffId),
    Receiving(HandoffId),
}

/// 只读设备状态。未知值不同于未接电、未充电或已解锁。
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DeviceStatus {
    pub ac: Option<bool>,
    pub battery: Option<u8>,
    pub charging: Option<bool>,
    pub locked: Option<bool>,
}
