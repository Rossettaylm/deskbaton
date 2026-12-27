//! 三个真实同步器在内存中按 A ↔ B ↔ C 连接。外部写入只模拟系统可见的变化。

use std::sync::{Arc, Mutex};

use baton_clipboard::ClipboardBridge;
use baton_core::Result;
use baton_core::ids::DeviceId;
use baton_core::outbox::PeerRef;
use baton_core::participant::HandoffParticipant;
use baton_core::ports::{ClipboardAccess, ClipboardContent, ClipboardRead, Notifier};

#[derive(Default)]
struct MemoryClipboard {
    writes: Mutex<Vec<ClipboardContent>>,
    excluded: Mutex<Option<u64>>,
}

impl ClipboardAccess for MemoryClipboard {
    fn revision(&self) -> Option<u64> {
        Some(self.writes.lock().unwrap().len() as u64)
    }

    fn read(&self) -> Result<ClipboardRead> {
        if self.revision() == *self.excluded.lock().unwrap() {
            return Ok(ClipboardRead::Sensitive);
        }
        Ok(self
            .writes
            .lock()
            .unwrap()
            .last()
            .cloned()
            .map_or(ClipboardRead::Empty, ClipboardRead::Content))
    }

    fn write(&self, content: &ClipboardContent) -> Result<()> {
        self.writes.lock().unwrap().push(content.clone());
        Ok(())
    }
}

impl Notifier for MemoryClipboard {
    fn notify(&self, _: &str) {}
}

struct Host {
    id: DeviceId,
    clipboard: Arc<MemoryClipboard>,
    bridge: ClipboardBridge,
}

impl Host {
    fn new(name: &str) -> Self {
        let clipboard = Arc::new(MemoryClipboard::default());
        Self {
            id: DeviceId(name.into()),
            bridge: ClipboardBridge::new(clipboard.clone(), true, clipboard.clone()),
            clipboard,
        }
    }

    fn copy(&self, text: &str) {
        self.clipboard
            .write(&ClipboardContent::Text(text.into()))
            .unwrap();
    }

    fn assert_writes(&self, expected: &[&str]) {
        let expected: Vec<_> = expected
            .iter()
            .map(|s| ClipboardContent::Text((*s).into()))
            .collect();
        assert_eq!(
            *self.clipboard.writes.lock().unwrap(),
            expected,
            "{}",
            self.id.0
        );
    }

    fn step(&self, others: &[&Self]) -> usize {
        let peers: Vec<_> = others
            .iter()
            .map(|other| PeerRef {
                key: other.id.0.clone(),
                to: other.id.clone(),
                online: true,
            })
            .collect();
        let mut bodies = 0;
        self.bridge.tick(&peers, |to, payload| {
            let other = others.iter().find(|other| other.id == *to).unwrap();
            bodies += usize::from(!payload.data.is_empty());
            other.bridge.unpack(&self.id, payload)
        });
        bodies
    }
}

fn exchange([a, b, c]: &[Host; 3]) -> [usize; 3] {
    let mut bodies = [0; 3];
    for _ in 0..6 {
        bodies[0] += a.step(&[b]);
        bodies[1] += b.step(&[a, c]);
        bodies[2] += c.step(&[b]);
    }
    assert_eq!(
        a.bridge.pending() + b.bridge.pending() + c.bridge.pending(),
        0
    );
    bodies
}

fn connected() -> [Host; 3] {
    let hosts = ["A", "B", "C"].map(Host::new);
    assert_eq!(exchange(&hosts), [0; 3]);
    hosts
}

#[test]
fn receiving_does_not_forward_but_an_unmarked_rewrite_can() {
    let hosts = connected();
    let [a, b, c] = &hosts;
    a.copy("甲");
    assert_eq!(exchange(&hosts), [1, 0, 0]);
    a.assert_writes(&["甲"]);
    b.assert_writes(&["甲"]);
    c.assert_writes(&[]);

    // 第三方重写与用户再次复制都只留下新的系统序号和相同正文。
    for _ in 0..2 {
        b.copy("甲");
        assert_eq!(exchange(&hosts), [0, 2, 0]);
    }
    a.assert_writes(&["甲", "甲", "甲"]);
    b.assert_writes(&["甲", "甲", "甲"]);
    c.assert_writes(&["甲", "甲"]);
}

#[test]
fn manual_retrieval_outside_the_bridge_also_sends_to_peers() {
    let hosts = connected();
    let [a, b, c] = &hosts;
    let selected = ClipboardContent::Text("取用".into());
    let revision = b.clipboard.revision();
    b.clipboard.write_at(&selected, revision).unwrap();
    assert_eq!(exchange(&hosts), [0, 2, 0]);
    a.assert_writes(&["取用"]);
    c.assert_writes(&["取用"]);
}

#[test]
fn excluding_only_the_selected_revision_stops_relay_and_preserves_a_real_recopy() {
    let hosts = connected();
    let [a, b, c] = &hosts;
    b.copy("待发");
    b.step(&[a, c]);
    assert_eq!(b.bridge.pending(), 2);

    // 假设适配器已准确识别这次写入，沿用现有不可分发的读取结果。
    b.copy("取用");
    *b.clipboard.excluded.lock().unwrap() = b.clipboard.revision();
    assert_eq!(exchange(&hosts), [0; 3]);
    b.assert_writes(&["待发", "取用"]);
    a.assert_writes(&[]);
    c.assert_writes(&[]);

    b.copy("取用");
    assert_eq!(exchange(&hosts), [0, 2, 0]);
    a.assert_writes(&["取用"]);
    c.assert_writes(&["取用"]);
}

#[test]
fn delayed_network_data_is_rejected_but_an_external_replay_gets_a_new_revision() {
    let hosts = connected();
    let [a, b, c] = &hosts;
    a.copy("旧");
    a.step(&[b]);
    b.step(&[a, c]);
    assert_eq!(a.step(&[b]), 1);
    b.copy("新");
    assert_eq!(exchange(&hosts), [0, 2, 0]);
    b.assert_writes(&["新"]);
    a.assert_writes(&["旧", "新"]);
    c.assert_writes(&["新"]);

    b.copy("旧");
    assert_eq!(exchange(&hosts), [0, 2, 0]);
    a.assert_writes(&["旧", "新", "旧"]);
    c.assert_writes(&["新", "旧"]);
}
