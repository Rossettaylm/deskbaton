use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use baton_core::event::Event;
use baton_core::ids::DeviceId;
use baton_core::state::AgentState;
use baton_core::{Error, Result};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tempfile::NamedTempFile;

use crate::{Agent, lab};

const TICK: Duration = Duration::from_millis(80);
const MAX_REQUEST: u64 = 4096;

#[derive(Debug, Clone, Serialize, Deserialize, clap::Subcommand)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
pub enum Action {
    Status,
    Handoff {
        peer: String,
    },
    ReturnWhenHolding {
        peer: String,
    },
    Show {
        #[arg(value_enum, default_value = "handoff")]
        tab: Tab,
    },
    Hide,
    Screenshot,
    #[cfg(debug_assertions)]
    Reload {
        pid: u32,
    },
    Test,
    Quit,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, clap::ValueEnum)]
#[serde(rename_all = "snake_case")]
pub enum Tab {
    Handoff,
    Devices,
    Local,
}

impl Agent {
    pub(super) fn debug_handoff(&self, peer: &str) -> Result<()> {
        if self.link().local_state() != AgentState::Holding {
            return Err(Error::Input("本机未持棒".into()));
        }
        let snapshot = self.link().snapshot();
        if !snapshot
            .paired
            .iter()
            .any(|entry| entry.peer.name == peer && entry.online)
        {
            return Err(Error::Net("目标未配对或离线".into()));
        }
        self.handoffs.request(Some(DeviceId(peer.to_owned())))?;
        Ok(())
    }

    fn arm_return(&self, peer: DeviceId) -> Result<Value> {
        let link = self.link.clone();
        let snapshot = link.snapshot();
        let online: Vec<_> = snapshot
            .paired
            .iter()
            .filter(|entry| entry.online)
            .collect();
        if link.local_state() != AgentState::Idle
            || !matches!(online.as_slice(), [only] if only.peer.device_id() == peer && only.holding)
        {
            return Err(Error::Input("需由指定的唯一在线对端持棒，本机空闲".into()));
        }
        let armed = self.return_armed.clone();
        if armed.swap(true, std::sync::atomic::Ordering::AcqRel) {
            return Err(Error::Input("正在等待自动交回".into()));
        }
        let handoffs = self.handoffs();
        let hold = Duration::from_secs(if self.lab.is_some() { 1 } else { 5 });
        thread::Builder::new()
            .name("return-baton".into())
            .spawn(move || {
                let deadline = Instant::now() + Duration::from_secs(25);
                let mut held_since = None;
                let mut receiving = false;
                while Instant::now() < deadline && armed.load(std::sync::atomic::Ordering::Acquire)
                {
                    let snapshot = link.snapshot();
                    let mut online = snapshot.paired.iter().filter(|entry| entry.online);
                    let Some(source) = online.next() else { break };
                    if source.peer.device_id() != peer || online.next().is_some() {
                        break;
                    }
                    match link.local_state() {
                        AgentState::Idle if !receiving && held_since.is_none() => {}
                        AgentState::Receiving(_) if held_since.is_none() => receiving = true,
                        AgentState::Holding => {
                            if held_since.get_or_insert_with(Instant::now).elapsed() >= hold
                                && !source.holding
                            {
                                let _ = handoffs.request(Some(peer));
                                armed.store(false, std::sync::atomic::Ordering::Release);
                                return;
                            }
                        }
                        _ => break,
                    }
                    thread::sleep(TICK);
                }
                armed.store(false, std::sync::atomic::Ordering::Release);
                log::warn!("自动交回已取消，状态变化或等待超时");
            })
            .map_err(|err| {
                self.return_armed
                    .store(false, std::sync::atomic::Ordering::Release);
                io_error(err)
            })?;
        Ok(json!({"armed_seconds":25}))
    }

    pub fn debug(&self, action: Action) -> Result<Value> {
        match action {
            Action::Status => {
                let pending = self.clipboard_pending();
                let peers: Vec<_> = self
                    .link()
                    .snapshot()
                    .paired
                    .into_iter()
                    .map(|entry| {
                        let peer = entry.peer;
                        let key = if peer.fingerprint.is_empty() {
                            &peer.name
                        } else {
                            &peer.fingerprint
                        };
                        let count = pending
                            .iter()
                            .find(|(id, _)| id == key)
                            .map_or(0, |(_, count)| *count);
                        json!({
                            "name":peer.name, "online":entry.online, "holding":entry.holding,
                            "input_code":peer.input_code, "pending":count
                        })
                    })
                    .collect();
                Ok(json!({
                    "name":self.me(), "pid":std::process::id(), "lab":self.lab.is_some(),
                    "handoff":self.handoffs.snapshot(),
                    "state":self.link().local_state(), "input_code":self.local_input_code(),
                    "clipboard_sync":self.clipboard_sync(), "peers":peers
                }))
            }
            Action::Handoff { peer } => {
                self.debug_handoff(&peer)?;
                Ok(json!({"queued":true}))
            }
            Action::ReturnWhenHolding { peer } => self.arm_return(DeviceId(peer)),
            Action::Test => {
                lab::exercise(self)?;
                Ok(
                    json!({"pairing":true, "peer_status":true, "roundtrip":true, "clipboard":true, "file":true}),
                )
            }
            Action::Quit if self.lab.is_some() => {
                let _ = self.events().send(Event::Shutdown);
                Ok(json!({"quitting":true}))
            }
            _ => Err(Error::Unsupported("需要面板测试实例")),
        }
    }
}

