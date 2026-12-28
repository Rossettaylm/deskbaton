//! 当前用户的设备与文件命令。与调试通道共用原子请求文件，但使用独立目录、独立请求类型。
use std::io::{self, IsTerminal, Write};
use std::path::PathBuf;
use std::time::Duration;

use crate::{Agent, control};
use baton_core::files::{Direction, Phase, SessionId};
use baton_core::ids::DeviceId;
use baton_core::{Error, Result};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

#[derive(Clone, Copy, clap::ValueEnum, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PhoneCapability {
    Status,
    Sleep,
}

#[derive(clap::Subcommand)]
pub enum Command {
    /// 在本机查看手机联动状态、待核对的配对请求和核对码
    Phone,
    /// 核对授权的指定手机与目标电脑，从标准输入读入六位核对码
    ApprovePhone {
        #[arg(long)]
        id: u64,
        #[arg(long)]
        fingerprint: String,
        #[arg(long)]
        target: Option<String>,
        #[arg(long)]
        control: bool,
        #[arg(long)]
        follow: bool,
        #[arg(long)]
        output: bool,
    },
    /// 立即解除本机与这部手机的配对
    RevokePhone { fingerprint: String },
    /// 允许或停止向已核对身份的手机提供本机唤醒地址和点亮输出权限
    PhoneWake {
        fingerprint: String,
        #[arg(value_parser = ["on", "off"])]
        mode: String,
    },
    /// 设置指定手机查看本机状态或请求睡眠的权限，不执行电源操作
    PhonePermission {
        fingerprint: String,
        #[arg(value_enum)]
        capability: PhoneCapability,
        #[arg(value_parser = ["on", "off"])]
        mode: String,
    },
    /// 授权或停用手机「玩 Switch」选择本机 HDMI 1 预设，回程可能需要显示器按键
    PhoneHdmi1 {
        fingerprint: String,
        #[arg(value_parser = ["on", "off"])]
        mode: String,
    },
    /// 列出已配对的电脑
    Devices {
        #[arg(long)]
        json: bool,
    },
    /// 按完整配对指纹开启或关闭本机电量、供电与锁屏状态共享
    ShareStatus {
        #[arg(long)]
        to: String,
        #[arg(value_parser = ["on", "off"])]
        mode: String,
    },
    /// 将文件或目录发送到已配对的电脑
    Send {
        /// 指定唯一设备名或完整配对指纹
        #[arg(long)]
        to: Option<String>,
        /// 等待对端确认全部保存
        #[arg(long)]
        wait: bool,
        #[arg(required = true)]
        paths: Vec<PathBuf>,
    },
}
#[derive(Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum Request {
    Phone {},
    ApprovePhone {
        approval: baton_net::Approval,
    },
    RevokePhone {
        fingerprint: String,
    },
    PhoneHdmi1 {
        fingerprint: String,
        enabled: bool,
    },
    PhoneWake {
        fingerprint: String,
        enabled: bool,
    },
    PhonePermission {
        fingerprint: String,
        capability: PhoneCapability,
        enabled: bool,
    },
    Devices,
    ShareStatus {
        fingerprint: String,
        enabled: bool,
    },
    Send {
        device: Target,
        paths: Vec<PathBuf>,
    },
    Result {
        peer: String,
        id: SessionId,
    },
}
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
struct Target {
    name: String,
    fingerprint: String,
    online: bool,
}
fn directory(lab: bool) -> Result<PathBuf> {
    Ok(baton_core::config::data_dir()?.join(if lab { "lab-send" } else { "send" }))
}

