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

#[derive(clap::Subcommand)]
pub enum Command {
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
    Devices,
    ShareStatus { fingerprint: String, enabled: bool },
    Send { device: Target, paths: Vec<PathBuf> },
    Result { peer: String, id: SessionId },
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
