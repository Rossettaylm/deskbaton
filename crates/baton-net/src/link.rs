//! TCP + TLS 链路：每对 agent 一条连接，控制帧优先；握手、配对、心跳与离线判定都在这里维护。

pub(crate) mod controller;
mod dial;
mod file_conn;
mod handshake;
mod status;

use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, mpsc};
use std::time::{Duration, Instant};

use baton_core::channel::ChannelId;
use baton_core::event::{Event, PeerInfo};
use baton_core::files::SessionId;
use baton_core::ids::{DeviceId, HandoffId, InputCode, Platform};
use baton_core::participant::Payload;
use baton_core::ports::{PeerLink, StatusSource};
use baton_core::protocol::Message;
use baton_core::state::AgentState;
use baton_core::{Error, Result};
use rustls::pki_types::CertificateDer;
use serde::Serialize;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::runtime::{Handle, Runtime};
use tokio::sync::{Notify, oneshot, watch};
use tokio::time::{MissedTickBehavior, timeout};
use tokio_rustls::TlsAcceptor;

use crate::auth::{self, Fingerprint, Role};
use crate::discovery::{Discovered, Discovery};
use crate::file::{FileDownload, FileHandler, FileUpload};
use crate::frame::{self, Frame};
use crate::identity::TlsIdentity;
use crate::mux::SendQueue;
use crate::store::{PairedPeer, PeerStore};
use crate::transfer::{OutgoingTransfer, Reassembler};

use handshake::Intent;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);
/// 等待用户核对配对码的时长。
const PAIRING_TIMEOUT: Duration = Duration::from_secs(120);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(3);
const REDIAL_INTERVAL: Duration = Duration::from_secs(2);

/// 配置里写了地址的对端：对端声明的名称必须与 `device_id` 一致。
#[derive(Debug, Clone)]
pub struct PeerAddr {
    pub device_id: DeviceId,
    /// `host:port`。
    pub address: String,
}

/// 配对界面。提供它的链路才会弹出配对请求；没有时未配对的设备一律拒绝。
pub trait LinkObserver: Send + Sync {
    /// 设备、配对会话、连接状态，或本机、对端的持棒状态变了，调用 [`TcpPeerLink::snapshot`] 取最新状态。
    fn changed(&self);
    fn installing_update(&self) -> bool {
        false
    }
    fn phone_changed(&self) {}
    fn status_changed(&self) {}
    /// 一次性提示，如「已与 X 配对」。
    fn notice(&self, message: &str);
}

#[derive(Clone)]
pub struct LinkConfig {
    pub me: PeerInfo,
    pub listen: SocketAddr,
    pub identity: Arc<TlsIdentity>,
    pub store: Arc<PeerStore>,
    /// 配置文件里的对端：其地址作为兜底；有令牌时也会主动拨号未配对的这些对端。
    pub peers: Vec<PeerAddr>,
    pub token: Option<String>,
    pub observer: Option<Arc<dyn LinkObserver>>,
    /// 开启 mDNS 广播与浏览。
    pub discovery: bool,
    pub status_source: Option<Arc<dyn StatusSource>>,
    pub heartbeat_interval: Duration,
    /// 连续这么多个心跳周期收不到任何帧即判定离线。
    pub missed_heartbeats: u32,
}

impl LinkConfig {
    pub fn new(
        me: PeerInfo,
        listen: SocketAddr,
        identity: Arc<TlsIdentity>,
        store: Arc<PeerStore>,
    ) -> Self {
        Self {
            me,
            listen,
            identity,
            store,
            peers: Vec::new(),
            token: None,
            observer: None,
            discovery: false,
            status_source: None,
            heartbeat_interval: Duration::from_secs(2),
            missed_heartbeats: 3,
        }
    }
}