pub fn start(agent: &Agent, lab: bool) -> Result<control::Server> {
    let link = agent.link().clone();
    let files = agent.files().clone();
    control::Server::serve(&directory(lab)?, 1024 * 1024, move |request: Request| {
        let paired = || {
            link.snapshot()
                .paired
                .into_iter()
                .map(|p| Target {
                    name: p.peer.name,
                    fingerprint: p.peer.fingerprint,
                    online: p.online,
                })
                .collect::<Vec<_>>()
        };
        match request {
            Request::Phone {} => Ok(json!(link.phone())),
            Request::ApprovePhone { approval } => {
                link.decide_phone(approval, true)?;
                Ok(json!(true))
            }
            Request::RevokePhone { fingerprint } => {
                link.revoke_phone(&fingerprint)?;
                Ok(json!(true))
            }
            Request::PhonePermission {
                fingerprint,
                capability,
                enabled,
            } => {
                match capability {
                    PhoneCapability::Status => link.set_phone_status(&fingerprint, enabled)?,
                    PhoneCapability::Sleep => link.set_phone_sleep(&fingerprint, enabled)?,
                }
                Ok(json!(true))
            }
            Request::PhoneWake {
                fingerprint,
                enabled,
            } => {
                link.set_phone_wake(&fingerprint, enabled)?;
                Ok(json!(link.phone().wake_enabled))
            }
            Request::PhoneHdmi1 {
                fingerprint,
                enabled,
            } => {
                link.set_phone_hdmi1(&fingerprint, enabled)?;
                Ok(json!(link.phone().hdmi1_enabled))
            }
            Request::Devices => {
                let devices: Vec<_> = link.snapshot().paired.into_iter().map(|p| {
                    json!({
                        "name": p.peer.name, "fingerprint": p.peer.fingerprint, "online": p.online,
                        "share_status": p.share_status, "status": p.status,
                        "status_age_secs": p.status_age_secs, "last_seen_secs": p.last_seen_secs,
                    })
                }).collect();
                Ok(Value::Array(devices))
            }
            Request::ShareStatus {
                fingerprint,
                enabled,
            } => {
                let fp = baton_net::auth::parse_fingerprint(&fingerprint)
                    .ok_or_else(|| Error::Config("请指定完整配对指纹".into()))?;
                link.set_share_status(&fp, enabled)?;
                Ok(json!(true))
            }
            Request::Send { device, paths } => {
                let peers = paired();
                let target = select(&peers, Some(&device.name))?;
                if target.fingerprint != device.fingerprint {
                    return Err(Error::File("配对身份已改变，请重新选择".into()));
                }
                if paths.is_empty()
                    || paths.iter().any(|p| {
                        !p.is_absolute()
                            || p.file_name().is_none()
                            || p.is_symlink()
                            || !(p.is_file() || p.is_dir())
                    })
                {
                    return Err(Error::File("路径失效或不支持，未发送".into()));
                }
                let id = files.send(&DeviceId(device.name), &paths)?;
                Ok(json!(id))
            }
            Request::Result { peer, id } => {
                let view = files
                    .snapshot()
                    .into_iter()
                    .find(|s| s.id == id && s.peer.0 == peer && s.direction == Direction::Send)
                    .ok_or_else(|| Error::File("会话已结束，无法确认送达".into()))?;
                match view.phase {
                    Phase::Done { failed: 0, .. } => Ok(json!(true)),
                    Phase::Done { failed, .. } => {
                        Err(Error::File(format!("{failed} 个文件未送达")))
                    }
                    Phase::Failed { reason } => Err(Error::File(reason)),
                    Phase::Rejected { .. } => Err(Error::File("对端未接收".into())),
                    Phase::Canceled { .. } => Err(Error::File("已取消".into())),
                    _ => Ok(json!(false)),
                }
            }
        }
    })
}