fn io_error(error: io::Error) -> Error {
    Error::Config(format!("本地调试通道：{error}"))
}

pub fn directory(lab: bool) -> Result<PathBuf> {
    Ok(baton_core::config::data_dir()?.join(if lab { "lab" } else { "debug" }))
}

#[cfg(unix)]
fn restrict(path: &Path) -> Result<()> {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(path, fs::Permissions::from_mode(0o700)).map_err(io_error)
}

#[cfg(windows)]
fn restrict(path: &Path) -> Result<()> {
    use std::os::windows::process::CommandExt;
    use std::process::Command;
    let system =
        PathBuf::from(std::env::var_os("SystemRoot").ok_or(Error::Unsupported("缺少系统目录"))?)
            .join("System32");
    let user = Command::new(system.join("whoami.exe"))
        .creation_flags(0x08000000)
        .args(["/user", "/fo", "csv", "/nh"])
        .output()
        .map_err(io_error)?;
    let output = String::from_utf8_lossy(&user.stdout);
    let sid = output
        .trim()
        .rsplit(',')
        .next()
        .unwrap_or_default()
        .trim_matches('"');
    if !user.status.success() || !sid.starts_with("S-1-") {
        return Err(Error::Config("无法获取当前用户 SID".into()));
    }
    let status = Command::new(system.join("icacls.exe"))
        .creation_flags(0x08000000)
        .arg(path)
        .args([
            "/inheritance:r",
            "/grant:r",
            &format!("*{sid}:(OI)(CI)F"),
            "/q",
        ])
        .output()
        .map_err(io_error)?;
    if !status.status.success() {
        return Err(Error::Config("无法限制调试目录权限".into()));
    }
    Ok(())
}

fn publish(path: &Path, bytes: &[u8]) -> Result<()> {
    let parent = path.parent().ok_or(Error::Unsupported("调试目录无效"))?;
    let mut tmp = NamedTempFile::new_in(parent).map_err(io_error)?;
    tmp.write_all(bytes).map_err(io_error)?;
    tmp.persist(path).map_err(|err| io_error(err.error))?;
    Ok(())
}

fn poll<T: serde::de::DeserializeOwned>(
    session: &Path,
    limit: u64,
    handler: &impl Fn(T) -> Result<Value>,
) -> Result<()> {
    for entry in fs::read_dir(session).map_err(io_error)? {
        let entry = entry.map_err(io_error)?;
        if !entry.file_type().map_err(io_error)?.is_dir()
            || !entry.file_name().to_string_lossy().starts_with("call-")
        {
            continue;
        }
        let call = entry.path();
        let request = call.join("request");
        let Ok(mut file) = File::open(&request) else {
            continue;
        };
        let fresh = file
            .metadata()
            .and_then(|meta| meta.modified())
            .map_err(io_error)?
            .elapsed()
            .is_ok_and(|age| age < Duration::from_secs(5));
        let mut bytes = Vec::new();
        Read::by_ref(&mut file)
            .take(limit + 1)
            .read_to_end(&mut bytes)
            .map_err(io_error)?;
        drop(file);
        fs::remove_file(request).map_err(io_error)?;
        let result = if fresh && bytes.len() as u64 <= limit {
            serde_json::from_slice(&bytes)
                .map_err(|err| Error::Config(err.to_string()))
                .and_then(handler)
        } else {
            Err(Error::Config("调试请求已过期或过大".into()))
        };
        let reply = match result {
            Ok(value) => json!({"ok":value}),
            Err(error) => json!({"error":error.to_string()}),
        };
        publish(&call.join("reply"), reply.to_string().as_bytes())?;
        if reply["ok"]["quitting"] == true {
            let deadline = Instant::now() + Duration::from_secs(1);
            while call.exists() && Instant::now() < deadline {
                thread::sleep(TICK);
            }
        }
    }
    Ok(())
}

pub struct Server {
    stop: mpsc::Sender<()>,
    worker: Option<thread::JoinHandle<()>>,
}

impl Server {
    pub fn start(
        dir: &Path,
        handler: impl Fn(Action) -> Result<Value> + Send + 'static,
    ) -> Result<Self> {
        Self::serve(dir, MAX_REQUEST, handler)
    }

