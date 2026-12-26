use std::sync::Mutex;
use std::sync::atomic::{AtomicUsize, Ordering};

use super::*;
use crate::config::{PeerConfig, WakeMethod};
use crate::ids::Platform;
use crate::ports::Waker;

const MAC: InputCode = InputCode(0x1B);
const WIN: InputCode = InputCode(0x0F);

#[test]
fn hdmi1_only_uses_a_unique_local_preset_and_never_wakes_a_peer() {
    use crate::config::InputPreset;
    let monitor = Monitor::new(MAC, false);
    let mut m = machine("mac", MAC, &monitor, Setup::default());
    let (tx, rx) = std::sync::mpsc::channel();
    m.c.config.display.inputs = vec![InputPreset::new("HDMI-1", 0x33)];
    let ctrl = m.c.handoff_control(tx);
    assert_eq!(ctrl.hdmi1_preset(), Some(InputCode(0x33)));
    assert!(ctrl.request_hdmi1(40).unwrap().is_none());
    let progress = ctrl.request_hdmi1(0).unwrap().unwrap();
    assert!(ctrl.request_hdmi1(progress.revision).unwrap().is_none());
    assert!(
        ctrl.request_if_idle(DeviceId("win".into()), progress.revision)
            .unwrap()
            .is_none()
    );
    m.c.handle(rx.try_recv().unwrap(), Instant::now());
    assert_eq!(ctrl.snapshot().phase, Phase::Hdmi1Requested);
    assert_eq!(m.c.state(), AgentState::Idle);
    assert_eq!(monitor.current(), InputCode(0x33));
    assert_eq!(monitor.writes.load(Ordering::SeqCst), 1);
    assert!(m.probe.calls.lock().unwrap().is_empty());
    assert!(m.probe.sent.lock().unwrap().is_empty());
    assert!(m.probe.awake_requests.lock().unwrap().is_empty());
}

#[test]
fn hdmi1_stops_if_inactive_ambiguous_expired_shared_or_write_fails() {
    use crate::config::InputPreset;
    for reason in [
        "inactive",
        "duplicate",
        "expired",
        "peer",
        "failed",
        "same",
        "no_preset",
        "unrouted",
    ] {
        let mut monitor = Monitor::new(MAC, true);
        Arc::get_mut(&mut monitor).unwrap().fail_write = reason == "failed";
        let mut m = machine("mac", MAC, &monitor, Setup::default());
        let peer = machine("win", WIN, &monitor, Setup::default());
        let now = Instant::now();
        let target = match reason {
            "peer" => WIN.0,
            "same" => MAC.0,
            _ => 0x33,
        };
        m.c.config.display.inputs = vec![InputPreset::new("HDMI 1", target)];
        match reason {
            "duplicate" => {
                m.c.config
                    .display
                    .inputs
                    .push(InputPreset::new("hdmi1", 0x22))
            }
            "no_preset" => m.c.config.display.inputs.clear(),
            "unrouted" => m.c.config.display.mode = DisplayMode::None,
            "peer" => online(&mut m, &peer, now),
            _ => {}
        }
        let (tx, rx) = std::sync::mpsc::channel();
        let ctrl = m.c.handoff_control(tx);
        if ctrl
            .request_hdmi1(ctrl.snapshot().revision)
            .unwrap()
            .is_some()
        {
            if reason == "inactive" {
                *monitor.current.lock().unwrap() = WIN;
            }
            let when = if reason == "expired" {
                now + Duration::from_secs(15)
            } else {
                now
            };
            m.c.handle(rx.try_recv().unwrap(), when);
            assert_eq!(ctrl.snapshot().phase, Phase::Failed, "{reason}");
        }
        assert_eq!(
            monitor.writes.load(Ordering::SeqCst),
            usize::from(reason == "failed"),
            "{reason}"
        );
        assert_ne!(ctrl.snapshot().phase, Phase::Hdmi1Requested);
    }
}

/// 两台机器共用的显示器。`accept_inactive = false` 时只响应当前活跃输入口发来的命令（最坏情况）。
struct Monitor {
    current: Mutex<InputCode>,
    accept_inactive: bool,
    writes: AtomicUsize,
    fail_write: bool,
}

impl Monitor {
    fn new(current: InputCode, accept_inactive: bool) -> Arc<Self> {
        Arc::new(Self {
            current: Mutex::new(current),
            accept_inactive,
            writes: AtomicUsize::new(0),
            fail_write: false,
        })
    }

    fn current(&self) -> InputCode {
        *self.current.lock().unwrap()
    }
}

struct FakeDisplay {
    monitor: Arc<Monitor>,
    mine: InputCode,
}

impl DisplayControl for FakeDisplay {
    fn list(&self) -> Result<Vec<DisplayInfo>> {
        Ok(vec![DisplayInfo {
            id: DisplayId("p275mv".into()),
            vendor: "TA".into(),
            model: "P275MV".into(),
            serial: None,
        }])
    }
    fn get_input(&self, _: &DisplayId) -> Result<InputCode> {
        let current = self.monitor.current();
        if current == self.mine || self.monitor.accept_inactive {
            Ok(current)
        } else {
            Err(Error::Ddc("inactive input".into()))
        }
    }
    fn set_input(&self, _: &DisplayId, input: InputCode) -> Result<()> {
        self.monitor.writes.fetch_add(1, Ordering::SeqCst);
        if self.monitor.fail_write {
            return Err(Error::Ddc("write failed".into()));
        }
        let mut current = self.monitor.current.lock().unwrap();
        if *current == self.mine || self.monitor.accept_inactive {
            *current = input;
            Ok(())
        } else {
            Err(Error::Ddc("inactive input".into()))
        }
    }
}

#[derive(Default)]
struct Probe {
    active_guards: AtomicUsize,
    awake_requests: Mutex<Vec<Duration>>,
    calls: Mutex<Vec<&'static str>>,
    notes: Mutex<Vec<String>>,
    progress: Mutex<Vec<HandoffProgress>>,
    sent: Mutex<Vec<(DeviceId, Message)>>,
    data: Mutex<Vec<(ChannelId, HandoffId, Payload)>>,
    unpacked: Mutex<Vec<Payload>>,
}

impl Probe {
    fn call(&self, name: &'static str) {
        self.calls.lock().unwrap().push(name);
    }
    fn calls(&self) -> Vec<&'static str> {
        self.calls.lock().unwrap().clone()
    }
    fn guards(&self) -> usize {
        self.active_guards.load(Ordering::SeqCst)
    }
    fn notes(&self) -> String {
        self.notes.lock().unwrap().join("\n")
    }
    fn take_sent(&self) -> Vec<(DeviceId, Message)> {
        std::mem::take(&mut *self.sent.lock().unwrap())
    }
}

struct FakePower(Arc<Probe>);

