use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use baton_core::config::{Config, InputPreset, PeerConfig};
use baton_core::files::Phase;
use baton_core::ids::{DisplayId, InputCode};
use baton_core::ports::{
    AwakeGuard, ClipboardAccess, ClipboardContent, ClipboardRead, DisplayControl, DisplayInfo,
    Notifier, PowerControl,
};
use baton_core::state::AgentState;
use baton_core::{Error, Result};
use tempfile::TempDir;

use crate::{Agent, Options, lock};

const LOCAL: InputCode = InputCode(1);
const REMOTE: InputCode = InputCode(2);
const PEER: &str = "Lab-Peer";

#[derive(Clone)]
pub struct Monitor {
    current: Arc<Mutex<InputCode>>,
    mine: InputCode,
}

impl Default for Monitor {
    fn default() -> Self {
        Self {
            current: Arc::new(Mutex::new(LOCAL)),
            mine: LOCAL,
        }
    }
}

impl DisplayControl for Monitor {
    fn list(&self) -> Result<Vec<DisplayInfo>> {
        Ok(vec![DisplayInfo {
            id: DisplayId("lab".into()),
            vendor: "DeskBaton".into(),
            model: "模拟显示器".into(),
            serial: None,
        }])
    }

    fn get_input(&self, _: &DisplayId) -> Result<InputCode> {
        let input = *lock(&self.current);
        if input != self.mine {
            return Err(Error::Ddc("模拟输入未激活".into()));
        }
        Ok(input)
    }

    fn set_input(&self, _: &DisplayId, input: InputCode) -> Result<()> {
        let mut current = lock(&self.current);
        if *current != self.mine || !matches!(input, LOCAL | REMOTE) {
            return Err(Error::Ddc("模拟输入未激活或目标无效".into()));
        }
        *current = input;
        Ok(())
    }
}

pub(super) struct Power;

impl PowerControl for Power {
    fn stay_awake(&self, _: Duration) -> Result<AwakeGuard> {
        Ok(AwakeGuard::noop())
    }

    fn wake_display(&self) -> Result<()> {
        Ok(())
    }

    fn restore_sleep(&self) -> Result<()> {
        Ok(())
    }
}

pub(super) struct Clipboard(Mutex<ClipboardRead>);

impl ClipboardAccess for Clipboard {
    fn read(&self) -> Result<ClipboardRead> {
        Ok(lock(&self.0).clone())
    }

    fn write(&self, content: &ClipboardContent) -> Result<()> {
        *lock(&self.0) = ClipboardRead::Content(content.clone());
        Ok(())
    }
}

struct Quiet;

impl Notifier for Quiet {
    fn notify(&self, message: &str) {
        log::info!("模拟对端：{message}");
    }
}

pub(super) struct Side {
    pub display: Monitor,
    pub clipboard: Arc<Clipboard>,
    dir: TempDir,
    peer: Option<Box<Agent>>,
}

pub fn config() -> Config {
    let mut config = Config::default();
    config.display.input_code = Some(LOCAL);
    config.display.inputs = vec![
        InputPreset::new("模拟 USB-C", LOCAL.0),
        InputPreset::new("模拟 DP", REMOTE.0),
    ];
    config.power.wake_chain.clear();
    config
}

fn io_error(error: std::io::Error) -> Error {
    Error::File(format!("测试目录：{error}"))
}

fn start_side(mut options: Options, display: Monitor, peer: Option<Box<Agent>>) -> Result<Agent> {
    let dir = tempfile::tempdir().map_err(io_error)?;
    options.data_dir = dir.path().to_owned();
    std::fs::create_dir(dir.path().join("received")).map_err(io_error)?;
    options.config.display.input_code = Some(display.mine);
    Agent::start_inner(
        options,
        Some(Side {
            display,
            clipboard: Arc::new(Clipboard(Mutex::new(ClipboardRead::Empty))),
            dir,
            peer,
        }),
    )
}

pub fn start(mut options: Options, display: Monitor) -> Result<Agent> {
    let mut secret = [0u8; 32];
    getrandom::fill(&mut secret).map_err(|err| Error::Config(format!("生成临时令牌：{err}")))?;
    let mut config = config();
    config.network.token = Some(baton_net::auth::to_hex(&secret));
    config.name = Some(PEER.into());
    let peer = start_side(
        Options {
            config: config.clone(),
            data_dir: Default::default(),
            notifier: Box::new(Quiet),
            observer: None,
            file_observer: None,
            on_stopped: Box::new(|| {}),
        },
        Monitor {
            current: display.current.clone(),
            mine: REMOTE,
        },
        None,
    )?;
    config.name = Some("Lab-Local".into());
    config.peers.push(PeerConfig {
        name: PEER.into(),
        address: Some(peer.link.local_addr().to_string()),
        wol_mac: None,
    });
    options.config = config;
    start_side(options, display, Some(Box::new(peer)))
}

