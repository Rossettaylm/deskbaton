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
const GAME: InputCode = InputCode(3);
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
        if *current != self.mine || !matches!(input, LOCAL | REMOTE | GAME) {
            return Err(Error::Ddc("模拟输入未激活或目标无效".into()));
        }
        *current = input;
        Ok(())
    }
}

#[derive(Default, Clone)]
pub(super) struct Power {
    #[cfg(test)]
    sleeps: Arc<Mutex<usize>>,
    #[cfg(test)]
    reject: Arc<Mutex<bool>>,
}

#[cfg(test)]
impl Power {
    fn sleep_count(&self) -> usize {
        *lock(&self.sleeps)
    }
}

impl baton_core::ports::AudioOutput for Power {
    fn output_name(&self) -> Result<String> {
        Ok("模拟输出".to_owned())
    }
}

impl baton_core::ports::StatusSource for Power {
    fn sample(&self) -> Result<baton_core::state::DeviceStatus> {
        Ok(baton_core::state::DeviceStatus {
            ac: Some(true),
            battery: Some(82),
            charging: Some(false),
            locked: Some(true),
        })
    }
}

impl PowerControl for Power {
    fn stay_awake(&self, _: Duration) -> Result<AwakeGuard> {
        Ok(AwakeGuard::noop())
    }

    fn wake_display(&self) -> Result<()> {
        Ok(())
    }