impl PowerControl for FakePower {
    fn stay_awake(&self, duration: Duration) -> Result<AwakeGuard> {
        self.0.awake_requests.lock().unwrap().push(duration);
        self.0.active_guards.fetch_add(1, Ordering::SeqCst);
        let probe = Arc::clone(&self.0);
        Ok(AwakeGuard::new(move || {
            probe.active_guards.fetch_sub(1, Ordering::SeqCst);
        }))
    }
    fn wake_display(&self) -> Result<()> {
        self.0.call("wake_display");
        Ok(())
    }
    fn restore_sleep(&self) -> Result<()> {
        Ok(())
    }
}

struct FakeInput(Arc<Probe>);

impl InputRouter for FakeInput {
    fn acquire(&self) -> Result<()> {
        self.0.call("acquire");
        Ok(())
    }
    fn release(&self, _: &DeviceId) -> Result<()> {
        self.0.call("release");
        Ok(())
    }
}

struct FakeLink(Arc<Probe>);

impl PeerLink for FakeLink {
    fn send(&self, to: &DeviceId, msg: &Message) -> Result<()> {
        self.0.sent.lock().unwrap().push((to.clone(), msg.clone()));
        Ok(())
    }
    fn send_data(&self, _: &DeviceId, channel: ChannelId, id: HandoffId, p: Payload) -> Result<()> {
        self.0.data.lock().unwrap().push((channel, id, p));
        Ok(())
    }
    fn set_local_state(&self, _: AgentState) {}
}

struct FakeNotifier(Arc<Probe>);

impl Notifier for FakeNotifier {
    fn handoff_changed(&self, progress: &HandoffProgress) {
        self.0.progress.lock().unwrap().push(progress.clone());
        if let Some(message) = &progress.message {
            self.notify(message);
        }
    }

    fn notify(&self, message: &str) {
        self.0.notes.lock().unwrap().push(message.to_owned());
    }
}

struct FakeWaker(WakeOutcome);

impl Waker for FakeWaker {
    fn method(&self) -> WakeMethod {
        WakeMethod::Wol
    }
    fn wake(&self, _: &WakeTarget) -> Result<WakeOutcome> {
        Ok(self.0.clone())
    }
}

struct FakeParticipant {
    probe: Arc<Probe>,
    pack: fn() -> Result<Option<Payload>>,
}

impl HandoffParticipant for FakeParticipant {
    fn channel(&self) -> ChannelId {
        ChannelId::CLIPBOARD
    }
    fn pack(&self, _: &DeviceId) -> Result<Option<Payload>> {
        (self.pack)()
    }
    fn unpack(&self, _: &DeviceId, payload: Payload) -> Result<()> {
        self.probe.unpacked.lock().unwrap().push(payload);
        Ok(())
    }
}

struct Machine {
    id: DeviceId,
    code: InputCode,
    c: Coordinator,
    probe: Arc<Probe>,
}

struct Setup {
    peer: &'static str,
    wake: Option<WakeOutcome>,
    stay_awake_until: StayAwakeUntil,
    pack: fn() -> Result<Option<Payload>>,
}

impl Default for Setup {
    fn default() -> Self {
        Self {
            peer: "win",
            wake: None,
            stay_awake_until: StayAwakeUntil::default(),
            pack: || Ok(None),
        }
    }
}

fn clipboard_text() -> Result<Option<Payload>> {
    Ok(Some(Payload {
        format: "text/plain".into(),
        data: b"hello".to_vec(),
    }))
}

fn machine(name: &str, code: InputCode, monitor: &Arc<Monitor>, setup: Setup) -> Machine {
    let probe = Arc::new(Probe::default());
    let mut config = Config::default();
    config.display.input_code = Some(code);
    config.power.stay_awake_until = setup.stay_awake_until;
    config.peers.push(PeerConfig {
        name: setup.peer.into(),
        address: None,
        wol_mac: None,
    });
    let wakers: Vec<Box<dyn Waker>> = setup
        .wake
        .map(|o| Box::new(FakeWaker(o)) as Box<dyn Waker>)
        .into_iter()
        .collect();
    let ports = Ports {
        display: Box::new(FakeDisplay {
            monitor: Arc::clone(monitor),
            mine: code,
        }),
        power: Box::new(FakePower(Arc::clone(&probe))),
        input: Box::new(FakeInput(Arc::clone(&probe))),
        wake: WakeChain::from_config(&[WakeMethod::Wol], wakers),
        link: Arc::new(FakeLink(Arc::clone(&probe))),
        participants: vec![Arc::new(FakeParticipant {
            probe: Arc::clone(&probe),
            pack: setup.pack,
        })],
        notifier: Box::new(FakeNotifier(Arc::clone(&probe))),
    };
    let mut c = Coordinator::new(DeviceId(name.into()), config, ports);
    let _ = c.refresh_state();
    Machine {
        id: DeviceId(name.into()),
        code,
        c,
        probe,
    }
}

fn online(m: &mut Machine, peer: &Machine, now: Instant) {
    m.c.handle(
        Event::PeerOnline(PeerInfo {
            device_id: peer.id.clone(),
            platform: None,
            input_code: Some(peer.code),
            wol_mac: None,
            ip: None,
        }),
        now,
    );
}

fn know_offline(m: &mut Machine, peer: &Machine, platform: Option<Platform>, now: Instant) {
    m.c.handle(
        Event::PeerOnline(PeerInfo {
            device_id: peer.id.clone(),
            platform,
            input_code: Some(peer.code),
            wol_mac: None,
            ip: None,
        }),
        now,
    );
    m.c.handle(Event::PeerOffline(peer.id.clone()), now);
}

/// Mac 持棒、Windows 在线，两边都已握手。
fn pair(monitor: &Arc<Monitor>, mac: Setup, win: Setup) -> (Machine, Machine, Instant) {
    let now = Instant::now();
    let mut a = machine("mac", MAC, monitor, mac);
    let mut b = machine("win", WIN, monitor, Setup { peer: "mac", ..win });
    online(&mut a, &b, now);
    online(&mut b, &a, now);
    (a, b, now)
}

#[test]
fn phone_cannot_claim_a_queued_desktop_request_or_use_an_old_snapshot() {
    let display = Monitor::new(MAC, false);
    let (mut mac, win, now) = pair(&display, Setup::default(), Setup::default());
    let (tx, rx) = std::sync::mpsc::channel();
    let control = mac.c.handoff_control(tx);
    let revision = control.snapshot().revision;
    let queued = control.request(None).unwrap();
    assert!(
        control
            .request_if_idle(win.id.clone(), queued.revision)
            .unwrap()
            .is_none()
    );
    assert_eq!(rx.try_recv().unwrap(), Event::Hotkey);
    mac.c.handle(Event::Hotkey, now);
    mac.c.handle(Event::PeerOffline(win.id.clone()), now);
    assert!(!control.snapshot().busy);
    assert!(
        control
            .request_if_idle(win.id.clone(), revision)
            .unwrap()
            .is_none()
    );
    assert!(rx.try_recv().is_err());
    let accepted = control
        .request_if_idle(win.id.clone(), control.snapshot().revision)
        .unwrap()
        .unwrap();
    assert!(accepted.request > queued.request);
    assert_eq!(rx.try_recv().unwrap(), Event::HandoffTo(win.id));
    assert_eq!(display.writes.load(Ordering::SeqCst), 0);
}