fn select<'a>(targets: &'a [Target], to: Option<&str>) -> Result<&'a Target> {
    let mut found = targets.iter().filter(|t| {
        to.is_none_or(|name| name == t.name || (!name.is_empty() && name == t.fingerprint))
    });
    match (found.next(), found.next()) {
        (Some(t), None) => Ok(t),
        (None, _) => Err(Error::File("未找到已配对的目标电脑".into())),
        _ => Err(Error::File("存在多个目标，请用 --to 指定唯一设备".into())),
    }
}
fn parse<T: serde::de::DeserializeOwned>(v: Value) -> Result<T> {
    serde_json::from_value(v).map_err(|e| Error::File(format!("命令回复无效：{e}")))
}
impl Command {
    pub fn run(self, lab: bool) -> Result<()> {
        let dir = directory(lab)?;
        let call = |req| {
            if !dir.join("active").is_file() {
                return Err(Error::Config("请先启动 DeskBaton 面板或 agent".into()));
            }
            control::call(&dir, req, 60)
        };
        match self {
            Self::Phone => {
                println!("{}", call(Request::Phone {})?);
                return Ok(());
            }
            Self::ApprovePhone {
                id,
                fingerprint,
                target,
                control,
                follow,
                output,
            } => {
                if io::stdin().is_terminal() {
                    eprintln!("请核对手机和电脑名称、权限与指纹，输入手机显示的六位核对码");
                }
                let mut code = String::new();
                io::stdin()
                    .read_line(&mut code)
                    .map_err(|e| Error::Config(e.to_string()))?;
                let approval = baton_net::Approval {
                    id,
                    fingerprint,
                    target,
                    code: code.trim().to_owned(),
                    permissions: baton_net::Permissions {
                        control,
                        follow,
                        output,
                    },
                };
                call(Request::ApprovePhone { approval })?;
                println!("本机已同意，请在手机确认配对结果");
                return Ok(());
            }
            Self::RevokePhone { fingerprint } => {
                call(Request::RevokePhone { fingerprint })?;
                println!("已解除手机配对");
                return Ok(());
            }
            Self::PhonePermission {
                fingerprint,
                capability,
                mode,
            } => {
                call(Request::PhonePermission {
                    fingerprint,
                    capability,
                    enabled: mode == "on",
                })?;
                println!("已更新手机权限");
                return Ok(());
            }
            Self::PhoneWake { fingerprint, mode } => {
                let enabled = mode == "on";
                let result = call(Request::PhoneWake {
                    fingerprint,
                    enabled,
                })?;
                if result.as_bool() != Some(enabled) {
                    return Err(Error::Config("唤醒授权状态已变化，请重新核对".into()));
                }
                println!(
                    "{}",
                    if enabled {
                        "已允许手机保存网卡地址并唤醒本机"
                    } else {
                        "已关闭手机唤醒权限，手机下次连接时清除地址"
                    }
                );
                return Ok(());
            }
            Self::PhoneHdmi1 { fingerprint, mode } => {
                let enabled = mode == "on";
                let result = call(Request::PhoneHdmi1 {
                    fingerprint,
                    enabled,
                })?;
                if result.as_bool() != Some(enabled) {
                    return Err(Error::Config("HDMI 1 授权状态已变化，请重新核对".into()));
                }
                println!(
                    "{}",
                    if enabled {
                        "已允许手机选择 HDMI 1"
                    } else {
                        "已关闭手机 HDMI 1 权限"
                    }
                );
                return Ok(());
            }
            _ => {}
        }
        if let Self::ShareStatus { to, mode } = self {
            call(Request::ShareStatus {
                fingerprint: to,
                enabled: mode == "on",
            })?;
            return Ok(());
        }
        let devices = call(Request::Devices)?;
        if matches!(self, Self::Devices { json: true }) {
            println!("{devices}");
            return Ok(());
        }
        let targets: Vec<Target> = parse(devices)?;
        let show = || {
            for (i, t) in targets.iter().enumerate() {
                println!(
                    "{}  {}  {}  {}",
                    i + 1,
                    t.name,
                    if t.online { "在线" } else { "离线" },
                    t.fingerprint
                );
            }
        };
        let Self::Send { to, wait, paths } = self else {
            show();
            return Ok(());
        };
        let device = if targets.len() > 1 && to.is_none() && io::stdin().is_terminal() {
            show();
            eprint!("选择目标编号，回车取消：");
            let _ = io::stderr().flush();
            let mut answer = String::new();
            io::stdin()
                .read_line(&mut answer)
                .map_err(|e| Error::File(e.to_string()))?;
            answer
                .trim()
                .parse::<usize>()
                .ok()
                .and_then(|n| n.checked_sub(1))
                .and_then(|i| targets.get(i))
                .ok_or_else(|| Error::File("未选择目标".into()))?
        } else {
            select(&targets, to.as_deref())?
        };
        let paths = paths
            .into_iter()
            .map(|p| {
                if p.is_symlink() {
                    return Err(Error::File("不能发送符号链接".into()));
                }
                let path = std::fs::canonicalize(&p)
                    .map_err(|e| Error::File(format!("{}：{e}", p.display())))?;
                Ok(path)
            })
            .collect::<Result<Vec<_>>>()?;
        let id: SessionId = parse(call(Request::Send {
            device: device.clone(),
            paths,
        })?)?;
        if wait {
            while !parse::<bool>(call(Request::Result {
                peer: device.name.clone(),
                id,
            })?)? {
                std::thread::sleep(Duration::from_millis(200))
            }
            println!("已送达 {}", device.name);
        } else {
            println!("已提交给 {}，任务 {id}", device.name)
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn local_wake_grant_cannot_specify_a_network_address() {
        assert!(
            serde_json::from_str::<Request>(
                r#"{"op":"phone_wake","fingerprint":"x","enabled":true}"#
            )
            .is_ok()
        );
        assert!(
            serde_json::from_str::<Request>(
                r#"{"op":"phone_wake","fingerprint":"x","enabled":true,"ip":"10.0.0.1"}"#
            )
            .is_err()
        );
    }

    #[test]
    fn local_power_grants_never_accept_an_action_or_an_implicit_target() {
        for capability in ["status", "sleep"] {
            let mut grant = json!({"op":"phone_permission","fingerprint":"a".repeat(64),"capability":capability,"enabled":true});
            assert!(serde_json::from_value::<Request>(grant.clone()).is_ok());
            grant.as_object_mut().unwrap().remove("fingerprint");
            assert!(serde_json::from_value::<Request>(grant).is_err());
        }
        assert!(serde_json::from_value::<Request>(json!({"op":"phone_permission","fingerprint":"a".repeat(64),"capability":"shutdown","enabled":true})).is_err());
    }

    #[test]
    fn local_phone_approval_requires_the_reviewed_identity_and_code() {
        assert!(
            serde_json::from_str::<Request>(
                r#"{"op":"phone_hdmi1","fingerprint":"x","enabled":true}"#
            )
            .is_ok()
        );
        assert!(
            serde_json::from_str::<Request>(
                r#"{"op":"phone_hdmi1","fingerprint":"x","enabled":true,"code":17}"#
            )
            .is_err()
        );
        let mut req = json!({"op":"approve_phone","approval":{"id":3,"fingerprint":"a".repeat(64),"target":"b".repeat(64),"code":"001234","permissions":{"control":true,"follow":true,"output":false}}});
        assert!(serde_json::from_value::<Request>(req.clone()).is_ok());
        req["approval"].as_object_mut().unwrap().remove("code");
        assert!(serde_json::from_value::<Request>(req).is_err());
        assert!(serde_json::from_str::<Request>(r#"{"op":"phone","target":"arbitrary"}"#).is_err());
    }
    #[test]
    fn no_implicit_online_preference_or_debug_commands() {
        let targets = [
            Target {
                name: "Win".into(),
                fingerprint: "a".into(),
                online: true,
            },
            Target {
                name: "Mac".into(),
                fingerprint: "b".into(),
                online: false,
            },
        ];
        assert!(select(&targets, None).is_err());
        assert_eq!(select(&targets, Some("b")).unwrap(), &targets[1]);
        assert_eq!(select(&targets[..1], None).unwrap(), &targets[0]);
        assert!(select(&targets, Some("unknown")).is_err());
        assert!(serde_json::from_str::<Request>(r#"{"action":"quit"}"#).is_err());
    }
}
