use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::{Duration, Instant, SystemTime};

use crate::sync::{Header, MAX_CLIPBOARD_BYTES, Version, decode};
use baton_core::channel::ChannelId;
use baton_core::ids::DeviceId;
use baton_core::outbox::PeerRef;
use baton_core::participant::{HandoffParticipant, Payload};
use baton_core::ports::{ClipboardAccess, ClipboardContent, ClipboardRead, Notifier};
use baton_core::{Error, Result};

const TTL: Duration = Duration::from_secs(600);
const RETRY: Duration = Duration::from_secs(3);

struct Copy {
    content: Arc<ClipboardContent>,
    base: Option<Version>,
    when: Instant,
    wall: SystemTime,
}
impl Copy {
    fn expired(&self, now: Instant, wall: SystemTime) -> bool {
        now.saturating_duration_since(self.when) >= TTL
            || wall.duration_since(self.wall).is_ok_and(|d| d >= TTL)
    }
}

#[derive(Default)]
struct Peer {
    local: Version,
    remote: Option<Version>,
    pending: Option<Copy>,
    online: bool,
    announce: bool,
    last: Option<Instant>,
    pull: Option<Version>,
    done: Option<Version>,
}

impl Peer {
    fn changed(&mut self, content: Option<Arc<ClipboardContent>>, now: Instant, wall: SystemTime) {
        self.local.seq += 1;
        self.announce = true;
        self.pull = None;
        self.pending = content.map(|content| Copy {
            content,
            base: self.remote,
            when: now,
            wall,
        });
    }

    fn offer(
        &mut self,
        version: Version,
        base: Option<Version>,
        offer: bool,
        empty: bool,
    ) -> Option<Header> {
        if let Some(old) = self.remote {
            if old.epoch == version.epoch && old.seq > version.seq {
                return None;
            }
            if old.epoch != version.epoch {
                self.announce = true
            }
        }
        if self.remote.is_none() {
            self.announce = true
        }
        if self.remote != Some(version) {
            self.pull = None
        }
        self.remote = Some(version);
        if !offer {
            return None;
        }
        let safe = base == Some(self.local) || (self.local.seq == 0 && empty);
        if !safe || self.done == Some(version) {
            self.done = Some(version);
            return Some(Header::Ack {
                version,
                base: self.local,
            });
        }
        self.pull = Some(version);
        Some(Header::Pull {
            version,
            base: self.local,
        })
    }
}

#[derive(PartialEq)]
enum Mark {
    Revision(u64),
    Fallback(ClipboardRead),
}
fn mark(access: &dyn ClipboardAccess) -> Result<Mark> {
    match access.revision() {
        Some(n) => Ok(Mark::Revision(n)),
        None => access.read().map(Mark::Fallback),
    }
}
#[derive(Default)]
struct State {
    enabled: bool,
    mark: Option<Mark>,
    empty: bool,
    peers: HashMap<String, Peer>,
}