#[test]
fn phone_preparation_only_lights_the_local_output_and_expires() {
    let monitor = Monitor::new(WIN, false);
    let mut m = machine("mac", MAC, &monitor, Setup::default());
    let (tx, rx) = std::sync::mpsc::channel();
    let ctrl = m.c.handoff_control(tx);
    assert!(!ctrl.prepare_display(99).unwrap());
    assert!(ctrl.prepare_display(0).unwrap());
    m.c.handle(
        rx.try_recv().unwrap(),
        Instant::now() + Duration::from_secs(3),
    );
    assert!(m.probe.calls().is_empty());
    assert!(ctrl.prepare_display(0).unwrap());
    m.c.handle(rx.try_recv().unwrap(), Instant::now());
    assert_eq!(m.probe.calls(), ["wake_display"]);
    assert_eq!(m.probe.guards(), 1);
    assert_eq!(m.c.state(), AgentState::Idle);
    assert_eq!(monitor.writes.load(Ordering::SeqCst), 0);
    assert_eq!(ctrl.snapshot().request, 0);
    assert!(ctrl.prepare_display(0).unwrap());
    let queued = ctrl.request(None).unwrap();
    assert!(!ctrl.prepare_display(queued.revision).unwrap());
    m.c.handle(rx.try_recv().unwrap(), Instant::now());
    assert_eq!(m.probe.calls(), ["wake_display"]);
}

#[test]
fn explicit_position_check_reads_after_manual_switch_and_never_writes() {
    let display = Monitor::new(MAC, false);
    let (mut mac, _, now) = pair(&display, Setup::default(), Setup::default());
    let (tx, rx) = std::sync::mpsc::channel();
    let control = mac.c.handoff_control(tx);
    *display.current.lock().unwrap() = WIN;
    let ticket = control.check_position().unwrap();
    assert!(!control.checked(ticket));
    mac.c.handle(rx.try_recv().unwrap(), now);
    assert!(control.checked(ticket));
    assert_eq!(mac.c.state(), AgentState::Idle);
    assert_eq!(display.writes.load(Ordering::SeqCst), 0);
}

/// 把 `from` 发给 `to` 的消息全部投递过去，返回投递的消息。
fn deliver(from: &Machine, to: &mut Machine, now: Instant) -> Vec<Message> {
    let mut delivered = Vec::new();
    for (dest, message) in from.probe.take_sent() {
        assert_eq!(dest, to.id);
        delivered.push(message.clone());
        to.c.handle(
            Event::Message {
                from: from.id.clone(),
                message,
            },
            now,
        );
    }
    delivered
}

fn kinds(messages: &[Message]) -> Vec<&'static str> {
    messages
        .iter()
        .map(|m| match m {
            Message::Hello { .. }
            | Message::PairCommit { .. }
            | Message::PairNonce { .. }
            | Message::PairReveal { .. }
            | Message::PairPending
            | Message::PairAccept => "handshake",
            Message::Heartbeat { .. } => "heartbeat",
            Message::InputCode { .. } => "input_code",
            Message::Prepare { .. } => "prepare",
            Message::Ready { .. } => "ready",
            Message::Taken { .. } => "taken",
            Message::Abort { .. } => "abort",
            Message::FileOffer { .. }
            | Message::FileAccept { .. }
            | Message::FileReject { .. }
            | Message::FileCancel { .. }
            | Message::FileResult { .. }
            | Message::FilePull { .. }
            | Message::FilePullHello { .. }
            | Message::FileHello { .. } => "file",
        })
        .collect()
}

/// 从 `from` 发起，完整走完一次交棒。
fn hand_off(from: &mut Machine, to: &mut Machine, now: Instant) {
    from.c.handle(Event::Hotkey, now);
    assert_eq!(kinds(&deliver(from, to, now)), ["prepare"]);
    assert_eq!(kinds(&deliver(to, from, now)), ["ready"]);
    let poll = now + Timings::default().poll_interval;
    to.c.tick(poll);
    assert_eq!(kinds(&deliver(to, from, poll)), ["taken"]);
}

fn wait_until(cond: impl Fn() -> bool) -> bool {
    let deadline = Instant::now() + Duration::from_secs(2);
    while Instant::now() < deadline {
        if cond() {
            return true;
        }
        thread::sleep(Duration::from_millis(5));
    }
    false
}

#[test]
fn initial_state_follows_monitor() {
    let monitor = Monitor::new(MAC, false);
    let (a, b, _) = pair(&monitor, Setup::default(), Setup::default());
    assert_eq!(a.c.state(), AgentState::Holding);
    assert_eq!(b.c.state(), AgentState::Idle);
}

#[test]
fn missing_input_code_is_a_config_error() {
    let monitor = Monitor::new(MAC, false);
    let mut m = machine("mac", MAC, &monitor, Setup::default());
    m.c.handle(Event::LocalInputCode(None), Instant::now());
    assert!(matches!(m.c.refresh_state(), Err(Error::Config(_))));
}

#[test]
fn local_name_updates_device_id() {
    let monitor = Monitor::new(MAC, false);
    let mut m = machine("mac", MAC, &monitor, Setup::default());
    m.c.handle(Event::LocalName(DeviceId("studio".into())), Instant::now());
    assert_eq!(m.c.device_id(), &DeviceId("studio".into()));
}

#[test]
fn learned_input_code_decides_holding() {
    let monitor = Monitor::new(MAC, false);
    let mut m = machine("mac", MAC, &monitor, Setup::default());
    let now = Instant::now();
    m.c.handle(Event::LocalInputCode(None), now);
    assert_eq!(m.c.state(), AgentState::Idle);
    m.c.handle(Event::LocalInputCode(Some(MAC)), now);
    assert_eq!(m.c.state(), AgentState::Holding);
}

#[test]
fn handoff_to_picks_the_requested_peer() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    let other = machine("aaa", InputCode(0x11), &monitor, Setup::default());
    online(&mut a, &other, now);

    a.c.handle(Event::HandoffTo(b.id.clone()), now);
    let sent = a.probe.take_sent();
    assert_eq!(sent.len(), 1);
    assert_eq!(sent[0].0, b.id);
    assert_eq!(kinds(&[sent[0].1.clone()]), ["prepare"]);
    b.c.handle(
        Event::Message {
            from: a.id.clone(),
            message: sent[0].1.clone(),
        },
        now,
    );
    assert_eq!(kinds(&deliver(&b, &mut a, now)), ["ready"]);
    assert_eq!(monitor.current(), WIN);
    assert!(other.probe.take_sent().is_empty());
}