    fn request_sleep(&self) -> Result<()> {
        #[cfg(test)]
        {
            *lock(&self.sleeps) += 1;
            if *lock(&self.reject) {
                return Err(Error::Power("模拟系统拒绝睡眠".into()));
            }
        }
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
    pub power: Power,
    pub display: Monitor,
    pub clipboard: Arc<Clipboard>,
    dir: TempDir,
    peer: Option<Box<Agent>>,
    #[cfg(test)]
    pub test_address: Option<std::net::SocketAddr>,
}

#[cfg(test)]
impl Side {
    pub(super) fn is_local(&self) -> bool {
        self.display.mine == LOCAL
    }
}

pub fn config() -> Config {
    let mut config = Config::default();
    config.display.input_code = Some(LOCAL);
    config.display.inputs = vec![
        InputPreset::new("模拟 USB-C", LOCAL.0),
        InputPreset::new("模拟 DP", REMOTE.0),
        InputPreset::new("HDMI 1", GAME.0),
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
            power: Power::default(),
            display,
            #[cfg(test)]
            test_address: None,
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
    wait_for(what, Duration::from_secs(8), condition)
}
fn wait_for(what: &str, limit: Duration, condition: impl Fn() -> bool) -> Result<()> {
    let deadline = Instant::now() + limit;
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
    let fp = baton_net::auth::parse_fingerprint(&local.link.snapshot().fingerprint)
        .ok_or(Error::Unsupported("模拟设备指纹"))?;
    peer.link.set_share_status(&fp, true)?;
    wait_until("接收模拟对端状态", || {
        local.link.snapshot().paired.iter().any(|p| {
            p.status
                .is_some_and(|s| s.battery == Some(82) && s.locked == Some(true))
        })
    })?;
    let transfer = |from: &Agent, to: &Agent| -> Result<()> {
        from.debug_handoff(&to.me().0)?;
        wait_until("交棒与心跳", || {
            from.handoffs.snapshot().phase == baton_core::coordinator::Phase::Completed
                && to.handoffs.snapshot().phase == baton_core::coordinator::Phase::Received
                && from.link.local_state() == AgentState::Idle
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
    mod phone;
    use baton_core::ids::DeviceId;

    #[test]
    fn inactive_monitor_cannot_read_or_write() {
        let monitor = Monitor::default();
        let display = DisplayId("lab".into());
        assert!(monitor.set_input(&display, InputCode(99)).is_err());
        monitor.set_input(&display, REMOTE).unwrap();
        assert!(monitor.get_input(&display).is_err());
        assert!(monitor.set_input(&display, LOCAL).is_err());
    }

    impl baton_files::FileObserver for Quiet {
        fn changed(&self) {}
        fn offered(&self, _: &DeviceId) {}
        fn received(&self, _: &DeviceId, _: u32, _: Option<&std::path::Path>) {}
    }

    fn isolated_pair() -> Agent {
        start(
            Options {
                config: Config::default(),
                data_dir: Default::default(),
                notifier: Box::new(Quiet),
                observer: None,
                file_observer: Some(Arc::new(Quiet)),
                on_stopped: Box::new(|| {}),
            },
            Monitor::default(),
        )
        .unwrap()
    }

    #[test]
    fn isolated_pair_can_repeat_probes() {
        let agent = isolated_pair();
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

    #[test]
    fn first_clipboard_read_after_handoff_during_file_send() -> Result<()> {
        let local = isolated_pair();
        let side = local.lab.as_ref().unwrap();
        let peer = side.peer.as_ref().unwrap();
        let other = peer.lab.as_ref().unwrap();
        wait_until("双端配对", || {
            local.link.is_online(peer.me()) && peer.link.is_online(local.me())
        })?;
        let baseline = ClipboardContent::Text("同步基线".into());
        side.clipboard.write(&baseline)?;
        wait_until("剪贴板基线", || {
            other.clipboard.read().ok() == Some(ClipboardRead::Content(baseline.clone()))
        })?;

        let file = side.dir.path().join("payload.bin");
        let bytes = vec![0x5a; 16 * 1024 * 1024];
        std::fs::write(&file, &bytes).map_err(io_error)?;
        let id = local.files.send(peer.me(), &[file])?;
        assert!(
            local
                .files
                .snapshot()
                .iter()
                .any(|s| s.id == id && s.phase.is_active())
        );
        for (from, to, value) in [
            (
                &local,
                peer.as_ref(),
                ClipboardContent::Text("继续输入".into()),
            ),
            (
                peer.as_ref(),
                &local,
                ClipboardContent::ImagePng(vec![0x42; 64 * 1024]),
            ),
        ] {
            from.lab.as_ref().unwrap().clipboard.write(&value)?;
            from.handoffs.request(None)?;
            wait_until("接棒完成", || {
                from.handoffs.snapshot().phase == baton_core::coordinator::Phase::Completed
            })?;
            assert_eq!(
                to.lab.as_ref().unwrap().clipboard.read()?,
                ClipboardRead::Content(value)
            );
        }
        wait_until("唯一一批文件送达", || {
            [peer.as_ref(), &local].iter().all(|agent| {
                let list = agent.files.snapshot();
                list.len() == 1
                    && list[0].id == id
                    && matches!(
                        list[0].phase,
                        Phase::Done {
                            received: 1,
                            failed: 0
                        }
                    )
            })
        })?;
        assert_eq!(
            std::fs::read(other.dir.path().join("received/payload.bin")).map_err(io_error)?,
            bytes
        );
        Ok(())
    }
}

/// 在两台主机各运行一次，只允许私有局域网或回环地址。
#[cfg(test)]
#[test]
#[ignore = "需要另一台主机和临时配对令牌"]
fn cross_host_clipboard_and_files() -> Result<()> {
    use baton_core::ids::DeviceId;
    let _ = env_logger::Builder::from_env(
        env_logger::Env::default().default_filter_or("baton_net=debug,baton_agent=info"),
    )
    .try_init();
    let address = |key: &str| {
        let addr: std::net::SocketAddrV4 = std::env::var(key).unwrap().parse().unwrap();
        assert!(addr.ip().is_private() || addr.ip().is_loopback());
        std::net::SocketAddr::V4(addr)
    };
    let listen = address("DB_TEST_LISTEN");
    let dial = address("DB_TEST_PEER");
    let token = std::env::var("DB_TEST_SECRET").unwrap();
    assert!(token.len() >= 32);
    let (me, other) = if cfg!(windows) {
        ("Windows", "Mac")
    } else {
        ("Mac", "Windows")
    };
    let dir = tempfile::tempdir().map_err(io_error)?;
    let root = dir.path().to_owned();
    let destination = root.join("received");
    std::fs::create_dir(&destination).map_err(io_error)?;
    let mut config = config();
    config.network.token = Some(token);
    config.name = Some(me.into());
    if cfg!(windows) {
        config.peers.push(PeerConfig {
            name: other.into(),
            address: Some(dial.to_string()),
            wol_mac: None,
        });
    }
    let clip = Arc::new(Clipboard(Mutex::new(ClipboardRead::Empty)));
    let agent = Agent::start_inner(
        Options {
            config,
            data_dir: root.clone(),
            notifier: Box::new(Quiet),
            observer: None,
            file_observer: None,
            on_stopped: Box::new(|| {}),
        },
        Some(Side {
            power: Power::default(),
            display: Monitor::default(),
            clipboard: clip.clone(),
            dir,
            peer: None,
            test_address: Some(listen),
        }),
    )?;
    let peer = DeviceId(other.into());
    let deadline = Instant::now() + Duration::from_secs(40);
    while !agent.link.is_online(&peer) {
        if Instant::now() > deadline {
            return Err(Error::Timeout);
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    for text in ["第一轮 A", "第二轮 B", "第一轮 A"] {
        let a = ClipboardContent::Text(format!("Mac → Windows {text}"));
        let b = ClipboardContent::Text(format!("Windows → Mac {text}"));
        let (send, receive) = if cfg!(windows) { (b, a) } else { (a, b) };
        let wait = || {
            wait_until("跨机剪贴板", || {
                clip.read().ok() == Some(ClipboardRead::Content(receive.clone()))
            })
        };
        if cfg!(windows) {
            wait()?
        }
        clip.write(&send)?;
        if !cfg!(windows) {
            wait()?
        }
        println!("{me} 剪贴板 {text} 通过");
    }
    let data = |name: &str| vec![name.as_bytes()[0]; 1024 * 1024 + 123];
    let folder = root.join("联调 目录");
    std::fs::create_dir(&folder).map_err(io_error)?;
    std::fs::write(folder.join("数据.bin"), data(me)).map_err(io_error)?;
    let note = root.join("中文 'test'.txt");
    std::fs::write(&note, me).map_err(io_error)?;
    let id = agent.files.send(&peer, &[note, folder])?;
    wait_for("跨机收发", Duration::from_secs(45), || {
        let sessions = agent.files.snapshot();
        sessions.iter().any(|s| s.id == id)
            && sessions
                .iter()
                .filter(|s| {
                    matches!(
                        s.phase,
                        Phase::Done {
                            failed: 0,
                            received: 2
                        }
                    )
                })
                .count()
                == 2
    })
    .inspect_err(|_| eprintln!("{me} 收发状态 {:?}", agent.files.snapshot()))?;
    assert_eq!(
        std::fs::read(destination.join("联调 目录/数据.bin")).map_err(io_error)?,
        data(other)
    );
    assert_eq!(
        std::fs::read(destination.join("中文 'test'.txt")).map_err(io_error)?,
        other.as_bytes()
    );
    // 完成后再交换一次跨帧图片，确保任一端都不会在另一端收到保存回执前退出。
    let image = |name: &str| ClipboardContent::ImagePng(vec![name.as_bytes()[0]; 130 * 1024]);
    let received = ClipboardRead::Content(image(other));
    let wait = || {
        wait_for("跨帧图片", Duration::from_secs(45), || {
            clip.read().ok().as_ref() == Some(&received)
        })
    };
    if cfg!(windows) {
        wait()?
    }
    clip.write(&image(me))?;
    let ack = ClipboardContent::Text("图片收妥".into());
    if cfg!(windows) {
        wait_until("图片回执", || {
            clip.read().ok() == Some(ClipboardRead::Content(ack.clone()))
        })?;
    } else {
        wait()?;
        clip.write(&ack)?;
        wait_until("对端收到回执并退出", || {
            !agent.link.is_online(&peer)
        })?;
    }
    println!("{me} 与 {other} 跨帧图片通道、双向文件发送、保存和逐字节检查通过");
    Ok(())
}