    pub(crate) fn serve<T: serde::de::DeserializeOwned>(
        dir: &Path,
        limit: u64,
        handler: impl Fn(T) -> Result<Value> + Send + 'static,
    ) -> Result<Self> {
        fs::create_dir_all(dir).map_err(io_error)?;
        let guard = File::create(dir.join("server.lock")).map_err(io_error)?;
        guard
            .try_lock()
            .map_err(|_| Error::Config("已有调试实例".into()))?;
        let session = tempfile::Builder::new()
            .prefix("session-")
            .tempdir_in(dir)
            .map_err(io_error)?;
        restrict(session.path())?;
        let active = dir.join("active");
        publish(
            &active,
            session
                .path()
                .file_name()
                .unwrap_or_default()
                .to_string_lossy()
                .as_bytes(),
        )?;
        let (stop, stopped) = mpsc::channel();
        let worker = thread::Builder::new()
            .name("debug-control".into())
            .spawn(move || {
                let _guard = guard;
                while let Err(mpsc::RecvTimeoutError::Timeout) = stopped.recv_timeout(TICK) {
                    if let Err(err) = poll(session.path(), limit, &handler) {
                        log::warn!("{err}");
                    }
                }
                let _ = fs::remove_file(active);
            })
            .map_err(io_error)?;
        Ok(Self {
            stop,
            worker: Some(worker),
        })
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        let _ = self.stop.send(());
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

pub fn request(dir: &Path, action: Action) -> Result<Value> {
    let timeout = if matches!(action, Action::Test) {
        55
    } else {
        12
    };
    call(dir, action, timeout)
}

pub(crate) fn call(dir: &Path, action: impl Serialize, timeout: u64) -> Result<Value> {
    let name = fs::read_to_string(dir.join("active"))
        .map_err(|_| Error::Config("找不到调试实例，请用 --lab 或 --debug-control 启动".into()))?;
    if !name.starts_with("session-") || !name[8..].bytes().all(|byte| byte.is_ascii_alphanumeric())
    {
        return Err(Error::Config("调试会话无效".into()));
    }
    let call = tempfile::Builder::new()
        .prefix("call-")
        .tempdir_in(dir.join(name))
        .map_err(io_error)?;
    let body = serde_json::to_vec(&action).map_err(|err| Error::Config(err.to_string()))?;
    publish(&call.path().join("request"), &body)?;
    let deadline = Instant::now() + Duration::from_secs(timeout);
    loop {
        match fs::read(call.path().join("reply")) {
            Ok(bytes) => {
                let mut reply: Value =
                    serde_json::from_slice(&bytes).map_err(|err| Error::Config(err.to_string()))?;
                if let Some(value) = reply.get_mut("ok") {
                    return Ok(value.take());
                }
                return Err(Error::Config(
                    reply["error"].as_str().unwrap_or("无效的调试回复").into(),
                ));
            }
            Err(err) if err.kind() == io::ErrorKind::NotFound => {}
            Err(err) => return Err(io_error(err)),
        }
        if Instant::now() >= deadline {
            return Err(Error::Timeout);
        }
        thread::sleep(TICK);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn invalid_and_expired_requests_never_reach_the_handler() {
        let dir = tempfile::tempdir().unwrap();
        for body in [r#"{"action":"shell"}"#, r#"{"action":"status"}"#] {
            let call = tempfile::Builder::new()
                .prefix("call-")
                .tempdir_in(dir.path())
                .unwrap();
            let path = call.path().join("request");
            fs::write(&path, body).unwrap();
            if body.contains("status") {
                File::options()
                    .write(true)
                    .open(path)
                    .unwrap()
                    .set_modified(std::time::SystemTime::now() - Duration::from_secs(60))
                    .unwrap();
            }
            let invoked = std::cell::Cell::new(false);
            poll(dir.path(), MAX_REQUEST, &|_: Action| {
                invoked.set(true);
                Ok(Value::Null)
            })
            .unwrap();
            assert!(!invoked.get());
            let answer: Value =
                serde_json::from_slice(&fs::read(call.path().join("reply")).unwrap()).unwrap();
            assert!(answer.get("error").is_some());
        }
    }

    #[test]
    fn explicit_server_enforces_single_owner_and_expires_on_drop() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        assert!(request(root, Action::Status).is_err());
        let server = Server::start(root, |action| match action {
            Action::Status => Ok(json!("ready")),
            _ => Err(Error::Unsupported("只读")),
        })
        .unwrap();
        assert!(Server::start(root, |_| Ok(Value::Null)).is_err());
        assert_eq!(request(root, Action::Status).unwrap(), "ready");
        assert!(request(root, Action::Test).is_err());
        drop(server);
        assert!(request(root, Action::Status).is_err());
        assert!(Server::start(root, |_| Ok(Value::Null)).is_ok());
    }
}