#[test]
fn handoff_to_unknown_device_or_from_non_holder_is_refused() {
    let monitor = Monitor::new(MAC, true);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    a.c.handle(Event::HandoffTo(DeviceId("nobody".into())), now);
    assert!(a.probe.take_sent().is_empty());
    assert!(a.probe.notes().contains("不是已配对的设备"));

    b.c.handle(Event::HandoffTo(a.id.clone()), now);
    assert!(b.probe.take_sent().is_empty());
    assert!(b.probe.notes().contains("画面不在本机"));
}

#[test]
fn peer_without_input_code_gets_no_prepare() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, b, now) = pair(&monitor, Setup::default(), Setup::default());
    a.c.handle(
        Event::PeerUpdated(PeerInfo {
            device_id: b.id.clone(),
            platform: None,
            input_code: None,
            wol_mac: None,
            ip: None,
        }),
        now,
    );
    a.c.handle(Event::Hotkey, now);
    assert!(a.probe.take_sent().is_empty());
    assert!(a.probe.notes().contains("还没识别接口"));
    assert_eq!(a.c.state(), AgentState::Holding);

    a.c.handle(
        Event::PeerUpdated(PeerInfo {
            device_id: b.id.clone(),
            platform: None,
            input_code: Some(WIN),
            wol_mac: None,
            ip: None,
        }),
        now,
    );
    a.c.handle(Event::Hotkey, now);
    assert_eq!(
        kinds(
            &a.probe
                .take_sent()
                .into_iter()
                .map(|(_, m)| m)
                .collect::<Vec<_>>()
        ),
        ["prepare"]
    );
}

#[test]
fn hands_off_both_ways() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());

    hand_off(&mut a, &mut b, now);
    assert_eq!(monitor.current(), WIN);
    assert_eq!(a.c.state(), AgentState::Idle);
    assert_eq!(b.c.state(), AgentState::Holding);
    assert_eq!(a.probe.calls(), ["release"]);
    assert_eq!(b.probe.calls(), ["wake_display", "acquire"]);
    assert!(a.probe.awake_requests.lock().unwrap().is_empty());
    assert_eq!(
        *b.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(60)]
    );
    assert_eq!(b.probe.guards(), 1, "接棒后保留剩余保护时间");

    let later = now + Duration::from_secs(5);
    hand_off(&mut b, &mut a, later);
    assert_eq!(monitor.current(), MAC);
    assert_eq!(a.c.state(), AgentState::Holding);
    assert_eq!(b.c.state(), AgentState::Idle);
    assert_eq!(
        *a.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(60)]
    );
    assert_eq!(a.probe.guards(), 1);
    assert_eq!(b.probe.guards(), 0, "提前交出后释放接棒保护");
}

#[test]
fn online_peers_can_sleep_by_default() {
    let monitor = Monitor::new(MAC, false);
    let (a, b, _now) = pair(&monitor, Setup::default(), Setup::default());
    assert!(a.probe.awake_requests.lock().unwrap().is_empty());
    assert!(b.probe.awake_requests.lock().unwrap().is_empty());
}

fn peer_offline_policy() -> Setup {
    Setup {
        stay_awake_until: StayAwakeUntil::PeerOffline,
        ..Setup::default()
    }
}

#[test]
fn taken_keeps_awake_while_peer_online() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, mut b, now) = pair(&monitor, peer_offline_policy(), peer_offline_policy());
    assert_eq!(*a.probe.awake_requests.lock().unwrap(), [Duration::MAX]);
    hand_off(&mut a, &mut b, now);
    assert_eq!(a.probe.guards(), 1, "交出后对端在线");
    assert_eq!(b.probe.guards(), 1, "接棒后对端在线");

    a.c.handle(Event::PeerOffline(b.id.clone()), now);
    assert_eq!(a.probe.guards(), 0, "最后一个对端离线才释放");
    assert_eq!(b.probe.guards(), 1);
}

#[test]
fn network_wake_holds_briefly_and_lights_display() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine("mac", MAC, &monitor, Setup::default());
    let now = Instant::now();
    a.c.handle(Event::NetworkWake, now);
    assert_eq!(a.probe.calls(), ["wake_display"]);
    assert_eq!(
        *a.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(60)]
    );
    assert_eq!(a.probe.guards(), 1);
}

#[test]
fn network_wake_then_peer_online_upgrades_to_max() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine("mac", MAC, &monitor, peer_offline_policy());
    let b = machine(
        "win",
        WIN,
        &monitor,
        Setup {
            peer: "mac",
            ..Setup::default()
        },
    );
    let now = Instant::now();
    a.c.handle(Event::NetworkWake, now);
    online(&mut a, &b, now);
    assert_eq!(
        *a.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(60), Duration::MAX]
    );
    assert_eq!(a.probe.guards(), 1, "短时 guard 并入长时后只剩一把");
}

#[test]
fn network_wake_bridges_late_disconnect_until_reconnect() {
    let monitor = Monitor::new(WIN, false);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    a.c.handle(Event::NetworkWake, now);
    assert_eq!(a.probe.calls(), ["wake_display"]);
    a.c.handle(Event::PeerOffline(b.id.clone()), now);
    assert_eq!(a.probe.guards(), 1, "睡前连接断开时仍有短时保护");
    online(&mut a, &b, now);
    assert_eq!(a.probe.guards(), 1);
    assert_eq!(
        *a.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(60)]
    );
    b.c.handle(Event::Hotkey, now);
    deliver(&b, &mut a, now);
    assert_eq!(a.probe.guards(), 1, "接棒保护接替暗唤醒保护");
    assert_eq!(
        *a.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(60); 2]
    );
    a.c.handle(Event::PeerOffline(b.id.clone()), now);
    assert_eq!(a.probe.guards(), 0, "接棒中断不留保护");
}

#[test]
fn duration_policy_ignores_peer_offline() {
    let monitor = Monitor::new(MAC, false);
    let mac = Setup {
        stay_awake_until: StayAwakeUntil::Duration,
        ..Setup::default()
    };
    let (mut a, mut b, now) = pair(&monitor, mac, Setup::default());
    hand_off(&mut a, &mut b, now);
    assert_eq!(
        *a.probe.awake_requests.lock().unwrap(),
        [Duration::from_secs(300)]
    );
    a.c.handle(Event::PeerOffline(b.id.clone()), now);
    assert_eq!(a.probe.guards(), 1);
}

