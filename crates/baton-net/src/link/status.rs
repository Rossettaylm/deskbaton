//! 状态与连接同寿命。仅一个未发送帧，撤销会覆盖任何排队中的读数。

use baton_core::participant::HandoffParticipant;
use baton_core::state::DeviceStatus;

use super::*;

const SAMPLE: Duration = Duration::from_secs(2);
const REFRESH: Duration = Duration::from_secs(10);
const EXPIRE: Duration = Duration::from_secs(20);
const MAX_SIZE: usize = 256;

#[derive(Default)]
pub(super) struct Inbox {
    latest: Mutex<Option<(DeviceStatus, Instant)>>,
    window: Option<Instant>,
    received: u8,
}

impl Inbox {
    pub(super) fn snapshot(&self, now: Instant) -> (Option<DeviceStatus>, Option<u64>) {
        let Some((status, received)) = *lock(&self.latest) else {
            return (None, None);
        };
        let age = now.saturating_duration_since(received);
        ((age < EXPIRE).then_some(status), Some(age.as_secs()))
    }

    pub(super) fn receive(&mut self, peer: &DeviceId, frame: Frame) -> bool {
        if frame.kind != 0 || frame.payload.len() > MAX_SIZE {
            return false;
        }
        // 留出连续切换共享开关的余量，限制单连接触发界面刷新的频率。
        if self
            .window
            .is_none_or(|start| start.elapsed() >= Duration::from_secs(1))
        {
            self.window = Some(Instant::now());
            self.received = 0;
        }
        if self.received >= 8 {
            // 撤销不能被限流丢弃，重复撤销不重复通知。
            return frame.payload == b"null" && lock(&self.latest).take().is_some();
        }
        self.received += 1;
        self.unpack(
            peer,
            Payload {
                format: "application/json".into(),
                data: frame.payload,
            },
        )
        .is_ok()
    }
}

impl HandoffParticipant for Inbox {
    fn channel(&self) -> ChannelId {
        ChannelId::STATUS
    }

    fn pack(&self, _: &DeviceId) -> Result<Option<Payload>> {
        Ok(None)
    }

    fn unpack(&self, _: &DeviceId, payload: Payload) -> Result<()> {
        let value: Option<DeviceStatus> =
            serde_json::from_slice(&payload.data).map_err(|e| Error::Net(e.to_string()))?;
        if value.and_then(|s| s.battery).is_some_and(|n| n > 100) {
            return Err(Error::Net("电量超出范围".into()));
        }
        *lock(&self.latest) = value.map(|s| (s, Instant::now()));
        Ok(())
    }
}

fn frame(value: Option<DeviceStatus>) -> Result<Frame> {
    Ok(Frame {
        channel: ChannelId::STATUS,
        kind: 0,
        payload: serde_json::to_vec(&value).map_err(|e| Error::Net(e.to_string()))?,
    })
}

impl Conn {
    fn queue_status(&mut self, value: Option<DeviceStatus>) {
        if let Ok(frame) = frame(value) {
            lock(&self.outbox.queue).replace_status(frame);
            self.outbox.wake.notify_one();
            self.sent = value.map(|s| (s, Instant::now()));
        }
    }
}

impl Shared {
    pub(super) fn status_changed(&self) {
        if let Some(observer) = &self.observer {
            observer.status_changed();
        }
    }

    fn sharing(&self, c: &Conn) -> bool {
        self.store
            .find(&c.fingerprint)
            .is_some_and(|peer| peer.share_status)
    }
}

impl TcpPeerLink {
    pub fn set_share_status(&self, fingerprint: &Fingerprint, enabled: bool) -> Result<()> {
        self.shared.store.set_share_status(fingerprint, enabled)?;
        if enabled {
            self.shared.sample_now.notify_one();
        } else {
            for c in lock(&self.shared.conns)
                .values_mut()
                .filter(|c| &c.fingerprint == fingerprint)
            {
                c.queue_status(None);
            }
        }
        self.shared.status_changed();
        Ok(())
    }
}

pub(super) async fn publish(shared: Arc<Shared>, source: Arc<dyn StatusSource>) {
    loop {
        tokio::select! {
            _ = shared.sample_now.notified() => {}
            _ = tokio::time::sleep(SAMPLE) => {}
        }
        if !lock(&shared.conns).values().any(|c| shared.sharing(c)) {
            continue;
        }
        let reader = source.clone();
        let Ok(sample) = tokio::task::spawn_blocking(move || reader.sample()).await else {
            continue;
        };
        let status = sample.unwrap_or_default();
        // 采集期间可能已经撤销授权或重新配对，入队前复核。
        for c in lock(&shared.conns).values_mut() {
            if shared.sharing(c)
                && c.sent.is_none_or(|(old, at)| {
                    at.elapsed() >= REFRESH
                        || (old != status && at.elapsed() >= Duration::from_secs(1))
                })
            {
                c.queue_status(Some(status));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wire_format_and_control_priority() {
        assert_eq!(baton_core::protocol::PROTOCOL_VERSION, 11);
        let sample = frame(Some(DeviceStatus {
            ac: Some(true),
            battery: Some(0),
            charging: None,
            locked: Some(false),
        }))
        .unwrap();
        assert_eq!(sample.channel.0, 3);
        assert_eq!(sample.kind, 0);
        assert_eq!(
            sample.payload,
            br#"{"ac":true,"battery":0,"charging":null,"locked":false}"#
        );
        let mut queue = SendQueue::default();
        queue.replace_status(sample);
        queue.replace_status(frame(None).unwrap());
        queue.push_control(
            Frame::message(&Message::Heartbeat {
                state: AgentState::Idle,
            })
            .unwrap(),
        );
        assert_eq!(queue.next_frame().unwrap().channel, ChannelId::CONTROL);
        assert_eq!(queue.next_frame().unwrap().payload, b"null");
        assert!(queue.is_empty());
    }

    #[test]
    fn expires_without_replaying_readings() {
        let mut inbox = Inbox::default();
        let peer = DeviceId("a".into());
        let status = DeviceStatus {
            locked: Some(true),
            ..Default::default()
        };
        assert!(inbox.receive(&peer, frame(Some(status)).unwrap()));
        let now = Instant::now();
        assert!(
            !inbox.receive(
                &peer,
                frame(Some(DeviceStatus {
                    battery: Some(101),
                    ..status
                }))
                .unwrap()
            )
        );
        assert_eq!(inbox.snapshot(now), (Some(status), Some(0)));
        assert_eq!(inbox.snapshot(now + EXPIRE), (None, Some(20)));
        assert!(inbox.receive(&peer, frame(None).unwrap()));
        assert_eq!(inbox.snapshot(now), (None, None));
    }
}
