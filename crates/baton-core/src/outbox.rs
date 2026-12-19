//! 剪贴板同步使用配对身份区分对端。

use crate::ids::DeviceId;

/// 已配对对端在这一轮分发时的状态。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PeerRef {
    /// 发件箱键：证书指纹；没有档案时用 [`DeviceId`]。
    pub key: String,
    pub to: DeviceId,
    pub online: bool,
}