#[test]
fn ready_timeout_keeps_holding() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, _b, now) = pair(&monitor, Setup::default(), Setup::default());
    a.c.handle(Event::Hotkey, now);
    assert!(matches!(a.c.state(), AgentState::HandingOff(_)));
    a.probe.take_sent();

    a.c.tick(now + Duration::from_secs(3));
    assert_eq!(a.c.state(), AgentState::Holding);
    assert_eq!(
        kinds(
            &a.probe
                .take_sent()
                .into_iter()
                .map(|(_, m)| m)
                .collect::<Vec<_>>()
        ),
        ["abort"]
    );
    assert!(a.probe.notes().contains("对方没有响应"));
    assert_eq!(monitor.current(), MAC);
}

#[test]
fn stale_holding_cannot_start_or_finish_a_switch() {
    for when in ["panel", "hotkey", "offline", "ready", "timeout"] {
        let monitor = Monitor::new(MAC, true);
        let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
        if when == "offline" {
            know_offline(&mut a, &b, Some(Platform::Windows), now);
        }
        if matches!(when, "ready" | "timeout") {
            a.c.handle(Event::Hotkey, now);
            deliver(&a, &mut b, now);
        }
        *monitor.current.lock().unwrap() = WIN;
        match when {
            "ready" => {
                deliver(&b, &mut a, now);
                assert_eq!(kinds(&deliver(&a, &mut b, now)), ["abort"]);
            }
            "timeout" => a.c.tick(now + Duration::from_secs(3)),
            "panel" => a.c.handle(Event::HandoffTo(b.id.clone()), now),
            _ => a.c.handle(Event::Hotkey, now),
        }
        assert_eq!(a.c.state(), AgentState::Idle, "{when}");
        assert_eq!(a.c.next_deadline(), None);
        assert!(a.probe.calls().is_empty());
        assert_eq!(monitor.writes.load(Ordering::SeqCst), 0);
    }
}

#[test]
fn lost_taken_never_writes_back_even_when_inactive_ddc_is_allowed() {
    for readable in [false, true] {
        let monitor = Monitor::new(MAC, readable);
        let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
        a.c.handle(Event::Hotkey, now);
        deliver(&a, &mut b, now);
        deliver(&b, &mut a, now);
        b.c.tick(now + Duration::from_secs(1));
        assert_eq!(b.c.state(), AgentState::Holding);
        let late = now + Duration::from_secs(8);
        a.c.tick(late);
        deliver(&b, &mut a, late);
        deliver(&a, &mut b, late);
        assert_eq!(monitor.current(), WIN);
        assert_eq!(monitor.writes.load(Ordering::SeqCst), 1);
        assert_eq!(a.c.state(), AgentState::Idle);
        assert_eq!(b.c.state(), AgentState::Holding);
        assert_eq!(a.probe.guards(), 0);
        assert_eq!(a.probe.calls(), ["release"]);
        assert!(a.probe.notes().contains("显示器菜单"));
        assert_eq!(a.probe.notes().contains("位置未知"), !readable);
        *monitor.current.lock().unwrap() = MAC;
        hand_off(&mut a, &mut b, late);
    }
}

#[test]
fn only_confirmed_local_input_recovers_control() {
    for cause in ["offline", "abort", "timeout", "write"] {
        let mut monitor = Monitor::new(MAC, true);
        Arc::get_mut(&mut monitor).unwrap().fail_write = cause == "write";
        let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
        a.c.handle(Event::Hotkey, now);
        deliver(&a, &mut b, now);
        deliver(&b, &mut a, now);
        match cause {
            "offline" => a.c.handle(Event::PeerOffline(b.id.clone()), now),
            "abort" => {
                let Some(Pending::AwaitTaken { id, .. }) = a.c.pending else {
                    unreachable!()
                };
                a.c.on_abort(&b.id, id, "失败");
            }
            "timeout" => {
                *monitor.current.lock().unwrap() = MAC;
                a.c.tick(now + Duration::from_secs(8));
            }
            _ => {}
        }
        let local = matches!(cause, "write" | "timeout");
        assert_eq!(monitor.writes.load(Ordering::SeqCst), 1, "{cause}");
        assert_eq!(a.c.state() == AgentState::Holding, local);
        assert_eq!(a.probe.calls().contains(&"acquire"), local);
        assert_eq!(a.probe.notes().contains("已恢复"), local);
        assert_eq!(a.c.next_deadline(), None);
    }
}

#[test]
fn receiver_gives_up_when_picture_never_arrives() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    a.c.handle(Event::Hotkey, now);
    deliver(&a, &mut b, now);
    b.probe.take_sent();

    b.c.tick(now + Duration::from_secs(8));
    assert_eq!(b.c.state(), AgentState::Idle);
    assert_eq!(b.probe.guards(), 0, "接棒超时立即释放保护");
    assert_eq!(
        kinds(
            &b.probe
                .take_sent()
                .into_iter()
                .map(|(_, m)| m)
                .collect::<Vec<_>>()
        ),
        ["abort"]
    );
}

#[test]
fn wakes_offline_peer_then_hands_off() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    let b = machine(
        "win",
        WIN,
        &monitor,
        Setup {
            peer: "mac",
            ..Setup::default()
        },
    );
    let now = Instant::now();

    a.c.handle(Event::Hotkey, now);
    assert!(a.probe.take_sent().is_empty());
    assert_eq!(a.c.progress.lock().unwrap().phase, Phase::Waking);

    online(&mut a, &b, now + Duration::from_secs(5));
    assert_eq!(
        kinds(
            &a.probe
                .take_sent()
                .into_iter()
                .map(|(_, m)| m)
                .collect::<Vec<_>>()
        ),
        ["prepare"]
    );
}