/// 给配对界面的状态快照。
#[derive(Debug, Clone, Serialize)]
pub struct LinkSnapshot {
    pub me: DeviceId,
    pub fingerprint: String,
    pub paired: Vec<PairedStatus>,
    pub sessions: Vec<PairingSession>,
    /// 可以发起配对的设备：mDNS 发现到的、配置里写了地址的，都尚未配对。
    pub candidates: Vec<Candidate>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Candidate {
    pub name: DeviceId,
    /// mDNS 发现的设备才有。
    pub fingerprint: Option<String>,
    pub address: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct PairedStatus {
    pub peer: PairedPeer,
    pub online: bool,
    /// 对端最近一次心跳报告自己持棒。
    pub holding: bool,
    pub share_status: bool,
    pub status: Option<baton_core::state::DeviceStatus>,
    /// 在线时最近快照的年龄；过期时保留年龄，清除读数。
    pub status_age_secs: Option<u64>,
    pub last_seen_secs: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct PairingSession {
    pub id: u64,
    pub peer: DeviceId,
    pub fingerprint: String,
    pub platform: Option<Platform>,
    /// 对端 IP，回环地址时为空。
    pub ip: Option<IpAddr>,
    /// 需要本机用户同意；为 false 时本机已同意，等对方同意。
    pub awaiting_me: bool,
}

pub struct TcpPeerLink {
    shared: Arc<Shared>,
    local_addr: SocketAddr,
    handle: Handle,
    runtime: Option<Runtime>,
}

impl TcpPeerLink {
    /// 开始监听并拨号已知的对端；收到的一切以 [`Event`] 发往 `events`。
    pub fn start(config: LinkConfig, events: mpsc::Sender<Event>) -> Result<Self> {
        let token = match config.token {
            Some(token) if token.is_empty() => {
                return Err(Error::Config("network.token 不能为空字符串".into()));
            }
            token => token.map(String::into_bytes),
        };
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("deskbaton-net")
            .enable_all()
            .build()
            .map_err(|e| Error::Net(format!("启动网络线程失败：{e}")))?;
        let listener = runtime
            .block_on(TcpListener::bind(config.listen))
            .map_err(|e| Error::Net(format!("监听 {} 失败：{e}", config.listen)))?;
        let local_addr = listener.local_addr().map_err(io)?;
        let discovery = config
            .discovery
            .then(|| {
                let observer = config.observer.clone();
                Discovery::start(
                    &config.me.device_id,
                    &config.identity.fingerprint,
                    local_addr.port(),
                    move || {
                        if let Some(observer) = &observer {
                            observer.changed();
                        }
                    },
                )
                .inspect_err(|e| log::warn!("局域网发现不可用：{e}"))
                .ok()
            })
            .flatten()
            .map(Arc::new);
        let interval = config.heartbeat_interval;
        let shared = Arc::new(Shared {
            phone: OnceLock::new(),
            me: Mutex::new(config.me.clone()),
            listen_port: local_addr.port(),
            token,
            heartbeat: interval,
            offline_after: interval * config.missed_heartbeats.max(1),
            identity: config.identity,
            store: config.store,
            config_peers: config.peers,
            observer: config.observer,
            discovery,
            events,
            local_input_code: Mutex::new(config.me.input_code),
            state: Mutex::new(AgentState::Idle),
            pulls: Mutex::default(),
            conns: Mutex::new(HashMap::new()),
            last_seen: Mutex::default(),
            status_source: config.status_source.clone(),
            sample_now: Notify::new(),
            sessions: Mutex::new(HashMap::new()),
            rejected: Mutex::new(HashSet::new()),
            auto_paused: Mutex::new(HashSet::new()),
            dialing: Mutex::new(HashSet::new()),
            files: OnceLock::new(),
            next_generation: AtomicU64::new(0),
            next_transfer: AtomicU64::new(0),
            next_session: AtomicU64::new(1),
        });
        if let Some(source) = config.status_source {
            runtime.spawn(status::publish(Arc::clone(&shared), source));
        }
        runtime.spawn(accept_loop(Arc::clone(&shared), listener));
        runtime.spawn(dial::supervise(Arc::clone(&shared)));
        Ok(Self {
            shared,
            local_addr,
            handle: runtime.handle().clone(),
            runtime: Some(runtime),
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub fn snapshot(&self) -> LinkSnapshot {
        let conns = lock(&self.shared.conns);
        let paired = self
            .shared
            .store
            .list()
            .into_iter()
            .map(|peer| {
                let conn = conns
                    .get(&peer.device_id())
                    .filter(|c| peer.matches(&c.fingerprint));
                let (status, status_age_secs) = conn
                    .map(|c| c.inbox.snapshot(Instant::now()))
                    .unwrap_or_default();
                PairedStatus {
                    share_status: peer.share_status,
                    status,
                    status_age_secs,
                    last_seen_secs: if conn.is_none() {
                        auth::parse_fingerprint(&peer.fingerprint).and_then(|fp| {
                            lock(&self.shared.last_seen)
                                .get(&fp)
                                .map(|t| t.elapsed().as_secs())
                        })
                    } else {
                        None
                    },
                    online: conn.is_some(),
                    holding: conn.is_some_and(|c| c.state == AgentState::Holding),
                    peer,
                }
            })
            .collect();
        drop(conns);
        let mut sessions: Vec<PairingSession> = lock(&self.shared.sessions)
            .values()
            .map(|s| s.view.clone())
            .collect();
        sessions.sort_by_key(|s| s.id);
        let candidates = candidates(
            &self.shared.store.list(),
            &self.shared.discovered(),
            &self.shared.config_peers,
        );
        LinkSnapshot {
            me: self.shared.local_id(),
            fingerprint: auth::to_hex(&self.shared.identity.fingerprint),
            paired,
            sessions,
            candidates,
        }
    }

    /// 用户对配对请求的决定。
    pub fn confirm_pairing(&self, session: u64, accept: bool) -> Result<()> {
        let decide = lock(&self.shared.sessions)
            .get_mut(&session)
            .filter(|s| s.view.awaiting_me)
            .and_then(|s| s.decide.take())
            .ok_or_else(|| Error::Net("配对请求已结束".into()))?;
        let _ = decide.send(accept);
        Ok(())
    }

    /// 用户主动向 `address` 发起配对；`fingerprint` 为 mDNS 发现到的指纹，对不上时断开。
    pub fn pair_with(&self, address: String, fingerprint: Option<Fingerprint>) {
        let shared = Arc::clone(&self.shared);
        let reported = Arc::new(AtomicBool::new(false));
        let intent = Intent {
            expect_name: None,
            expect_fp: fingerprint,
            initiated_by_user: true,
            reported: Some(Arc::clone(&reported)),
        };
        self.handle.spawn(async move {
            if let Err(e) = dial::dial_once(&shared, &address, intent).await {
                log::info!("向 {address} 发起配对失败：{e}");
                if !reported.load(Ordering::SeqCst) {
                    shared.notice(&format!("配对未完成：{}", handshake::reason(&e)));
                }
            }
        });
    }

    /// 本机名称变了：之后的 `hello` 和 mDNS 用新名称；已有连接不断开。
    pub fn set_local_name(&self, name: DeviceId) -> Result<()> {
        lock(&self.shared.me).device_id = name.clone();
        if let Some(discovery) = &self.shared.discovery
            && let Err(e) = discovery.set_name(&name)
        {
            return Err(e);
        }
        self.shared.changed();
        Ok(())
    }

    /// 本机输入源编码变了：之后的 `hello` 带上它，并立即告诉已连接的对端。
    pub fn set_local_input_code(&self, code: Option<InputCode>) {
        *lock(&self.shared.local_input_code) = code;
        let frame = match Frame::message(&Message::InputCode { input_code: code }) {
            Ok(frame) => frame,
            Err(e) => {
                log::warn!("无法编码输入源编码消息：{e}");
                return;
            }
        };
        let outboxes: Vec<Arc<Outbox>> = lock(&self.shared.conns)
            .values()
            .map(|c| Arc::clone(&c.outbox))
            .collect();
        for outbox in outboxes {
            outbox.push_control(frame.clone());
        }
        self.shared.changed();
    }

    /// 文件会话；只能设置一次，之前收到的 `file_*` 消息和文件连接一律丢弃。
    pub fn set_file_handler(&self, handler: Arc<dyn FileHandler>) {
        if self.shared.files.set(handler).is_err() {
            log::warn!("文件会话已设置过");
        }
    }

    pub fn is_online(&self, peer: &DeviceId) -> bool {
        self.shared.is_connected(peer)
    }

    /// 本机最近一次报告的交棒状态。
    pub fn local_state(&self) -> AgentState {
        *lock(&self.shared.state)
    }

    /// 向在线的 `to` 另拨一条文件连接。会阻塞，不能在异步运行时内调用。
    pub fn open_upload(
        &self,
        to: &DeviceId,
        session_id: SessionId,
        token: &str,
    ) -> Result<FileUpload> {
        let (addr, fingerprint, reverse) = lock(&self.shared.conns)
            .get(to)
            .map(|c| (c.file_addr, c.fingerprint, c.dialer == *to))
            .ok_or_else(|| Error::Net(format!("{} 不在线", to.0)))?;
        if reverse {
            let key = (to.clone(), session_id);
            let (tx, rx) = mpsc::channel();
            lock(&self.shared.pulls).insert(
                key.clone(),
                file_conn::PendingPull {
                    fingerprint,
                    token: token.to_owned(),
                    tx,
                },
            );
            let result = self
                .send(
                    to,
                    &Message::FilePull {
                        session_id,
                        token: token.to_owned(),
                    },
                )
                .and_then(|()| {
                    rx.recv_timeout(CONNECT_TIMEOUT + HANDSHAKE_TIMEOUT + Duration::from_secs(1))
                        .map_err(|_| Error::Net("接收方未建立文件连接".into()))
                });
            lock(&self.shared.pulls).remove(&key);
            return result;
        }
        self.handle.block_on(file_conn::dial(
            Arc::clone(&self.shared),
            addr,
            fingerprint,
            session_id,
            token,
        ))
    }

    /// 接收方仅在核对过已同意的会话令牌后回拨。
    pub fn open_download(
        &self,
        peer: &DeviceId,
        session_id: SessionId,
        token: String,
    ) -> Result<FileDownload> {
        let (addr, fp) = lock(&self.shared.conns)
            .get(peer)
            .filter(|c| c.dialer != *peer)
            .map(|c| (c.file_addr, c.fingerprint))
            .ok_or_else(|| Error::Net("文件回拨方向无效".into()))?;
        self.handle.block_on(file_conn::pull(
            Arc::clone(&self.shared),
            addr,
            fp,
            session_id,
            token,
        ))
    }

    /// 取消配对：删除档案、断开连接，之后它再连进来也不弹配对请求（本次运行内）。
    pub fn unpair(&self, fingerprint: &Fingerprint) -> Result<()> {
        let removed = self.shared.store.remove(fingerprint)?;
        lock(&self.shared.rejected).insert(*fingerprint);
        let closing: Vec<Arc<Outbox>> = lock(&self.shared.conns)
            .values()
            .filter(|c| c.fingerprint == *fingerprint)
            .map(|c| Arc::clone(&c.outbox))
            .collect();
        for outbox in closing {
            outbox.close();
        }
        lock(&self.shared.last_seen).remove(fingerprint);
        if let Some(peer) = removed {
            log::info!("已取消与 {} 的配对", peer.name);
            self.shared.emit(Event::PeerRemoved(peer.device_id()));
        }
        self.shared.changed();
        self.forget_phone_target(fingerprint)?;
        Ok(())
    }
}

impl Drop for TcpPeerLink {
    fn drop(&mut self) {
        if let Some(discovery) = &self.shared.discovery {
            discovery.shutdown();
        }
        if let Some(runtime) = self.runtime.take() {
            runtime.shutdown_background();
        }
    }
}

impl PeerLink for TcpPeerLink {
    fn send(&self, to: &DeviceId, msg: &Message) -> Result<()> {
        self.shared.outbox(to)?.push_control(Frame::message(msg)?);
        Ok(())
    }

    fn send_data(
        &self,
        to: &DeviceId,
        channel: ChannelId,
        handoff_id: HandoffId,
        payload: Payload,
    ) -> Result<()> {
        let outbox = self.shared.outbox(to)?;
        let id = self.shared.next_transfer.fetch_add(1, Ordering::Relaxed);
        outbox.push_transfer(OutgoingTransfer::new(channel, id, handoff_id, payload)?);
        Ok(())
    }

    /// 状态变了就立即发一次心跳，对端不必等下一个周期。
    fn set_local_state(&self, state: AgentState) {
        let old = std::mem::replace(&mut *lock(&self.shared.state), state);
        if old == state {
            return;
        }
        match Frame::message(&Message::Heartbeat { state }) {
            Ok(frame) => {
                let outboxes: Vec<Arc<Outbox>> = lock(&self.shared.conns)
                    .values()
                    .map(|c| Arc::clone(&c.outbox))
                    .collect();
                for outbox in outboxes {
                    outbox.push_control(frame.clone());
                }
            }
            Err(e) => log::warn!("无法编码心跳：{e}"),
        }
        if settled(state) {
            self.shared.changed();
        }
    }
}

struct Shared {
    phone: OnceLock<controller::Hub>,
    me: Mutex<PeerInfo>,
    listen_port: u16,
    token: Option<Vec<u8>>,
    heartbeat: Duration,
    offline_after: Duration,
    identity: Arc<TlsIdentity>,
    store: Arc<PeerStore>,
    config_peers: Vec<PeerAddr>,
    observer: Option<Arc<dyn LinkObserver>>,
    discovery: Option<Arc<Discovery>>,
    events: mpsc::Sender<Event>,
    /// 本机输入源编码；`me.input_code` 只是启动时的值。
    local_input_code: Mutex<Option<InputCode>>,
    state: Mutex<AgentState>,
    pulls: Mutex<HashMap<(DeviceId, SessionId), file_conn::PendingPull>>,
    conns: Mutex<HashMap<DeviceId, Conn>>,
    last_seen: Mutex<HashMap<Fingerprint, Instant>>,
    status_source: Option<Arc<dyn StatusSource>>,
    sample_now: Notify,
    sessions: Mutex<HashMap<u64, Session>>,
    /// 本次运行中被用户拒绝或取消配对的指纹。
    rejected: Mutex<HashSet<Fingerprint>>,
    /// 本次运行中自动发起过、但配对没完成的指纹，不再自动拨号；用户点「连接」仍可发起。
    auto_paused: Mutex<HashSet<Fingerprint>>,
    /// 正在拨号（含已经连上、连接仍在进行）的对端。
    dialing: Mutex<HashSet<DeviceId>>,
    files: OnceLock<Arc<dyn FileHandler>>,
    next_generation: AtomicU64,
    next_transfer: AtomicU64,
    next_session: AtomicU64,
}

struct Conn {
    generation: u64,
    dialer: DeviceId,
    fingerprint: Fingerprint,
    outbox: Arc<Outbox>,
    last_rx: Instant,
    inbox: status::Inbox,
    sent: Option<(baton_core::state::DeviceStatus, Instant)>,
    /// 对端最近一次心跳里的状态。
    state: AgentState,
    /// 文件连接拨往的地址：本连接的对端 IP + 它声明的监听端口。
    file_addr: SocketAddr,
}

/// 进行中的配对会话。`decide` 被丢弃（会话被移除）时等待方视为取消。
struct Session {
    view: PairingSession,
    fingerprint: Fingerprint,
    dialer: DeviceId,
    decide: Option<oneshot::Sender<bool>>,
}

impl Shared {
    fn outbox(&self, peer: &DeviceId) -> Result<Arc<Outbox>> {
        lock(&self.conns)
            .get(peer)
            .map(|c| Arc::clone(&c.outbox))
            .ok_or_else(|| Error::Net(format!("{} 不在线", peer.0)))
    }

    fn is_connected(&self, peer: &DeviceId) -> bool {
        lock(&self.conns).contains_key(peer)
    }

    /// 两端同时互拨时各自保留由名称较小一方拨出的连接，结果一致。
    fn register(
        &self,
        peer: &DeviceId,
        dialer: DeviceId,
        fingerprint: Fingerprint,
        outbox: Arc<Outbox>,
        file_addr: SocketAddr,
    ) -> Option<u64> {
        let mut conns = lock(&self.conns);
        let preferred = self.preferred_dialer(peer);
        if let Some(existing) = conns.get(peer) {
            if dialer != preferred || existing.dialer == preferred {
                return None;
            }
            existing.outbox.close();
        }
        let generation = self.next_generation.fetch_add(1, Ordering::Relaxed);
        conns.insert(
            peer.clone(),
            Conn {
                generation,
                dialer,
                fingerprint,
                outbox,
                state: AgentState::Idle,
                last_rx: Instant::now(),
                inbox: status::Inbox::default(),
                sent: None,
                file_addr,
            },
        );
        self.sample_now.notify_one();
        Some(generation)
    }

    /// 只有当前登记的连接结束才算对端离线；被替换的连接静默退出。
    fn unregister(&self, peer: &DeviceId, generation: u64) -> bool {
        let mut conns = lock(&self.conns);
        if conns.get(peer).is_some_and(|c| c.generation == generation) {
            if let Some(c) = conns.remove(peer)
                && self.store.find(&c.fingerprint).is_some()
            {
                lock(&self.last_seen).insert(c.fingerprint, c.last_rx);
            }
            return true;
        }
        false
    }

    fn discovered(&self) -> Vec<Discovered> {
        self.discovery
            .as_ref()
            .map(|d| d.list())
            .unwrap_or_default()
    }

    fn local_id(&self) -> DeviceId {
        lock(&self.me).device_id.clone()
    }

    fn preferred_dialer(&self, peer: &DeviceId) -> DeviceId {
        self.local_id().min(peer.clone())
    }

    fn emit(&self, event: Event) {
        let _ = self.events.send(event);
    }

    fn changed(&self) {
        if let Some(observer) = &self.observer {
            observer.changed();
        }
    }

    fn notice(&self, message: &str) {
        if let Some(observer) = &self.observer {
            observer.notice(message);
        }
    }

    fn phone_changed(&self) {
        if let Some(observer) = &self.observer {
            observer.phone_changed();
        }
    }
}

/// 尚未配对、可以发起配对的设备：mDNS 发现到的优先，配置里同名的不再重复列出。
fn candidates(
    paired: &[PairedPeer],
    discovered: &[Discovered],
    configured: &[PeerAddr],
) -> Vec<Candidate> {
    let is_paired_fp = |fp: &str| paired.iter().any(|p| p.fingerprint == fp);
    let mut out: Vec<Candidate> = discovered
        .iter()
        .filter(|d| !is_paired_fp(&d.fingerprint))
        .filter_map(|d| {
            Some(Candidate {
                name: d.name.clone(),
                fingerprint: Some(d.fingerprint.clone()),
                address: d.addresses.first()?.to_string(),
            })
        })
        .collect();
    for c in configured {
        let known = paired.iter().any(|p| p.name == c.device_id.0)
            || out.iter().any(|o| o.name == c.device_id);
        if !known {
            out.push(Candidate {
                name: c.device_id.clone(),
                fingerprint: None,
                address: c.address.clone(),
            });
        }
    }
    out
}

/// 一条连接的发送队列；写任务从这里取帧。
struct Outbox {
    queue: Mutex<SendQueue>,
    wake: Notify,
    closed: watch::Sender<bool>,
}

impl Outbox {
    fn new() -> Self {
        Self {
            queue: Mutex::new(SendQueue::default()),
            wake: Notify::new(),
            closed: watch::channel(false).0,
        }
    }

    fn push_control(&self, frame: Frame) {
        lock(&self.queue).push_control(frame);
        self.wake.notify_one();
    }

    fn push_transfer(&self, transfer: OutgoingTransfer) {
        lock(&self.queue).push_transfer(transfer);
        self.wake.notify_one();
    }

    fn pop(&self) -> Option<Frame> {
        lock(&self.queue).next_frame()
    }

    fn close(&self) {
        self.closed.send_replace(true);
        self.wake.notify_one();
    }

    fn is_closed(&self) -> bool {
        *self.closed.borrow()
    }
}

async fn accept_loop(shared: Arc<Shared>, listener: TcpListener) {
    let acceptor = TlsAcceptor::from(Arc::clone(&shared.identity.server));
    loop {
        let (tcp, addr) = match listener.accept().await {
            Ok(accepted) => accepted,
            Err(e) => {
                log::warn!("接受连接失败：{e}");
                tokio::time::sleep(Duration::from_millis(200)).await;
                continue;
            }
        };
        let shared = Arc::clone(&shared);
        let acceptor = acceptor.clone();
        tokio::spawn(async move {
            let _ = tcp.set_nodelay(true);
            let result = async {
                let local = tcp.local_addr().map_err(io)?;
                let mut tls = timeout(HANDSHAKE_TIMEOUT, acceptor.accept(tcp))
                    .await
                    .map_err(|_| Error::Net("TLS 握手超时".into()))?
                    .map_err(io)?;
                let peer_fp = peer_fingerprint(tls.get_ref().1.peer_certificates())?;
                let mut buf = Vec::new();
                let first = timeout(HANDSHAKE_TIMEOUT, peek_frame(&mut tls, &mut buf))
                    .await
                    .map_err(|_| Error::Net("握手超时".into()))??;
                if first.channel == ChannelId::CONTROLLER {
                    return controller::serve_phone(
                        &shared,
                        &mut tls,
                        buf,
                        peer_fp,
                        addr.ip(),
                        local.ip(),
                    )
                    .await;
                }
                if shared.phone.get().is_some_and(|hub| hub.reserved(&peer_fp)) {
                    return Err(Error::Net("手机身份不能用于电脑连接".into()));
                }
                if let Ok(hello @ (Message::FileHello { .. } | Message::FilePullHello { .. })) =
                    first.to_message()
                {
                    if let Some((_, used)) = frame::decode(&buf)? {
                        buf.drain(..used);
                    }
                    return file_conn::serve_incoming(shared, tls, buf, peer_fp, hello).await;
                }
                serve(
                    shared,
                    tls,
                    buf,
                    Role::Server,
                    peer_fp,
                    (local, addr),
                    Intent::default(),
                )
                .await
            }
            .await;
            if let Err(e) = result {
                log::debug!("来自 {addr} 的连接结束：{e}");
            }
        });
    }
}

/// 握手、登记，然后收发直到连接结束。握手失败返回错误；连接建立后的断开返回 `Ok`。
/// `buf` 为已经读进来、尚未解析的字节。
#[allow(clippy::too_many_arguments)]
async fn serve<S>(
    shared: Arc<Shared>,
    stream: S,
    mut buf: Vec<u8>,
    role: Role,
    peer_fp: Fingerprint,
    addrs: (SocketAddr, SocketAddr),
    intent: Intent,
) -> Result<()>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let (mut reader, mut writer) = tokio::io::split(stream);
    let (peer, listen_port) = handshake::run(
        &shared,
        &mut reader,
        &mut writer,
        &mut buf,
        role,
        peer_fp,
        addrs,
        intent,
    )
    .await?;

    let dialer = match role {
        Role::Client => shared.local_id(),
        Role::Server => peer.device_id.clone(),
    };
    let outbox = Arc::new(Outbox::new());
    let file_addr = SocketAddr::new(addrs.1.ip(), listen_port);
    let Some(generation) = shared.register(
        &peer.device_id,
        dialer,
        peer_fp,
        Arc::clone(&outbox),
        file_addr,
    ) else {
        return Ok(());
    };
    let peer_id = peer.device_id.clone();
    log::info!("已连接 {}", peer_id.0);
    shared.emit(Event::PeerOnline(peer));
    shared.changed();

    let writer_task = tokio::spawn(write_loop(Arc::clone(&shared), writer, Arc::clone(&outbox)));
    if let Err(e) = read_loop(&shared, &mut reader, &mut buf, &peer_id, &outbox).await {
        log::info!("与 {} 的连接中断：{e}", peer_id.0);
    }
    outbox.close();
    let _ = writer_task.await;
    if shared.unregister(&peer_id, generation) {
        log::info!("与 {} 的连接断开", peer_id.0);
        if let Some(files) = shared.files.get() {
            files.peer_offline(&peer_id);
        }
        shared.emit(Event::PeerOffline(peer_id));
        shared.changed();
    }
    Ok(())
}

/// 读到第一帧，但留在 `buf` 里不消耗。
async fn peek_frame<R: AsyncRead + Unpin>(reader: &mut R, buf: &mut Vec<u8>) -> Result<Frame> {
    loop {
        if let Some((frame, _)) = frame::decode(buf)? {
            return Ok(frame);
        }
        if reader.read_buf(buf).await.map_err(io)? == 0 {
            return Err(Error::Net("连接已关闭".into()));
        }
    }
}

async fn read_frame<R: AsyncRead + Unpin>(reader: &mut R, buf: &mut Vec<u8>) -> Result<Frame> {
    loop {
        if let Some((frame, used)) = frame::decode(buf)? {
            buf.drain(..used);
            return Ok(frame);
        }
        if reader.read_buf(buf).await.map_err(io)? == 0 {
            return Err(Error::Net("连接已关闭".into()));
        }
    }
}

async fn write_frame<W: AsyncWrite + Unpin>(writer: &mut W, message: &Message) -> Result<()> {
    writer
        .write_all(&Frame::message(message)?.encode()?)
        .await
        .map_err(io)?;
    writer.flush().await.map_err(io)
}

async fn read_loop<R: AsyncRead + Unpin>(
    shared: &Shared,
    reader: &mut R,
    buf: &mut Vec<u8>,
    peer: &DeviceId,
    outbox: &Outbox,
) -> Result<()> {
    let mut reassembler = Reassembler::default();
    let closed = outbox.closed.subscribe();
    tokio::pin! {
        let closed = wait_closed(closed);
    }
    loop {
        let frame = tokio::select! {
            read = timeout(shared.offline_after, read_frame(reader, buf)) => match read {
                Ok(frame) => frame?,
                Err(_) => return Err(Error::Net("心跳超时".into())),
            },
            _ = &mut closed => return Ok(()),
        };
        {
            let mut conns = lock(&shared.conns);
            let Some(conn) = conns
                .get_mut(peer)
                .filter(|c| std::ptr::eq(c.outbox.as_ref(), outbox))
            else {
                return Ok(());
            };
            conn.last_rx = Instant::now();
            if frame.channel == ChannelId::STATUS {
                let changed = conn.inbox.receive(peer, frame);
                drop(conns);
                if changed {
                    shared.status_changed();
                }
                continue;
            }
        }
        dispatch(shared, &mut reassembler, peer, frame);
    }
}

fn dispatch(shared: &Shared, reassembler: &mut Reassembler, peer: &DeviceId, frame: Frame) {
    if frame.channel == ChannelId::CONTROL {
        match frame.to_message() {
            Ok(Message::Heartbeat { state }) => peer_state(shared, peer, state),
            Ok(
                Message::Hello { .. }
                | Message::PairCommit { .. }
                | Message::PairNonce { .. }
                | Message::PairReveal { .. }
                | Message::PairPending
                | Message::PairAccept,
            ) => {}
            Ok(Message::InputCode { input_code }) => peer_input_code(shared, peer, input_code),
            Ok(message) if message.is_file() => match shared.files.get() {
                Some(files) => files.message(peer, message),
                None => log::debug!("{} 发来文件消息，本机未启用文件快传", peer.0),
            },
            Ok(message) => shared.emit(Event::Message {
                from: peer.clone(),
                message,
            }),
            Err(e) => log::warn!("{} 发来无法解析的控制帧：{e}", peer.0),
        }
        return;
    }
    match reassembler.accept(frame) {
        Ok(Some(done)) => shared.emit(Event::Data {
            from: peer.clone(),
            channel: done.channel,
            handoff_id: done.handoff_id,
            payload: done.payload,
        }),
        Ok(None) => {}
        Err(e) => log::warn!("{} 的数据传输出错：{e}", peer.0),
    }
}

/// 交棒的过渡状态不通知界面：接棒方正在轮询显示器，界面此时读 DDC 会与它抢总线。
fn settled(state: AgentState) -> bool {
    matches!(state, AgentState::Holding | AgentState::Idle)
}

fn peer_state(shared: &Shared, peer: &DeviceId, state: AgentState) {
    let changed = lock(&shared.conns)
        .get_mut(peer)
        .is_some_and(|c| std::mem::replace(&mut c.state, state) != state);
    if changed && settled(state) {
        shared.changed();
    }
}

/// 对端学到或清空了自己的输入源编码：写入档案并通知协调器。
fn peer_input_code(shared: &Shared, peer: &DeviceId, input_code: Option<InputCode>) {
    let fingerprint = lock(&shared.conns).get(peer).map(|c| c.fingerprint);
    if let Some(fingerprint) = fingerprint
        && let Err(e) = shared.store.set_input_code(&fingerprint, input_code)
    {
        log::warn!("更新 {} 的输入源编码失败：{e}", peer.0);
    }
    shared.emit(Event::PeerUpdated(PeerInfo {
        device_id: peer.clone(),
        platform: None,
        input_code,
        wol_mac: None,
        ip: None,
    }));
    shared.changed();
}

async fn write_loop<W: AsyncWrite + Unpin>(
    shared: Arc<Shared>,
    mut writer: W,
    outbox: Arc<Outbox>,
) {
    let mut ticker = tokio::time::interval(shared.heartbeat);
    ticker.set_missed_tick_behavior(MissedTickBehavior::Delay);
    loop {
        let mut wrote = false;
        while let Some(frame) = outbox.pop() {
            let bytes = match frame.encode() {
                Ok(bytes) => bytes,
                Err(e) => {
                    log::warn!("丢弃无法编码的帧：{e}");
                    continue;
                }
            };
            if let Err(e) = writer.write_all(&bytes).await {
                log::info!("发送失败：{e}");
                outbox.close();
                return;
            }
            wrote = true;
        }
        if wrote && writer.flush().await.is_err() {
            outbox.close();
            return;
        }
        if outbox.is_closed() {
            let _ = writer.shutdown().await;
            return;
        }
        tokio::select! {
            _ = ticker.tick() => {
                let state = *lock(&shared.state);
                if let Ok(frame) = Frame::message(&Message::Heartbeat { state }) {
                    outbox.push_control(frame);
                }
            }
            _ = outbox.wake.notified() => {}
        }
    }
}

async fn wait_closed(mut closed: watch::Receiver<bool>) {
    loop {
        if *closed.borrow_and_update() {
            return;
        }
        if closed.changed().await.is_err() {
            return;
        }
    }
}

fn peer_fingerprint(certs: Option<&[CertificateDer<'_>]>) -> Result<Fingerprint> {
    certs
        .and_then(|c| c.first())
        .map(auth::fingerprint)
        .ok_or_else(|| Error::Net("对端没有出示证书".into()))
}

fn io(e: std::io::Error) -> Error {
    Error::Net(e.to_string())
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests;