/// 接收回调只投递，读写、版本核对与回执均在剪贴板线程串行执行。
pub struct ClipboardBridge {
    access: Arc<dyn ClipboardAccess>,
    notifier: Arc<dyn Notifier>,
    state: Mutex<State>,
    inbox: Mutex<VecDeque<(DeviceId, Header, Vec<u8>)>>,
}
impl ClipboardBridge {
    pub fn new(
        access: Arc<dyn ClipboardAccess>,
        enabled: bool,
        notifier: Arc<dyn Notifier>,
    ) -> Self {
        let this = Self {
            access,
            notifier,
            state: Mutex::default(),
            inbox: Mutex::default(),
        };
        this.set_enabled(enabled);
        this
    }
    pub fn set_enabled(&self, enabled: bool) {
        let mut s = self.state.lock().unwrap_or_else(PoisonError::into_inner);
        if s.enabled == enabled {
            return;
        }
        self.inbox
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .clear();
        *s = State {
            enabled,
            ..State::default()
        };
        if enabled {
            s.mark = mark(self.access.as_ref()).ok();
            s.empty = matches!(self.access.read(), Ok(ClipboardRead::Empty));
        }
    }
    pub fn pending_counts(&self) -> Vec<(String, usize)> {
        self.state
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .peers
            .iter()
            .filter(|(_, p)| p.pending.is_some())
            .map(|(key, _)| (key.clone(), 1))
            .collect()
    }
    pub fn pending(&self) -> usize {
        self.pending_counts().len()
    }
    pub fn tick(&self, peers: &[PeerRef], send: impl FnMut(&DeviceId, Payload) -> Result<()>) {
        self.tick_at(peers, send, Instant::now(), SystemTime::now())
    }
    fn tick_at(
        &self,
        peers: &[PeerRef],
        mut send: impl FnMut(&DeviceId, Payload) -> Result<()>,
        now: Instant,
        wall: SystemTime,
    ) {
        let mut s = self.state.lock().unwrap_or_else(PoisonError::into_inner);
        if !s.enabled {
            self.inbox
                .lock()
                .unwrap_or_else(PoisonError::into_inner)
                .clear();
            return;
        }
        s.peers.retain(|key, _| peers.iter().any(|p| &p.key == key));
        for peer in peers {
            let p = match s.peers.entry(peer.key.clone()) {
                std::collections::hash_map::Entry::Occupied(e) => e.into_mut(),
                std::collections::hash_map::Entry::Vacant(e) => {
                    let Ok(epoch) = getrandom::u64() else { return };
                    e.insert(Peer {
                        local: Version { epoch, seq: 0 },
                        ..Peer::default()
                    })
                }
            };
            if !peer.online {
                p.pull = None
            }
            p.announce |= peer.online && !p.online;
            p.online = peer.online;
            if p.pending.as_ref().is_some_and(|c| c.expired(now, wall)) {
                p.changed(None, now, wall)
            }
        }
        if self.observe(&mut s, now, wall).is_err() {
            return;
        }
        let mut messages =
            std::mem::take(&mut *self.inbox.lock().unwrap_or_else(PoisonError::into_inner));
        while let Some((from, header, data)) = messages.pop_front() {
            let Some(dest) = peers.iter().find(|p| p.online && p.to == from) else {
                continue;
            };
            let empty = s.empty;
            let Some(p) = s.peers.get_mut(&dest.key) else {
                continue;
            };
            let reply = match header {
                Header::State {
                    version,
                    base,
                    offer,
                } => p.offer(version, base, offer, empty),
                Header::Pull { version, base } if version == p.local => {
                    if let Some(copy) = &p.pending {
                        let content = &copy.content;
                        let msg = Header::Data {
                            version,
                            base,
                            mime: content.format().into(),
                        };
                        if msg
                            .encode(content.bytes().to_vec())
                            .and_then(|packet| send(&from, packet))
                            .is_err()
                        {
                            p.announce = true
                        }
                    }
                    None
                }
                Header::Data {
                    version,
                    base,
                    mime,
                } if p.pull == Some(version) && base == p.local => {
                    let Ok(content) = decode(&mime, data) else {
                        continue;
                    };
                    if mark(self.access.as_ref()).ok() != s.mark {
                        continue;
                    }
                    let expected = match s.mark {
                        Some(Mark::Revision(id)) => Some(id),
                        _ => None,
                    };
                    if let Err(err) = self.access.write_at(&content, expected) {
                        log::warn!("写入剪贴板失败：{err}");
                        continue;
                    }
                    s.mark = mark(self.access.as_ref()).ok();
                    s.empty = false;
                    for (key, peer) in &mut s.peers {
                        if key == &dest.key {
                            peer.done = Some(version);
                            peer.pending = None;
                            peer.pull = None;
                        } else {
                            peer.changed(None, now, wall)
                        }
                    }
                    Some(Header::Ack { version, base })
                }
                Header::Ack { version, base } if version == p.local => {
                    p.pending = None;
                    if p.remote
                        .is_none_or(|r| r.epoch == base.epoch && r.seq <= base.seq)
                    {
                        p.remote = Some(base)
                    }
                    None
                }
                _ => None,
            };
            if let Some(msg) = reply {
                let _ = msg.encode(vec![]).and_then(|packet| send(&from, packet));
            }
        }
        for dest in peers.iter().filter(|p| p.online) {
            let Some(p) = s.peers.get_mut(&dest.key) else {
                continue;
            };
            if p.announce
                || ((p.pending.is_some() || p.remote.is_none())
                    && p.last
                        .is_none_or(|last| now.saturating_duration_since(last) >= RETRY))
            {
                let msg = Header::State {
                    version: p.local,
                    offer: p.pending.is_some(),
                    base: p.pending.as_ref().and_then(|c| c.base),
                };
                p.announce = msg
                    .encode(vec![])
                    .and_then(|packet| send(&dest.to, packet))
                    .is_err();
                p.last = Some(now);
            }
        }
    }
    fn observe(&self, s: &mut State, now: Instant, wall: SystemTime) -> Result<()> {
        let current = mark(self.access.as_ref())?;
        if s.mark.as_ref() == Some(&current) {
            return Ok(());
        }
        let read = match &current {
            Mark::Fallback(value) => value.clone(),
            _ => self.access.read()?,
        };
        if mark(self.access.as_ref())? != current {
            return Err(Error::Clipboard("读取时剪贴板已变化".into()));
        }
        let baseline = s.mark.is_none();
        s.mark = Some(current);
        s.empty = read == ClipboardRead::Empty;
        if baseline {
            return Ok(());
        }
        let content = match read {
            ClipboardRead::Content(c) if c.bytes().len() > MAX_CLIPBOARD_BYTES => {
                self.notifier.notify("剪贴板过大，未同步");
                None
            }
            ClipboardRead::Content(c) if !c.bytes().is_empty() => Some(Arc::new(c)),
            _ => None,
        };
        for p in s.peers.values_mut() {
            p.changed(content.clone(), now, wall)
        }
        Ok(())
    }
}
impl HandoffParticipant for ClipboardBridge {
    fn channel(&self) -> ChannelId {
        ChannelId::CLIPBOARD
    }
    fn pack(&self, _: &DeviceId) -> Result<Option<Payload>> {
        Ok(None)
    }
    fn unpack(&self, from: &DeviceId, payload: Payload) -> Result<()> {
        let header = Header::parse(&payload)?;
        let mut queue = self.inbox.lock().unwrap_or_else(PoisonError::into_inner);
        if queue.len() >= 64
            || queue.iter().map(|p| p.2.len()).sum::<usize>() + payload.data.len()
                > 2 * MAX_CLIPBOARD_BYTES
        {
            return Err(Error::Clipboard("剪贴板接收队列已满".into()));
        }
        queue.push_back((from.clone(), header, payload.data));
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};
    #[derive(Default)]
    struct Clip {
        value: Mutex<Option<ClipboardRead>>,
        seq: AtomicU64,
        writes: Mutex<Vec<ClipboardContent>>,
    }
    impl Clip {
        fn change(&self, c: ClipboardRead) {
            *self.value.lock().unwrap() = Some(c);
            self.seq.fetch_add(1, Ordering::SeqCst);
        }
        fn copy(&self, v: &str) {
            self.change(ClipboardRead::Content(ClipboardContent::Text(v.into())))
        }
    }
    impl ClipboardAccess for Clip {
        fn revision(&self) -> Option<u64> {
            Some(self.seq.load(Ordering::SeqCst))
        }
        fn read(&self) -> Result<ClipboardRead> {
            Ok(self
                .value
                .lock()
                .unwrap()
                .clone()
                .unwrap_or(ClipboardRead::Empty))
        }
        fn write(&self, c: &ClipboardContent) -> Result<()> {
            self.writes.lock().unwrap().push(c.clone());
            self.change(ClipboardRead::Content(c.clone()));
            Ok(())
        }
    }
    impl Notifier for Clip {
        fn notify(&self, _: &str) {}
    }
    struct Side {
        bridge: ClipboardBridge,
        clip: Arc<Clip>,
        peer: PeerRef,
    }
    impl Side {
        fn new(peer: &str) -> Self {
            let clip = Arc::new(Clip::default());
            let bridge = ClipboardBridge::new(clip.clone(), true, clip.clone());
            Self {
                clip,
                bridge,
                peer: PeerRef {
                    key: peer.into(),
                    to: DeviceId(peer.into()),
                    online: true,
                },
            }
        }
        fn step(&self, other: &Self) {
            self.bridge.tick(std::slice::from_ref(&self.peer), |_, p| {
                other.bridge.unpack(&other.peer.to, p)
            });
        }
        fn round(&self, other: &Self) {
            for _ in 0..6 {
                self.step(other);
                other.step(self);
            }
        }
        fn offline(&self) {
            let mut p = self.peer.clone();
            p.online = false;
            self.bridge.tick(&[p], |_, _| unreachable!());
        }
        fn written(&self) -> Vec<String> {
            self.clip
                .writes
                .lock()
                .unwrap()
                .iter()
                .map(|c| String::from_utf8_lossy(c.bytes()).to_string())
                .collect()
        }
    }
    fn pair() -> (Side, Side) {
        let a = Side::new("win");
        let b = Side::new("mac");
        a.round(&b);
        (a, b)
    }
    #[test]
    fn repeat_is_a_copy_but_write_is_not() {
        let (a, b) = pair();
        for v in ["a", "b", "a", "a"] {
            a.clip.copy(v);
            a.round(&b)
        }
        assert_eq!(b.written(), ["a", "b", "a", "a"]);
        assert!(a.written().is_empty());
        assert_eq!(a.bridge.pending(), 0);
    }
    #[test]
    fn latest_only_and_no_replay() {
        let (a, b) = pair();
        for v in ["a", "b", "c"] {
            a.clip.copy(v);
            a.offline();
            assert_eq!(a.bridge.pending(), 1)
        }
        a.round(&b);
        a.offline();
        a.round(&b);
        assert_eq!(b.written(), ["c"]);
    }
    #[test]
    fn first_online_poll_replaces_the_offline_copy_before_sending() {
        let (a, b) = pair();
        a.clip.copy("旧内容");
        a.offline();
        b.offline();
        a.clip.copy("刚复制");
        a.round(&b);
        assert_eq!(b.written(), ["刚复制"]);
        assert_eq!(a.bridge.pending(), 0);
    }