#[test]
fn waking_mac_survives_transient_connections_without_switching_twice() {
    let monitor = Monitor::new(WIN, false);
    let (mut mac, mut win, now) = pair(
        &monitor,
        Setup::default(),
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    know_offline(&mut win, &mac, Some(Platform::Macos), now);
    win.c.handle(Event::HandoffTo(mac.id.clone()), now);
    let deadline = win.c.next_deadline();
    let mut stale = vec![];
    for seconds in [1, 3, 5] {
        let t = now + Duration::from_secs(seconds);
        online(&mut win, &mac, t);
        let sent = win.probe.take_sent();
        assert_eq!(sent.len(), 1);
        if let Message::Prepare { handoff_id } = sent[0].1 {
            assert_eq!(win.c.state(), AgentState::HandingOff(handoff_id));
            stale.push(handoff_id);
        }
        win.c.handle(Event::PeerOffline(mac.id.clone()), t);
        assert_eq!(win.c.next_deadline(), deadline);
        assert_eq!(win.c.state(), AgentState::Holding);
    }
    assert_eq!(stale.len(), 3);
    let t = now + Duration::from_secs(7);
    online(&mut win, &mac, t);
    for id in stale {
        win.c.handle(
            Event::Message {
                from: mac.id.clone(),
                message: Message::Ready { handoff_id: id },
            },
            t,
        );
    }
    assert_eq!(monitor.current(), WIN);
    assert!(win.probe.calls().is_empty());
    assert_eq!(kinds(&deliver(&win, &mut mac, t)), ["prepare"]);
    deliver(&mac, &mut win, t);
    assert_eq!(monitor.current(), MAC);
    assert_eq!(win.probe.calls(), ["release"]);
}

#[test]
fn wake_reconnect_stops_on_expiry_unpair_or_input_change() {
    for scenario in ["expired", "removed", "changed", "ready_timeout"] {
        let monitor = Monitor::new(WIN, false);
        let (mut mac, mut win, now) = pair(
            &monitor,
            Setup::default(),
            Setup {
                wake: Some(WakeOutcome::Sent),
                ..Setup::default()
            },
        );
        know_offline(&mut win, &mac, Some(Platform::Macos), now);
        win.c.handle(Event::Hotkey, now);
        let deadline = win.c.next_deadline().unwrap();
        online(&mut win, &mac, now);
        if scenario == "ready_timeout" {
            deliver(&win, &mut mac, now);
            let late = now + Timings::default().ready_timeout;
            win.c.tick(late);
            deliver(&mac, &mut win, late);
            assert_eq!(win.c.state(), AgentState::Holding);
            assert!(win.probe.notes().contains("对方没有响应"));
        } else if scenario == "changed" {
            deliver(&win, &mut mac, now);
            *monitor.current.lock().unwrap() = MAC;
            deliver(&mac, &mut win, now);
        } else {
            win.probe.take_sent();
            win.c.handle(Event::PeerOffline(mac.id.clone()), now);
            if scenario == "removed" {
                win.c.handle(Event::PeerRemoved(mac.id.clone()), now);
                online(&mut win, &mac, now);
            } else {
                online(&mut win, &mac, deadline);
            }
            assert!(win.probe.take_sent().is_empty());
        }
        assert_eq!(win.c.next_deadline(), None);
        assert!(!win.c.progress.lock().unwrap().busy);
        assert!(win.probe.calls().is_empty());
    }
}

#[test]
fn wake_wait_times_out() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    let now = Instant::now();
    a.c.handle(Event::Hotkey, now);
    a.c.tick(now + Duration::from_secs(30));
    assert!(a.probe.notes().contains("没有在唤醒后上线"));
    assert_eq!(a.c.next_deadline(), None);
}

#[test]
fn needs_user_wake_only_notifies() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::NeedsUser("请开盖".into())),
            ..Setup::default()
        },
    );
    a.c.handle(Event::Hotkey, Instant::now());
    assert!(a.probe.notes().contains("请开盖"));
    assert_eq!(a.c.next_deadline(), None);
    assert_eq!(a.c.state(), AgentState::Holding);
}

#[test]
fn wake_for_file_only_wakes_without_handoff() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::NeedsUser("请开盖".into())),
            ..Setup::default()
        },
    );
    let now = Instant::now();
    a.c.handle(Event::WakeFor(DeviceId("win".into())), now);
    assert!(a.probe.notes().contains("请开盖"));
    assert_eq!(a.c.next_deadline(), None, "不进入交棒等待");
    assert_eq!(a.c.state(), AgentState::Holding);
    assert!(a.probe.take_sent().is_empty());

    let b = machine("win", WIN, &monitor, Setup::default());
    online(&mut a, &b, now);
    let notes = a.probe.notes();
    a.c.handle(Event::WakeFor(b.id.clone()), now);
    assert_eq!(a.probe.notes(), notes, "在线时不唤醒");
}

#[test]
fn switches_offline_is_windows_not_mac() {
    assert!(switches_offline(Some(Platform::Windows)));
    assert!(switches_offline(Some(Platform::Linux)));
    assert!(!switches_offline(Some(Platform::Macos)));
    assert!(!switches_offline(None));
}

#[test]
fn offline_windows_switches_without_waiting() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    let b = machine(
        "win",
        WIN,
        &monitor,
        Setup {
            peer: "mac",
            ..Setup::default()
        },
    );
    let now = Instant::now();
    know_offline(&mut a, &b, Some(Platform::Windows), now);

    a.c.handle(Event::Hotkey, now);
    assert!(a.probe.take_sent().is_empty(), "离线 Windows 不发 prepare");
    assert_eq!(monitor.current(), WIN);
    assert_eq!(a.c.state(), AgentState::Idle);
    assert_eq!(a.c.next_deadline(), None);
    assert_eq!(a.probe.guards(), 0, "对端已离线，不持有长时保持唤醒");
    assert!(a.probe.notes().contains("已请求切换到 win（对方不在线"));
    assert!(a.probe.calls().contains(&"release"));

    a.c.tick(now + Duration::from_secs(8));
    assert_eq!(monitor.current(), WIN, "没有 taken 也不切回");
}

#[test]
fn offline_windows_switches_even_if_wake_needs_user() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::NeedsUser("请开机".into())),
            ..Setup::default()
        },
    );
    let b = machine(
        "win",
        WIN,
        &monitor,
        Setup {
            peer: "mac",
            ..Setup::default()
        },
    );
    let now = Instant::now();
    know_offline(&mut a, &b, Some(Platform::Windows), now);
    a.c.handle(Event::Hotkey, now);
    assert_eq!(monitor.current(), WIN);
    assert_eq!(a.c.state(), AgentState::Idle);
    assert!(a.probe.notes().contains("已请求切换到 win（对方不在线"));
    assert!(a.probe.notes().contains("请开机"));
}

#[test]
fn offline_windows_without_input_code_does_not_switch() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    let now = Instant::now();
    a.c.handle(
        Event::PeerOnline(PeerInfo {
            device_id: DeviceId("win".into()),
            platform: Some(Platform::Windows),
            input_code: None,
            wol_mac: None,
            ip: None,
        }),
        now,
    );
    a.c.handle(Event::PeerOffline(DeviceId("win".into())), now);
    a.c.handle(Event::Hotkey, now);
    assert_eq!(monitor.current(), MAC);
    assert_eq!(a.c.state(), AgentState::Holding);
    assert!(a.probe.notes().contains("还没识别接口"));
}

