mod session;
#[cfg(test)]
mod tests;

use super::*;
use baton_core::coordinator::{HandoffControl, HandoffProgress, Phase};
use baton_core::participant::HandoffParticipant;
use baton_core::ports::AudioOutput;
use baton_core::protocol::PROTOCOL_VERSION;
use serde::Deserialize;
use std::net::IpAddr;
use std::path::{Path, PathBuf};

pub(super) use session::serve_phone;

fn invalid() -> Error {
    Error::Net("手机连接或授权无效".into())
}

fn local(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(ip) => ip.is_private() || ip.is_link_local() || ip.is_loopback(),
        IpAddr::V6(ip) => ip.is_unique_local() || ip.is_unicast_link_local() || ip.is_loopback(),
    }
}

#[derive(Debug, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case", deny_unknown_fields)]
enum Command {
    Open {
        version: u32,
        name: String,
        pair: bool,
        commit: String,
    },
    Reveal {
        nonce: String,
    },
    Confirm {
        accept: bool,
    },
    Poll {
        follow: bool,
        #[serde(default)]
        wake_saved: bool,
    },
    Sleep {
        seq: u64,
        revision: u64,
        ticket: String,
    },
    Activate {
        seq: u64,
        revision: u64,
    },
    Check {
        seq: u64,
    },
    Switch {
        target: String,
        #[serde(default)]
        wait_for_target: bool,
        revision: u64,
        seq: u64,
    },
    Game {
        revision: u64,
        seq: u64,
    },
    Forget {},
}

const MAX_MOBILE: usize = 4096;
fn parse(frame: &Frame) -> Result<Command> {
    if frame.channel != ChannelId::CONTROLLER || frame.kind != 0 || frame.payload.len() > MAX_MOBILE
    {
        return Err(invalid());
    }
    serde_json::from_slice(&frame.payload).map_err(|_| invalid())
}

#[derive(Clone, Debug, Serialize, Deserialize, Default)]
#[serde(default, deny_unknown_fields)]
pub struct Permissions {
    pub control: bool,
    pub follow: bool,
    pub output: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Target {
    pub fingerprint: String,
    paired_at: u64,
}

impl Target {
    fn bind(store: &PeerStore, fp: &str) -> Result<Self> {
        let peer = auth::parse_fingerprint(fp)
            .and_then(|f| store.find(&f))
            .ok_or_else(invalid)?;
        let target = Self {
            fingerprint: peer.fingerprint,
            paired_at: peer.paired_at,
        };
        target.resolve(store).ok_or_else(invalid)?;
        Ok(target)
    }