fn wait_until(what: &str, condition: impl Fn() -> bool) -> Result<()> {
    let deadline = Instant::now() + Duration::from_secs(8);
    while !condition() {
        if Instant::now() >= deadline {
            return Err(Error::Net(format!("模拟测试超时：{what}")));
        }
        std::thread::sleep(Duration::from_millis(40));
    }
    Ok(())
}

pub(super) fn exercise(local: &Agent) -> Result<()> {
    let side = local
        .lab
        .as_ref()
        .ok_or(Error::Unsupported("只允许在测试实例运行"))?;
    let peer = side
        .peer
        .as_deref()
        .ok_or(Error::Unsupported("模拟对端不可用"))?;
    let other = peer
        .lab
        .as_ref()
        .ok_or(Error::Unsupported("模拟对端未初始化"))?;
    wait_until("TLS 配对", || {
        local.link.is_online(peer.me()) && peer.link.is_online(local.me())
    })?;
    let transfer = |from: &Agent, to: &Agent| -> Result<()> {
        from.debug_handoff(&to.me().0)?;
        wait_until("交棒与心跳", || {
            from.link.local_state() == AgentState::Idle
                && to.link.local_state() == AgentState::Holding
                && from
                    .link
                    .snapshot()
                    .paired
                    .iter()
                    .any(|entry| entry.holding && entry.peer.device_id() == *to.me())
        })
    };
    if peer.link.local_state() == AgentState::Holding {
        transfer(peer, local)?;
    }
    wait_until("初始持棒", || {
        local.link.local_state() == AgentState::Holding
    })?;
    wait_until("对端确认持棒方", || {
        peer.link
            .snapshot()
            .paired
            .iter()
            .any(|entry| entry.holding)
    })?;
    peer.debug(crate::control::Action::ReturnWhenHolding {
        peer: local.me().0.clone(),
    })?;
    transfer(local, peer)?;
    wait_until("自动交回", || {
        local.link.local_state() == AgentState::Holding
            && peer.link.local_state() == AgentState::Idle
            && peer
                .link
                .snapshot()
                .paired
                .iter()
                .any(|entry| entry.holding)
    })?;

    let probe = tempfile::Builder::new()
        .prefix("probe-")
        .tempfile_in(side.dir.path())
        .map_err(io_error)?;
    let name = probe
        .path()
        .file_name()
        .ok_or(Error::Unsupported("测试文件名"))?
        .to_owned();
    let text = format!("DeskBaton 测试 {}", name.to_string_lossy());
    let clip = ClipboardContent::Text(text.clone());
    side.clipboard.write(&clip)?;
    wait_until(
        "内存剪贴板",
        || matches!(other.clipboard.read(), Ok(ClipboardRead::Content(value)) if value == clip),
    )?;
    std::fs::write(probe.path(), text.as_bytes()).map_err(io_error)?;
    let id = local.files.send(peer.me(), &[probe.path().to_owned()])?;
    let received = other.dir.path().join("received").join(name);
    wait_until("文件会话", || {
        [local, peer].iter().all(|agent| {
            agent.files.snapshot().iter().any(|session| {
                session.id == id
                    && matches!(
                        session.phase,
                        Phase::Done {
                            received: 1,
                            failed: 0
                        }
                    )
            })
        })
    })?;
    if std::fs::read(&received).map_err(io_error)? != text.as_bytes() {
        return Err(Error::File("测试文件内容不一致".into()));
    }
    std::fs::remove_file(received).map_err(io_error)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inactive_monitor_cannot_read_or_write() {
        let monitor = Monitor::default();
        let display = DisplayId("lab".into());
        assert!(monitor.set_input(&display, InputCode(99)).is_err());
        monitor.set_input(&display, REMOTE).unwrap();
        assert!(monitor.get_input(&display).is_err());
        assert!(monitor.set_input(&display, LOCAL).is_err());
    }

    #[test]
    fn isolated_pair_can_repeat_probes() {
        let agent = start(
            Options {
                config: Config::default(),
                data_dir: Default::default(),
                notifier: Box::new(Quiet),
                observer: None,
                file_observer: None,
                on_stopped: Box::new(|| {}),
            },
            Monitor::default(),
        )
        .unwrap();
        assert!(agent.link.local_addr().ip().is_loopback());
        assert!(agent.debug_handoff("unknown").is_err());
        exercise(&agent).unwrap();
        exercise(&agent).unwrap();
        assert_eq!(agent.link.local_state(), AgentState::Holding);
        let result = agent.debug(crate::control::Action::Status).unwrap();
        assert_eq!(result["peers"][0]["pending"], 0);
        assert!(result["peers"][0].get("fingerprint").is_none());
        assert!(!result.to_string().contains("probe-"));
        assert!(
            agent
                .debug(crate::control::Action::ReturnWhenHolding { peer: PEER.into() })
                .is_err()
        );
    }
}
