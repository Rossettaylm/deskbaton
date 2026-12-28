use super::*;
use baton_core::coordinator::Phase;
use serde_json::json;

#[test]
fn accepts_only_controller_frames_and_the_exact_phone_request_shape() {
    let message = json!({"type":"switch","target":"a".repeat(64),"revision":7,"seq":1});
    let mut wire = Frame {
        channel: ChannelId(4),
        kind: 0,
        payload: serde_json::to_vec(&message).unwrap(),
    };
    assert!(matches!(
        parse(&wire).unwrap(),
        Command::Switch {
            seq: 1,
            revision: 7,
            ..
        }
    ));
    wire.channel = ChannelId::CONTROL;
    assert!(parse(&wire).is_err());
    wire.channel = ChannelId(4);
    wire.kind = 1;
    assert!(parse(&wire).is_err());
    wire.kind = 0;
    wire.payload = br#"{"type":"sleep","seq":4,"revision":3,"ticket":"current"}"#.to_vec();
    assert!(parse(&wire).is_ok());
    for invalid in [
        json!({"type":"sleep","seq":4,"revision":3}),
        json!({"type":"sleep","seq":4,"revision":3,"ticket":"x","target":"other"}),
        json!({"type":"shutdown","seq":4,"revision":3,"ticket":"x"}),
        json!({"type":"activate","revision":0,"seq":1,"target":"win"}),
        json!({"type":"activate","revision":0,"seq":1,"wol_mac":"aa:bb:cc:dd:ee:ff"}),
        json!({"type":"game","revision":0,"seq":1,"input_code":17}),
        json!({"type":"game","revision":0,"seq":1,"target":"hdmi1"}),
        json!({"type":"switch","target":"win","revision":7,"seq":2,"input_code":27}),
        json!({"type":"switch","target":"win","revision":7,"seq":2,"wait_for_target":1}),
        json!({"type":"prepare","handoff_id":10}),
        json!({"type":"poll","wave":[500,500]}),
    ] {
        wire.payload = serde_json::to_vec(&invalid).unwrap();
        assert!(parse(&wire).is_err());
    }
    wire.payload = br#"{"type":"activate","seq":3,"revision":13}"#.to_vec();
    assert!(matches!(
        parse(&wire),
        Ok(Command::Activate {
            seq: 3,
            revision: 13
        })
    ));
    wire.payload = br#"{"type":"game","seq":3,"revision":13}"#.to_vec();
    assert!(matches!(
        parse(&wire),
        Ok(Command::Game {
            seq: 3,
            revision: 13
        })
    ));
    assert!(local("192.168.1.22".parse().unwrap()));
    assert!(!local("8.8.8.8".parse().unwrap()));
}

#[test]
fn target_cannot_change_identity_or_be_repaired_silently() {
    let store = PeerStore::in_memory();
    let mut pc = PairedPeer::new("win", &[1; 32]);
    pc.platform = Some(Platform::Windows);
    pc.paired_at = 123;
    store.upsert(pc.clone()).unwrap();
    let target = Target::bind(&store, &pc.fingerprint).unwrap();
    assert_eq!(target.resolve(&store).unwrap().name, "win");
    let mut other = PairedPeer::new("win", &[2; 32]);
    other.platform = Some(Platform::Windows);
    store.upsert(other).unwrap();
    assert!(target.resolve(&store).is_none());
    pc.paired_at = 456;
    store.upsert(pc).unwrap();
    assert!(target.resolve(&store).is_none());
}

#[test]
fn only_a_live_write_from_this_session_can_fire_once() {
    let signals = ControllerEvents::default();
    let mut progress = HandoffProgress::default();
    progress.request = 5;
    progress.target = Some(DeviceId("win".into()));
    signals.active.store(10, Ordering::Release);
    for stage in [
        Phase::Checking,
        Phase::Switching,
        Phase::Failed,
        Phase::Receiving,
        Phase::Received,
    ] {
        progress.phase = stage;
        signals.observe(&progress);
        assert!(signals.latest(0, None).is_none());
    }
    progress.phase = Phase::Confirming;
    signals.observe(&progress);
    let mark = signals.latest(0, None).unwrap();
    let mut cursor = Cursor::new(10, 4);
    assert!(cursor.take_live(&mark, 5));
    assert!(!cursor.take_live(&mark, 5));
    assert!(!Cursor::new(11, 4).take_live(&mark, 5));
    assert!(!Cursor::new(10, 5).take_live(&mark, 5));
    assert!(!Cursor::new(10, 4).take_live(&mark, 6));
    signals.active.store(0, Ordering::Release);
    progress.phase = Phase::OfflineRequested;
    progress.request = 6;
    signals.observe(&progress);
    let mark = signals.latest(0, None).unwrap();
    assert_eq!(mark.session, 0);
    assert!(!cursor.take_live(&mark, 6));
}

#[test]
fn stale_links_and_replayed_phone_commands_cannot_operate() {
    let mut c = Cursor::new(13, 6);
    assert!(c.accept(1));
    assert!(!c.accept(1));
    assert!(!c.accept(0));
    assert!(c.accept(2));
}

#[test]
fn authorization_roundtrips_only_in_separate_phone_store_and_can_be_revoked() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("controller.toml");
    let grant = Grant {
        fingerprint: "a".repeat(64),
        name: "OnePlus".into(),
        target: None,
        hdmi1: None,
        wake: false,
        sleep: false,
        share_status: false,
        permissions: Permissions {
            control: false,
            follow: false,
            output: false,
        },
    };
    save(&path, Some(&grant)).unwrap();
    let loaded = load(&path).unwrap().unwrap();
    assert_eq!(loaded.fingerprint, "a".repeat(64));
    assert!(!loaded.permissions.control);
    assert!(!loaded.wake);
    assert!(!loaded.sleep && !loaded.share_status);
    assert!(!std::fs::read_to_string(&path).unwrap().contains("wake"));
    save(
        &path,
        Some(&Grant {
            wake: true,
            ..loaded
        }),
    )
    .unwrap();
    assert!(load(&path).unwrap().unwrap().wake);
    assert!(!dir.path().join("peers.toml").exists());
    save(&path, None).unwrap();
    assert!(load(&path).unwrap().is_none());
    std::fs::write(&path, "[phone]\nname='bad'\naccess='any'").unwrap();
    assert!(load(&path).is_err());
}

#[test]
fn first_controller_frame_v12_has_a_distinct_channel_and_fixed_encoding() {
    let msg = br#"{"type":"open","version":12,"name":"OnePlus","pair":false,"commit":""}"#;
    let frame = Frame {
        channel: ChannelId::CONTROLLER,
        kind: 0,
        payload: msg.to_vec(),
    };
    let mut expected = ((msg.len() + 2) as u32).to_be_bytes().to_vec();
    expected.extend([4, 0]);
    expected.extend(msg);
    assert_eq!(frame.encode().unwrap(), expected);
    assert!(matches!(
        parse(&frame),
        Ok(Command::Open {
            version: PROTOCOL_VERSION,
            pair: false,
            ..
        })
    ));
    let idle = Frame {
        channel: ChannelId::CONTROLLER,
        kind: 0,
        payload: br#"{"type":"forget","arbitrary":true}"#.to_vec(),
    };
    assert!(parse(&idle).is_err());
}