    fn resolve(&self, store: &PeerStore) -> Option<PairedPeer> {
        let peers = store.list();
        let peer = peers
            .iter()
            .find(|p| p.fingerprint == self.fingerprint && p.paired_at == self.paired_at)?;
        if !matches!(peer.platform, Some(Platform::Macos | Platform::Windows))
            || peers.iter().filter(|p| p.name == peer.name).count() != 1
        {
            return None;
        }
        Some(peer.clone())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Grant {
    pub fingerprint: String,
    pub name: String,
    #[serde(default)]
    pub target: Option<Target>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub hdmi1: Option<InputCode>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub wake: bool,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub sleep: bool,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub share_status: bool,
    #[serde(default)]
    pub permissions: Permissions,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Archive {
    phone: Option<Grant>,
}

fn load(path: &Path) -> Result<Option<Grant>> {
    let text = match std::fs::read_to_string(path) {
        Ok(text) => text,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(Error::Config(format!("读取手机档案失败：{e}"))),
    };
    let archive: Archive =
        toml::from_str(&text).map_err(|_| Error::Config("手机档案格式错误".into()))?;
    if let Some(grant) = &archive.phone
        && auth::parse_fingerprint(&grant.fingerprint).is_none()
    {
        return Err(invalid());
    }
    Ok(archive.phone)
}

fn save(path: &Path, grant: Option<&Grant>) -> Result<()> {
    let text = toml::to_string(&Archive {
        phone: grant.cloned(),
    })
    .map_err(|e| Error::Config(e.to_string()))?;
    crate::store::save_atomic(path, &text)
}

#[derive(Clone)]
struct Written {
    request: u64,
    session: u64,
    target: DeviceId,
    at: Instant,
    started: Instant,
}

#[derive(Default)]
pub struct ControllerEvents {
    active: AtomicU64,
    started: Mutex<Option<(u64, Instant)>>,
    written: Mutex<Option<Written>>,
}

impl ControllerEvents {
    /// 只有原持棒端写入 DDC 成功后才有事件。此处不访问文件、网络或设备。
    pub fn observe(&self, progress: &HandoffProgress) {
        if progress.phase == Phase::Checking {
            *lock(&self.started) = Some((progress.request, Instant::now()));
        }
        if matches!(progress.phase, Phase::Confirming | Phase::OfflineRequested)
            && let Some(target) = &progress.target
        {
            *lock(&self.written) = Some(Written {
                started: lock(&self.started)
                    .filter(|(req, _)| *req == progress.request)
                    .map(|(_, t)| t)
                    .unwrap_or_else(Instant::now),
                request: progress.request,
                session: self.active.load(Ordering::Acquire),
                target: target.clone(),
                at: Instant::now(),
            });
        } else if matches!(progress.phase, Phase::Received | Phase::Hdmi1Requested) {
            self.clear();
        }
    }

    fn latest(&self, session: u64, own: Option<u64>) -> Option<Written> {
        let mut written = lock(&self.written);
        let mark = written.as_mut()?;
        if mark.session == 0 && own == Some(mark.request) {
            mark.session = session;
        }
        Some(mark.clone())
    }
    fn clear(&self) {
        *lock(&self.written) = None;
    }
}

impl HandoffParticipant for ControllerEvents {
    fn channel(&self) -> ChannelId {
        ChannelId::CONTROLLER
    }
    fn pack(&self, _: &DeviceId) -> Result<Option<Payload>> {
        Ok(None)
    }
    fn unpack(&self, _: &DeviceId, _: Payload) -> Result<()> {
        Err(Error::Unsupported("电脑连接不能发送手机指令"))
    }
}

struct Cursor {
    session: u64,
    seen: u64,
    seq: u64,
}

impl Cursor {
    fn new(session: u64, baseline: u64) -> Self {
        Self {
            session,
            seen: baseline,
            seq: 0,
        }
    }
    fn accept(&mut self, seq: u64) -> bool {
        if seq <= self.seq {
            return false;
        }
        self.seq = seq;
        true
    }
    fn take_live(&mut self, mark: &Written, current: u64) -> bool {
        if mark.session != self.session
            || mark.request <= self.seen
            || mark.request != current
            || mark.at.elapsed() > Duration::from_secs(2)
        {
            return false;
        }
        self.seen = mark.request;
        true
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct PhoneRequest {
    pub id: u64,
    pub name: String,
    pub fingerprint: String,
    pub code: String,
}

#[derive(Debug, Serialize, Default)]
pub struct PhoneView {
    pub pending: Option<PhoneRequest>,
    pub grant: Option<Grant>,
    pub online: bool,
    pub following: bool,
    pub output: Option<String>,
    pub holding: bool,
    pub busy: bool,
    pub hdmi1_available: bool,
    pub hdmi1_enabled: bool,
    pub wake_enabled: bool,
    pub wake_saved: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Approval {
    pub id: u64,
    pub fingerprint: String,
    pub code: String,
    pub target: Option<String>,
    pub permissions: Permissions,
}

struct Pending {
    request: PhoneRequest,
    answer: oneshot::Sender<Option<Grant>>,
}

#[derive(Default)]
struct Access {
    grant: Option<Grant>,
    pending: Option<Pending>,
    online: u64,
    output: Option<String>,
    last_check: Option<Instant>,
    last_activation: Option<(Instant, u64)>,
    wake_saved: bool,
    last_switch: Option<Instant>,
    last_sleep: Option<Instant>,
    permission_revision: u64,
}

pub(super) struct Hub {
    access: Mutex<Access>,
    path: PathBuf,
    handoffs: HandoffControl,
    signals: Arc<ControllerEvents>,
    audio: Arc<dyn AudioOutput>,
    power: Box<dyn baton_core::ports::PowerControl>,
    run: String,
}

impl Hub {
    fn wake_allowed(&self, shared: &Shared, grant: &Grant) -> bool {
        grant.wake
            && grant.permissions.control
            && grant
                .target
                .as_ref()
                .is_some_and(|target| target.resolve(&shared.store).is_some())
    }

    fn hdmi1_preset(&self, shared: &Shared, grant: &Grant) -> Option<InputCode> {
        if !grant.permissions.control {
            return None;
        }
        grant.target.as_ref()?.resolve(&shared.store)?;
        let code = self.handoffs.hdmi1_preset()?;
        let mine = lock(&shared.me).input_code?;
        (mine != code
            && !shared
                .store
                .list()
                .iter()
                .any(|peer| peer.input_code == Some(code)))
        .then_some(code)
    }

    fn game_allowed(&self, shared: &Shared, grant: &Grant) -> bool {
        grant.hdmi1.is_some() && self.hdmi1_preset(shared, grant) == grant.hdmi1
    }

    pub(super) fn reserved(&self, fp: &Fingerprint) -> bool {
        let hex = auth::to_hex(fp);
        let access = lock(&self.access);
        access.grant.as_ref().is_some_and(|g| g.fingerprint == hex)
            || access
                .pending
                .as_ref()
                .is_some_and(|p| p.request.fingerprint == hex)
    }

    fn reset(&self, access: &mut Access, grant: Option<Grant>) -> Result<()> {
        save(&self.path, grant.as_ref())?;
        access.grant = grant;
        access.output = None;
        access.online = 0;
        access.wake_saved = false;
        access.last_activation = None;
        self.signals.active.store(0, Ordering::Release);
        self.signals.clear();
        Ok(())
    }
}

impl TcpPeerLink {
    pub(super) fn forget_phone_target(&self, fp: &Fingerprint) -> Result<()> {
        let Some(hub) = self.shared.phone.get() else {
            return Ok(());
        };
        let mut a = lock(&hub.access);
        let Some(mut grant) = a.grant.clone() else {
            return Ok(());
        };
        if grant
            .target
            .as_ref()
            .is_none_or(|t| t.fingerprint != auth::to_hex(fp))
        {
            return Ok(());
        }
        grant.permissions.follow = false;
        grant.permissions.control = false;
        grant.hdmi1 = None;
        grant.wake = false;
        grant.sleep = false;
        grant.share_status = false;
        grant.target = None;
        hub.reset(&mut a, Some(grant))?;
        drop(a);
        self.shared.phone_changed();
        Ok(())
    }

    pub fn enable_phone(
        &self,
        dir: &Path,
        handoffs: HandoffControl,
        signals: Arc<ControllerEvents>,
        audio: Arc<dyn AudioOutput>,
        power: Box<dyn baton_core::ports::PowerControl>,
    ) -> Result<()> {
        let path = dir.join("controller.toml");
        let grant = load(&path)?;
        let run = auth::to_hex(&crate::pairing::new_nonce()?[..12]);
        self.shared
            .phone
            .set(Hub {
                path,
                handoffs,
                signals,
                audio,
                power,
                run,
                access: Mutex::new(Access {
                    grant,
                    ..Access::default()
                }),
            })
            .map_err(|_| invalid())
    }

    pub fn phone(&self) -> PhoneView {
        let Some(hub) = self.shared.phone.get() else {
            return PhoneView::default();
        };
        let a = lock(&hub.access);
        PhoneView {
            pending: a.pending.as_ref().map(|p| p.request.clone()),
            grant: a.grant.clone(),
            online: a.online != 0,
            following: hub.signals.active.load(Ordering::Acquire) != 0,
            output: a.output.clone(),
            holding: self.local_state() == AgentState::Holding,
            busy: hub.handoffs.snapshot().busy,
            wake_enabled: a
                .grant
                .as_ref()
                .is_some_and(|g| hub.wake_allowed(&self.shared, g)),
            wake_saved: a.wake_saved,
            hdmi1_available: a
                .grant
                .as_ref()
                .is_some_and(|g| hub.hdmi1_preset(&self.shared, g).is_some()),
            hdmi1_enabled: a
                .grant
                .as_ref()
                .is_some_and(|g| hub.game_allowed(&self.shared, g)),
        }
    }

    pub fn decide_phone(&self, approval: Approval, accept: bool) -> Result<()> {
        let hub = self.shared.phone.get().ok_or_else(invalid)?;
        let mut a = lock(&hub.access);
        let p = a.pending.as_ref().ok_or_else(invalid)?;
        if p.request.id != approval.id
            || p.request.fingerprint != approval.fingerprint
            || p.request.code != approval.code
        {
            return Err(Error::Net("配对请求已变更，请重新核对".into()));
        }
        let grant = if accept {
            let target = approval
                .target
                .as_deref()
                .map(|fp| Target::bind(&self.shared.store, fp))
                .transpose()?;
            if target.is_none() && (approval.permissions.control || approval.permissions.follow) {
                return Err(Error::Config("请先指定已配对的电脑".into()));
            }
            Some(Grant {
                fingerprint: approval.fingerprint,
                name: p.request.name.clone(),
                target,
                hdmi1: None,
                wake: false,
                sleep: false,
                share_status: false,
                permissions: approval.permissions,
            })
        } else {
            None
        };
        let pending = a.pending.take().ok_or_else(invalid)?;
        drop(a);
        let result = pending.answer.send(grant).map_err(|_| invalid());
        self.shared.phone_changed();
        result
    }

    pub fn set_phone_status(&self, fp: &str, enabled: bool) -> Result<()> {
        self.update_phone_grant(fp, |_, grant| {
            grant.share_status = enabled;
            Ok(())
        })
    }

    pub fn set_phone_sleep(&self, fp: &str, enabled: bool) -> Result<()> {
        self.update_phone_grant(fp, |_, grant| {
            if enabled
                && (!grant.permissions.control
                    || grant
                        .target
                        .as_ref()
                        .and_then(|t| t.resolve(&self.shared.store))
                        .is_none())
            {
                return Err(Error::Config("请先确认手机交棒授权和绑定的电脑".into()));
            }
            grant.sleep = enabled;
            Ok(())
        })
    }

    pub fn set_phone_wake(&self, fp: &str, enabled: bool) -> Result<()> {
        self.update_phone_grant(fp, |hub, grant| {
            grant.wake = enabled;
            if enabled && !hub.wake_allowed(&self.shared, grant) {
                return Err(Error::Config("请先确认手机交棒授权和绑定的电脑".into()));
            }
            Ok(())
        })
    }

    pub fn set_phone_hdmi1(&self, fp: &str, enabled: bool) -> Result<()> {
        self.update_phone_grant(fp, |hub, grant| {
            grant.hdmi1 = if enabled {
                Some(hub.hdmi1_preset(&self.shared, grant).ok_or_else(|| {
                    Error::Config("请检查交棒权限、HDMI 1 预设和显示器 KVM 模式".into())
                })?)
            } else {
                None
            };
            Ok(())
        })
    }

    fn update_phone_grant(
        &self,
        fp: &str,
        update: impl FnOnce(&Hub, &mut Grant) -> Result<()>,
    ) -> Result<()> {
        let hub = self.shared.phone.get().ok_or_else(invalid)?;
        let mut a = lock(&hub.access);
        let mut grant = a
            .grant
            .clone()
            .filter(|g| g.fingerprint == fp)
            .ok_or_else(invalid)?;
        update(hub, &mut grant)?;
        save(&hub.path, Some(&grant))?;
        a.permission_revision += 1;
        a.wake_saved &= grant.wake;
        a.grant = Some(grant);
        drop(a);
        self.shared.phone_changed();
        Ok(())
    }

    pub fn revoke_phone(&self, fp: &str) -> Result<()> {
        let hub = self.shared.phone.get().ok_or_else(invalid)?;
        let mut a = lock(&hub.access);
        if a.grant.as_ref().is_none_or(|g| g.fingerprint != fp) {
            return Err(invalid());
        }
        hub.reset(&mut a, None)?;
        a.pending = None;
        drop(a);
        self.shared.phone_changed();
        Ok(())
    }
}