    #[test]
    fn conflict_then_recopy() {
        let (a, b) = pair();
        a.clip.copy("a");
        a.offline();
        b.offline();
        b.clip.copy("b");
        a.round(&b);
        a.offline();
        b.offline();
        a.round(&b);
        assert!(a.written().is_empty() && b.written().is_empty());
        assert_eq!(a.bridge.pending() + b.bridge.pending(), 0);
        a.clip.copy("a");
        a.round(&b);
        assert_eq!(b.written(), ["a"]);
    }
    #[test]
    fn expiry_and_sleep_do_not_extend_on_retry() {
        for (elapsed, expected) in [(599, 1), (600, 0), (601, 0)] {
            let (a, _) = pair();
            let start = Instant::now();
            let wall = SystemTime::now();
            a.clip.copy("a");
            a.bridge.tick_at(
                std::slice::from_ref(&a.peer),
                |_, _| Err(Error::Timeout),
                start,
                wall,
            );
            a.bridge.tick_at(
                std::slice::from_ref(&a.peer),
                |_, _| Ok(()),
                start + Duration::from_secs(5),
                wall + Duration::from_secs(elapsed),
            );
            assert_eq!(a.bridge.pending(), expected);
        }
    }
    #[test]
    fn invalidation_unpair_and_toggle_drop_pending() {
        let (a, b) = pair();
        for v in [
            ClipboardRead::Sensitive,
            ClipboardRead::Empty,
            ClipboardRead::Content(ClipboardContent::ImagePng(vec![0; MAX_CLIPBOARD_BYTES + 1])),
        ] {
            a.clip.copy("old");
            a.offline();
            a.clip.change(v);
            a.round(&b);
            assert_eq!(a.bridge.pending(), 0);
        }
        a.clip.copy("old");
        a.offline();
        a.bridge.set_enabled(false);
        a.clip.copy("secret");
        a.bridge.set_enabled(true);
        a.round(&b);
        a.clip.copy("old");
        a.offline();
        a.bridge.tick(&[], |_, _| unreachable!());
        a.round(&b);
        assert!(b.written().is_empty());
    }
    #[test]
    fn another_copy_invalidates_an_already_prepared_write() {
        let c = Clip::default();
        let revision = c.revision();
        c.copy("本机新值");
        assert!(
            c.write_at(&ClipboardContent::Text("旧值".into()), revision)
                .is_err()
        );
        assert!(c.writes.lock().unwrap().is_empty());
    }

    #[test]
    fn delayed_image_cannot_replace_a_local_copy() {
        let (a, b) = pair();
        a.clip
            .change(ClipboardRead::Content(ClipboardContent::ImagePng(vec![
                1;
                1024
            ])));
        a.step(&b);
        b.step(&a);
        a.step(&b);
        b.clip.copy("new");
        b.round(&a);
        assert!(b.written().is_empty());
        assert_eq!(a.written(), ["new"]);
    }
}