#[test]
fn offline_macos_still_waits_for_wake() {
    let monitor = Monitor::new(MAC, false);
    let mut a = machine(
        "mac",
        MAC,
        &monitor,
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    let b = machine(
        "win",
        WIN,
        &monitor,
        Setup {
            peer: "mac",
            ..Setup::default()
        },
    );
    let now = Instant::now();
    know_offline(&mut a, &b, Some(Platform::Macos), now);
    a.c.handle(Event::Hotkey, now);
    assert_eq!(monitor.current(), MAC);
    assert_eq!(a.c.state(), AgentState::Holding);
    assert!(a.probe.take_sent().is_empty());
    assert_eq!(a.c.progress.lock().unwrap().phase, Phase::Waking);
    assert!(a.c.next_deadline().is_some());
}

#[test]
fn repeated_hotkey_starts_only_one_handoff() {
    let monitor = Monitor::new(MAC, false);
    let (mut a, _b, now) = pair(&monitor, Setup::default(), Setup::default());
    a.c.handle(Event::Hotkey, now);
    a.c.handle(Event::Hotkey, now);
    assert_eq!(a.probe.take_sent().len(), 1);
}

#[test]
fn idle_machine_ignores_hotkey() {
    let monitor = Monitor::new(MAC, false);
    let (_a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    b.c.handle(Event::Hotkey, now);
    assert!(b.probe.take_sent().is_empty());
    assert_eq!(b.c.state(), AgentState::Idle);
}

#[test]
fn stale_idle_state_is_refreshed_on_hotkey() {
    let monitor = Monitor::new(WIN, false);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    assert_eq!(b.c.state(), AgentState::Holding);
    *monitor.current.lock().unwrap() = MAC;

    a.c.handle(Event::Hotkey, now);
    assert_eq!(kinds(&deliver(&a, &mut b, now)), ["prepare"]);
}

#[test]
fn receiver_that_holds_rejects_prepare() {
    let monitor = Monitor::new(WIN, false);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    b.c.handle(
        Event::Message {
            from: a.id.clone(),
            message: Message::Prepare {
                handoff_id: HandoffId(1),
            },
        },
        now,
    );
    assert_eq!(kinds(&deliver(&b, &mut a, now)), ["abort"]);
    assert_eq!(b.c.state(), AgentState::Holding);
}

#[test]
fn participant_data_travels_without_blocking_handoff() {
    let monitor = Monitor::new(MAC, false);
    let mac = Setup {
        pack: clipboard_text,
        ..Setup::default()
    };
    let (mut a, mut b, now) = pair(&monitor, mac, Setup::default());
    hand_off(&mut a, &mut b, now);
    assert!(wait_until(|| !a.probe.data.lock().unwrap().is_empty()));

    let (channel, id, payload) = a.probe.data.lock().unwrap().remove(0);
    assert_eq!(channel, ChannelId::CLIPBOARD);
    b.c.handle(
        Event::Data {
            from: a.id.clone(),
            channel,
            handoff_id: id,
            payload: payload.clone(),
        },
        now,
    );
    assert!(wait_until(|| b.probe.unpacked.lock().unwrap().len() == 1));
    assert_eq!(b.probe.unpacked.lock().unwrap()[0], payload);
}

#[test]
fn failing_participant_does_not_affect_handoff() {
    let monitor = Monitor::new(MAC, false);
    let mac = Setup {
        pack: || Err(Error::Unsupported("剪贴板")),
        ..Setup::default()
    };
    let (mut a, mut b, now) = pair(&monitor, mac, Setup::default());
    hand_off(&mut a, &mut b, now);
    assert_eq!(b.c.state(), AgentState::Holding);
}

#[test]
fn data_of_aborted_handoff_is_discarded() {
    let monitor = Monitor::new(MAC, false);
    let (a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    let id = HandoffId(9);
    for message in [
        Message::Prepare { handoff_id: id },
        Message::Abort {
            handoff_id: id,
            reason: "test".into(),
        },
    ] {
        b.c.handle(
            Event::Message {
                from: a.id.clone(),
                message,
            },
            now,
        );
    }
    assert_eq!(b.c.state(), AgentState::Idle);
    b.c.handle(
        Event::Data {
            from: a.id.clone(),
            channel: ChannelId::CLIPBOARD,
            handoff_id: id,
            payload: Payload {
                format: "text/plain".into(),
                data: vec![1],
            },
        },
        now,
    );
    thread::sleep(Duration::from_millis(20));
    assert!(b.probe.unpacked.lock().unwrap().is_empty());
}

struct RecordingWaker(Arc<Mutex<Vec<WakeTarget>>>);

impl Waker for RecordingWaker {
    fn method(&self) -> WakeMethod {
        WakeMethod::Wol
    }
    fn wake(&self, target: &WakeTarget) -> Result<WakeOutcome> {
        self.0.lock().unwrap().push(target.clone());
        Ok(WakeOutcome::Sent)
    }
}

/// 持棒的 Mac，配置里的对端为 `configured`，档案里的设备为 `known`；返回它唤醒过的目标。
fn waking_mac(
    configured: Vec<PeerConfig>,
    known: Vec<PeerInfo>,
) -> (Coordinator, Arc<Mutex<Vec<WakeTarget>>>) {
    let monitor = Monitor::new(MAC, false);
    let probe = Arc::new(Probe::default());
    let woken = Arc::new(Mutex::new(Vec::new()));
    let mut config = Config::default();
    config.display.input_code = Some(MAC);
    config.peers = configured;
    let ports = Ports {
        display: Box::new(FakeDisplay { monitor, mine: MAC }),
        power: Box::new(FakePower(Arc::clone(&probe))),
        input: Box::new(FakeInput(Arc::clone(&probe))),
        wake: WakeChain::from_config(
            &[WakeMethod::Wol],
            vec![Box::new(RecordingWaker(Arc::clone(&woken)))],
        ),
        link: Arc::new(FakeLink(Arc::clone(&probe))),
        participants: Vec::new(),
        notifier: Box::new(FakeNotifier(Arc::clone(&probe))),
    };
    let mut c = Coordinator::new(DeviceId("mac".into()), config, ports).with_known_peers(known);
    c.refresh_state().unwrap();
    (c, woken)
}

fn stored(name: &str, mac: &str, ip: &str) -> PeerInfo {
    PeerInfo {
        device_id: DeviceId(name.into()),
        platform: None,
        input_code: Some(WIN),
        wol_mac: Some(mac.parse().unwrap()),
        ip: Some(ip.parse().unwrap()),
    }
}

#[test]
fn wakes_paired_peer_that_never_came_online() {
    let (mut c, woken) = waking_mac(
        Vec::new(),
        vec![stored("win", "aa:bb:cc:dd:ee:ff", "192.168.1.20")],
    );
    c.handle(Event::Hotkey, Instant::now());
    assert_eq!(
        woken.lock().unwrap().as_slice(),
        [WakeTarget {
            device_id: DeviceId("win".into()),
            wol_mac: Some("aa:bb:cc:dd:ee:ff".parse().unwrap()),
            last_ip: Some("192.168.1.20".parse().unwrap()),
        }]
    );
}

#[test]
fn reported_mac_takes_precedence_over_config() {
    let (mut c, woken) = waking_mac(
        vec![PeerConfig {
            name: "win".into(),
            address: None,
            wol_mac: Some("11:11:11:11:11:11".parse().unwrap()),
        }],
        vec![stored("win", "aa:bb:cc:dd:ee:ff", "192.168.1.20")],
    );
    c.handle(Event::Hotkey, Instant::now());
    assert_eq!(
        woken.lock().unwrap()[0].wol_mac,
        Some("aa:bb:cc:dd:ee:ff".parse().unwrap())
    );
}

#[test]
fn config_mac_is_the_fallback() {
    let (mut c, woken) = waking_mac(
        vec![PeerConfig {
            name: "win".into(),
            address: None,
            wol_mac: Some("11:11:11:11:11:11".parse().unwrap()),
        }],
        Vec::new(),
    );
    c.handle(Event::Hotkey, Instant::now());
    assert_eq!(
        woken.lock().unwrap()[0].wol_mac,
        Some("11:11:11:11:11:11".parse().unwrap())
    );
}

#[test]
fn handshake_without_mac_keeps_the_stored_one() {
    let (mut c, woken) = waking_mac(
        Vec::new(),
        vec![stored("win", "aa:bb:cc:dd:ee:ff", "192.168.1.20")],
    );
    let now = Instant::now();
    c.handle(
        Event::PeerOnline(PeerInfo {
            device_id: DeviceId("win".into()),
            platform: None,
            input_code: Some(WIN),
            wol_mac: None,
            ip: None,
        }),
        now,
    );
    c.handle(Event::PeerOffline(DeviceId("win".into())), now);
    c.handle(Event::Hotkey, now);
    let target = &woken.lock().unwrap()[0];
    assert_eq!(target.wol_mac, Some("aa:bb:cc:dd:ee:ff".parse().unwrap()));
    assert_eq!(target.last_ip, Some("192.168.1.20".parse().unwrap()));
}

#[test]
fn removed_peer_is_no_longer_a_target() {
    let (mut c, woken) = waking_mac(
        Vec::new(),
        vec![stored("win", "aa:bb:cc:dd:ee:ff", "192.168.1.20")],
    );
    let now = Instant::now();
    c.handle(Event::PeerRemoved(DeviceId("win".into())), now);
    c.handle(Event::Hotkey, now);
    assert!(woken.lock().unwrap().is_empty());
}

#[test]
fn online_known_peer_is_preferred_over_offline_ones() {
    let (mut c, woken) = waking_mac(
        Vec::new(),
        vec![
            stored("alpha", "aa:aa:aa:aa:aa:aa", "192.168.1.21"),
            stored("win", "aa:bb:cc:dd:ee:ff", "192.168.1.20"),
        ],
    );
    let now = Instant::now();
    c.handle(
        Event::PeerOnline(stored("win", "aa:bb:cc:dd:ee:ff", "192.168.1.20")),
        now,
    );
    c.handle(Event::Hotkey, now);
    assert!(woken.lock().unwrap().is_empty(), "在线的对端不需要唤醒");
    assert!(matches!(c.state(), AgentState::HandingOff(_)));
}

#[test]
fn one_request_survives_wake_and_reconnect_and_rejects_duplicates_before_enqueue() {
    let monitor = Monitor::new(WIN, false);
    let (mut mac, mut win, now) = pair(
        &monitor,
        Setup::default(),
        Setup {
            wake: Some(WakeOutcome::Sent),
            ..Setup::default()
        },
    );
    know_offline(&mut win, &mac, Some(Platform::Macos), now);
    let (tx, rx) = std::sync::mpsc::channel();
    let control = win.c.handoff_control(tx);
    let request = control.request(None).unwrap();
    assert_eq!(request.phase, Phase::Queued);
    assert_eq!(
        control.request(Some(mac.id.clone())).unwrap().request,
        request.request
    );
    win.c.handle(rx.try_recv().unwrap(), now);
    let t = now + Duration::from_secs(5);
    win.c.tick(t);
    assert_eq!(control.snapshot().phase, Phase::Waking);
    let deadline = win.c.next_deadline();
    online(&mut win, &mac, t);
    win.probe.take_sent();
    win.c.handle(Event::PeerOffline(mac.id.clone()), t);
    assert_eq!(control.request(None).unwrap().phase, Phase::Reconnecting);
    assert_eq!(win.c.next_deadline(), deadline);
    online(&mut win, &mac, t);
    deliver(&win, &mut mac, t);
    deliver(&mac, &mut win, t);
    assert_eq!(
        control.request(Some(mac.id.clone())).unwrap().phase,
        Phase::Confirming
    );
    assert!(rx.try_recv().is_err());
    mac.c.tick(t + Duration::from_secs(1));
    deliver(&mac, &mut win, t + Duration::from_secs(1));
    let changes = win.probe.progress.lock().unwrap();
    assert_eq!(
        changes.iter().map(|p| p.phase).collect::<Vec<_>>(),
        [
            Phase::Checking,
            Phase::Waking,
            Phase::Preparing,
            Phase::Reconnecting,
            Phase::Preparing,
            Phase::Switching,
            Phase::Confirming,
            Phase::Completed,
        ]
    );
    for (i, p) in changes.iter().enumerate() {
        assert_eq!(p.request, request.request);
        assert_eq!(p.target.as_ref(), Some(&mac.id));
        assert_eq!(p.revision, request.revision + i as u64 + 1);
        assert_eq!(p.busy, p.phase != Phase::Completed);
    }
    drop(changes);
    assert!(!control.snapshot().busy);
    assert!(control.request(None).unwrap().request > request.request);
    win.c.handle(Event::Shutdown, t);
    assert_eq!(control.snapshot().phase, Phase::Stopped);
    assert!(control.request(None).is_err());
}

#[test]
fn conflicting_codes_and_late_confirmation_end_without_false_success() {
    let monitor = Monitor::new(MAC, true);
    let (mut a, mut b, now) = pair(&monitor, Setup::default(), Setup::default());
    let (tx, _rx) = std::sync::mpsc::channel();
    let control = a.c.handoff_control(tx);
    a.c.handle(Event::Hotkey, now);
    deliver(&a, &mut b, now);
    a.c.known.get_mut(&b.id).unwrap().input_code = Some(MAC);
    deliver(&b, &mut a, now);
    deliver(&a, &mut b, now);
    assert_eq!(monitor.writes.load(Ordering::SeqCst), 0);
    assert_eq!(control.snapshot().phase, Phase::Failed);
    assert!(!control.snapshot().busy);
    online(&mut a, &b, now);
    a.c.handle(Event::Hotkey, now);
    deliver(&a, &mut b, now);
    deliver(&b, &mut a, now);
    b.c.tick(now + Duration::from_secs(1));
    deliver(&b, &mut a, now + Duration::from_secs(9));
    assert_eq!(control.snapshot().phase, Phase::Failed);
    assert!(!control.snapshot().busy);
    assert_eq!(monitor.writes.load(Ordering::SeqCst), 1);
}
