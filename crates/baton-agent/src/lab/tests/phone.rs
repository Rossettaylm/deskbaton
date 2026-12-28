use super::*;
use baton_core::channel::ChannelId;
use baton_net::frame::Frame;
use baton_net::{Approval, Permissions, TlsIdentity, auth, pairing};
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio_rustls::{TlsConnector, client::TlsStream};

struct Phone(TlsStream<TcpStream>);

#[test]
fn isolated_phone_may_only_prepare_its_authorized_display_once() {
    let agent = isolated_pair();
    let peer = agent.lab.as_ref().unwrap().peer.as_ref().unwrap();
    wait_until("模拟连接", || agent.link.is_online(peer.me())).unwrap();
    let id = TlsIdentity::generate().unwrap();
    let fp = auth::to_hex(&id.fingerprint);
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    runtime.block_on(async {
        let mut phone = Phone::connect(peer, &id).await;
        phone
            .pair(peer, &id, &agent.link.snapshot().fingerprint)
            .await;
        let state = phone.poll().await;
        assert_eq!(state["sleep"], false);
        assert_eq!(state["share_status"], false);
        assert!(state["device"].is_null());
        assert_eq!(state["wake"], false);
        assert!(state["wol_mac"].is_null());
        let activate = |seq: u64, rev: u64| json!({"type":"activate","seq":seq,"revision":rev});
        let rev = state["revision"].as_u64().unwrap();
        phone.send(activate(1, rev)).await;
        assert_eq!(phone.read().await["result"], "changed");
        assert!(peer.link.set_phone_wake(&"b".repeat(64), true).is_err());
        peer.link.set_phone_wake(&fp, true).unwrap();
        assert!(peer.link.phone().wake_enabled);
        assert_eq!(phone.poll().await["wake"], true);
        phone.send(activate(2, rev + 1)).await;
        assert_eq!(phone.read().await["result"], "changed");
        phone.send(activate(3, rev)).await;
        let accepted = phone.read().await;
        assert_eq!(accepted["result"], "queued");
        assert_eq!(accepted["holding"], false);
        assert!(accepted["change"].is_null());
        phone.send(activate(4, rev)).await;
        assert_eq!(phone.read().await["result"], "recent");
        peer.link.set_phone_wake(&fp, false).unwrap();
        let revoked = phone.poll().await;
        assert_eq!(revoked["wake"], false);
        assert!(revoked["wol_mac"].is_null());
        assert_eq!(agent.handoffs.snapshot().request, 0);
        assert_eq!(peer.handoffs.snapshot().request, 0);
        assert_eq!(
            *agent.lab.as_ref().unwrap().display.current.lock().unwrap(),
            LOCAL
        );
    });
}

#[test]
fn isolated_phone_sleep_requires_fresh_authorization_and_never_switches() {
    let mac = isolated_pair();
    let win = mac.lab.as_ref().unwrap().peer.as_ref().unwrap();
    wait_until("模拟电脑", || mac.link.is_online(win.me())).unwrap();
    let id = TlsIdentity::generate().unwrap();
    let fp = auth::to_hex(&id.fingerprint);
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    runtime.block_on(async {
        let mut phone = Phone::connect(win, &id).await;
        phone.pair(win, &id, &mac.link.snapshot().fingerprint).await;
        let sleep = |seq: u64, revision: u64, ticket: &Value| json!({"type":"sleep","seq":seq,"revision":revision,"ticket":ticket});
        let first = phone.poll().await;
        let rev = first["revision"].as_u64().unwrap();
        assert!(first["sleep_ticket"].is_null());
        phone.send(sleep(1, rev, &json!("unauthorized"))).await;
        assert_eq!(phone.read().await["result"], "changed");
        win.link.set_phone_status(&fp, true).unwrap();
        let state = phone.poll().await;
        assert_eq!(state["device"]["battery"], 82);
        assert_eq!(state["device"]["locked"], true);
        assert_eq!(state["sleep"], false);
        assert!(win.link.set_phone_sleep(&"a".repeat(64), true).is_err());
        win.link.set_phone_status(&fp, false).unwrap();
        win.link.set_phone_sleep(&fp, true).unwrap();
        let state = phone.poll().await;
        assert!(state["device"].is_null());
        assert_eq!(state["sleep"], true);
        assert_eq!(state["wake"], false);
        assert!(state["sleep_ticket"].is_string());
        phone.send(sleep(2, rev + 1, &state["sleep_ticket"])).await;
        let changed = phone.read().await;
        assert_eq!(changed["result"], "changed");
        win.link.set_phone_sleep(&fp, false).unwrap();
        phone.send(sleep(3, rev, &changed["sleep_ticket"])).await;
        assert_eq!(phone.read().await["result"], "changed");
        win.link.set_phone_sleep(&fp, true).unwrap();
        let old = phone.poll().await;
        let mut again = Phone::connect(win, &id).await;
        assert_eq!(again.open(12).await["type"], "ready");
        again.poll().await;
        again.send(sleep(1, rev, &old["sleep_ticket"])).await;
        let current = again.read().await;
        assert_eq!(current["result"], "changed");
        mac.files.set_auto_accept(false);
        let probe = tempfile::NamedTempFile::new().unwrap();
        std::fs::write(probe.path(), "测试睡眠保护").unwrap();
        let transfer = win.files.send(mac.me(), &[probe.path().to_owned()]).unwrap();
        wait_until("等待文件确认", || mac.files.snapshot().iter().any(|v|
            v.id == transfer && v.phase == Phase::Pending)).unwrap();
        again.send(sleep(2, rev, &current["sleep_ticket"])).await;
        let blocked = again.read().await;
        assert_eq!(blocked["result"], "changed");
        assert_eq!(blocked["sleep_block"], "transfer");
        assert!(blocked["sleep_ticket"].is_null());
        win.files.cancel(mac.me(), transfer);
        let current = again.poll().await;
        assert_eq!(win.lab.as_ref().unwrap().power.sleep_count(), 0);
        again.send(sleep(3, rev, &current["sleep_ticket"])).await;
        let accepted = again.read().await;
        assert_eq!(accepted["result"], "sleep_queued");
        assert!(accepted["change"].is_null());
        assert!(accepted["sleep_ticket"].is_null());
        assert_eq!(again.poll().await["sleep_failed"], false);
        again.send(sleep(4, rev, &current["sleep_ticket"])).await;
        assert_eq!(again.read().await["result"], "changed");
        assert_eq!(win.lab.as_ref().unwrap().power.sleep_count(), 1);
        assert_eq!(mac.lab.as_ref().unwrap().power.sleep_count(), 0);
        let mut holding = Phone::connect(&mac, &id).await;
        holding.pair(&mac, &id, &win.link.snapshot().fingerprint).await;
        mac.link.set_phone_sleep(&fp, true).unwrap();
        let state = holding.poll().await;
        assert_eq!(state["holding"], true);
        *lock(&mac.lab.as_ref().unwrap().power.reject) = true;
        holding.send(sleep(1, state["revision"].as_u64().unwrap(), &state["sleep_ticket"])).await;
        assert_eq!(holding.read().await["result"], "sleep_queued");
        assert_eq!(holding.poll().await["sleep_failed"], true);
        assert_eq!(mac.handoffs.snapshot().request, 0);
        assert_eq!(win.handoffs.snapshot().request, 0);
        assert_eq!(*mac.lab.as_ref().unwrap().display.current.lock().unwrap(), LOCAL);
    });
}

#[test]
fn isolated_phone_return_defers_sound_until_target_rechecks_the_input() {
    let mac = isolated_pair();
    let win = mac.lab.as_ref().unwrap().peer.as_ref().unwrap();
    wait_until("模拟持棒", || {
        mac.link.is_online(win.me()) && mac.link.local_state() == AgentState::Holding
    })
    .unwrap();
    let id = TlsIdentity::generate().unwrap();
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    runtime.block_on(async {
        let mut phone = Phone::connect(&mac, &id).await;
        let target = win.link.snapshot().fingerprint;
        phone.pair(&mac, &id, &target).await;
        let state = phone.poll().await;
        phone.send(json!({"type":"switch", "seq":1,"target":target, "revision":state["revision"], "wait_for_target":true})).await;
        let ack = phone.read().await;
        assert_eq!(ack["result"], "accepted");
        assert!(ack["change"].is_null());
        wait_until("模拟回程交棒", ||win.link.local_state()==AgentState::Holding && !mac.handoffs.snapshot().busy).unwrap();
        let completed=phone.poll().await;
        assert_eq!(completed["own"], true);
        assert_eq!(completed["phase"],"completed");
        assert!(completed["change"].is_null());
    });
}

#[test]
fn isolated_phone_hdmi1_requires_grant_and_reports_one_write_to_only_its_initiator() {
    let agent = isolated_pair();
    let peer = agent.lab.as_ref().unwrap().peer.as_ref().unwrap();
    wait_until("模拟持棒", || {
        agent.link.is_online(peer.me()) && agent.link.local_state() == AgentState::Holding
    })
    .unwrap();
    let id = TlsIdentity::generate().unwrap();
    let fp = auth::to_hex(&id.fingerprint);
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    runtime.block_on(async {
        let mut phone = Phone::connect(&agent, &id).await;
        phone
            .pair(&agent, &id, &peer.link.snapshot().fingerprint)
            .await;
        let first = phone.poll().await;
        assert_eq!(first["game"], false);
        phone
            .send(json!({"type":"game","seq":1,"revision":first["revision"]}))
            .await;
        assert_eq!(phone.read().await["result"], "changed");
        assert!(agent.link.set_phone_hdmi1(&"b".repeat(64), true).is_err());
        agent.link.set_phone_hdmi1(&fp, true).unwrap();
        assert_eq!(phone.poll().await["game"], true);
        phone
            .send(json!({"type":"game","seq":2,"revision":100}))
            .await;
        assert_eq!(phone.read().await["result"], "changed");
        assert_eq!(agent.handoffs.snapshot().request, 0);
        phone
            .send(json!({"type":"game","seq":3,"revision":first["revision"]}))
            .await;
        let response = phone.read().await;
        assert_eq!(response["seq"], 3);
        assert_eq!(response["result"], "hdmi1_requested");
        assert_eq!(response["phase"], "hdmi1_requested");
        assert_eq!(response["holding"], false);
        assert!(response["change"].is_null());
        assert_eq!(agent.handoffs.snapshot().request, 1);
        assert_eq!(peer.handoffs.snapshot().request, 0);
        assert_eq!(
            agent
                .lab
                .as_ref()
                .unwrap()
                .display
                .current
                .lock()
                .unwrap()
                .0,
            3
        );
        let mut again = Phone::connect(&agent, &id).await;
        assert_eq!(again.open(12).await["type"], "ready");
        let snapshot = again.poll().await;
        assert!(snapshot["change"].is_null());
        assert_eq!(snapshot["result"], "ok");
        agent.link.set_phone_hdmi1(&fp, false).unwrap();
        assert_eq!(again.poll().await["game"], false);
    });
}

#[test]
#[ignore = "需要 Android 模拟器，在终端逐台输入手机所示配对码"]
fn android_emulator_roundtrip() -> Result<()> {
    let mac = isolated_pair();
    let windows = mac.lab.as_ref().unwrap().peer.as_deref().unwrap();
    wait_until("两台模拟电脑", || {
        mac.link.is_online(windows.me()) && mac.link.local_state() == AgentState::Holding
    })?;
    let wait = Duration::from_secs(300);
    for (pc, target) in [(&mac, windows), (windows, &mac)] {
        let addr = pc.link.local_addr();
        assert!(addr.ip().is_loopback());
        println!(
            "在模拟器中添加 {} · 10.0.2.2:{}，核对指纹 {}",
            pc.me().0,
            addr.port(),
            &pc.link.snapshot().fingerprint[..12]
        );
        wait_for("收到配对请求", wait, || {
            pc.link.phone().pending.is_some()
        })?;
        let pending = pc.link.phone().pending.unwrap();
        println!("请在此输入模拟器显示的六位数字并在模拟器中确认");
        let mut code = String::new();
        std::io::stdin().read_line(&mut code).map_err(io_error)?;
        pc.link.decide_phone(
            Approval {
                id: pending.id,
                code: code.trim().to_owned(),
                fingerprint: pending.fingerprint,
                target: Some(target.link.snapshot().fingerprint),
                permissions: Permissions {
                    control: true,
                    follow: true,
                    output: true,
                },
            },
            true,
        )?;
        wait_for(
            "手机建立连接并读取模拟音频输出",
            wait,
            || pc.link.phone().output.as_deref() == Some("模拟输出"),
        )?;
        let fp = pc.link.phone().grant.unwrap().fingerprint;
        pc.link.set_phone_hdmi1(&fp, true)?;
        pc.link.set_phone_wake(&fp, true)?;
        pc.link.set_phone_status(&fp, true)?;
        pc.link.set_phone_sleep(&fp, true)?;
    }
    assert_eq!(
        mac.link.phone().grant.unwrap().fingerprint,
        windows.link.phone().grant.unwrap().fingerprint
    );
    println!("核对模拟状态，分别点两台的睡眠并确认");
    wait_for("仅模拟睡眠，不切换画面", wait, || {
        [&mac, windows]
            .iter()
            .all(|pc| pc.lab.as_ref().unwrap().power.sleep_count() == 1)
    })?;
    assert_eq!(mac.link.local_state(), AgentState::Holding);
    assert_eq!(windows.link.local_state(), AgentState::Idle);
    for (label, target) in [("Windows", windows), ("Mac 工作", &mac)] {
        println!("点按模拟器中的「{label}」");
        wait_for("模拟接棒", wait, || {
            target.link.local_state() == AgentState::Holding && !target.handoffs.snapshot().busy
        })?;
    }
    println!("点按模拟器中的「玩 Switch」");
    wait_for("请求模拟 HDMI 1", wait, || {
        mac.handoffs.snapshot().phase == baton_core::coordinator::Phase::Hdmi1Requested
    })?;
    assert_eq!(mac.link.local_state(), AgentState::Idle);
    assert_eq!(windows.link.local_state(), AgentState::Idle);
    let display = &mac.lab.as_ref().unwrap().display;
    assert_eq!(*display.current.lock().unwrap(), GAME);
    println!("点 Mac 工作，取消等待，再点一次。回车模拟 Switch 休眠后搜到 Windows");
    std::io::stdin()
        .read_line(&mut String::new())
        .map_err(io_error)?;
    assert_eq!(*display.current.lock().unwrap(), GAME);
    let request = windows.handoffs.snapshot().request;
    *display.current.lock().unwrap() = REMOTE;
    wait_for("先到 Windows，再自动交棒给 Mac", wait, || {
        mac.link.local_state() == AgentState::Holding && !windows.handoffs.snapshot().busy
    })?;
    assert_eq!(windows.handoffs.snapshot().request, request + 1);
    assert_eq!(*display.current.lock().unwrap(), LOCAL);
    println!("再点玩 Switch，点 Mac 工作。回车模拟直接搜到 Mac");
    wait_for("再次进入模拟 HDMI 1", wait, || {
        *display.current.lock().unwrap() == GAME
    })?;
    std::io::stdin()
        .read_line(&mut String::new())
        .map_err(io_error)?;
    let request = mac.handoffs.snapshot().request;
    *display.current.lock().unwrap() = LOCAL;
    wait_for("直接回到 Mac", wait, || {
        mac.link.local_state() == AgentState::Holding
    })?;
    assert_eq!(mac.handoffs.snapshot().request, request);
    println!("请在模拟器中解除两台电脑的配对");
    wait_for("手机逐台解除配对", wait, || {
        mac.link.phone().grant.is_none() && windows.link.phone().grant.is_none()
    })?;
    assert!(mac.link.is_online(windows.me()));
    assert_eq!(mac.link.local_state(), AgentState::Holding);
    Ok(())
}

impl Phone {
    async fn connect(agent: &Agent, id: &TlsIdentity) -> Self {
        let tcp = TcpStream::connect(agent.link.local_addr()).await.unwrap();
        let tls = TlsConnector::from(id.client.clone())
            .connect(auth::SERVER_NAME.try_into().unwrap(), tcp)
            .await
            .unwrap();
        let server = auth::fingerprint(&tls.get_ref().1.peer_certificates().unwrap()[0]);
        assert_eq!(auth::to_hex(&server), agent.link.snapshot().fingerprint);
        Phone(tls)
    }
    async fn send(&mut self, value: Value) {
        let frame = Frame {
            channel: ChannelId(4),
            kind: 0,
            payload: serde_json::to_vec(&value).unwrap(),
        }
        .encode()
        .unwrap();
        self.0.write_all(&frame).await.unwrap();
    }
    async fn read(&mut self) -> Value {
        let len = self.0.read_u32().await.unwrap();
        assert!((2..4097).contains(&len));
        assert_eq!(self.0.read_u16().await.unwrap(), 0x0400);
        let mut data = vec![0; len as usize - 2];
        self.0.read_exact(&mut data).await.unwrap();
        serde_json::from_slice(&data).unwrap()
    }
    async fn poll(&mut self) -> Value {
        self.send(json!({"type":"poll","follow":true})).await;
        self.read().await
    }
    async fn open(&mut self, version: u32) -> Value {
        self.send(
            json!({"type":"open","version":version,"name":"Android","pair":false,"commit":""}),
        )
        .await;
        self.read().await
    }
    async fn pair(&mut self, agent: &Agent, id: &TlsIdentity, target: &str) {
        let nonce = [7; 32];
        let commit = auth::to_hex(&pairing::commit(&nonce));
        self.send(json!({"type":"open","version":12,"name":"Android","pair":true,"commit":commit}))
            .await;
        let challenge = self.read().await;
        assert!(challenge["platform"].is_string());
        let theirs = auth::parse_fingerprint(challenge["nonce"].as_str().unwrap()).unwrap();
        let fp = auth::parse_fingerprint(&agent.link.snapshot().fingerprint).unwrap();
        let code = pairing::pairing_code(&id.fingerprint, &fp, &nonce, &theirs);
        self.send(json!({"type":"reveal","nonce":auth::to_hex(&nonce)}))
            .await;
        assert_eq!(self.read().await["type"], "pending");
        let pending = agent.link.phone().pending.unwrap();
        assert_eq!(pending.code, code);
        let mut approval = Approval {
            id: pending.id,
            fingerprint: auth::to_hex(&id.fingerprint),
            code: "x".into(),
            target: Some(target.into()),
            permissions: Permissions {
                control: true,
                follow: true,
                output: false,
            },
        };
        assert!(agent.link.decide_phone(approval.clone(), true).is_err());
        approval.code = code;
        agent.link.decide_phone(approval, true).unwrap();
        assert!(agent.link.phone().grant.is_none());
        self.send(json!({"type":"confirm","accept":true})).await;
        let ready = self.read().await;
        assert_eq!(ready["type"], "ready");
        assert_eq!(ready["platform"], challenge["platform"]);
    }
}

#[test]
fn isolated_phone_tls_pair_scene_follow_reconnect_and_revoke() {
    let agent = isolated_pair();
    let peer = agent.lab.as_ref().unwrap().peer.as_ref().unwrap();
    wait_until("两台模拟电脑", || {
        agent.link.is_online(peer.me()) && agent.link.local_state() == AgentState::Holding
    })
    .unwrap();
    let id = TlsIdentity::generate().unwrap();
    let target = peer.link.snapshot().fingerprint;
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    rt.block_on(async {
        tokio::time::timeout(Duration::from_secs(18),async{
            let mut old=Phone::connect(&agent,&id).await;
            assert_eq!(old.open(11).await["type"],"version");
            let mut unpaired=Phone::connect(&agent,&id).await;
            assert_eq!(unpaired.open(12).await["type"],"unpaired");
            let mut phone=Phone::connect(&agent,&id).await;
            phone.pair(&agent,&id,&target).await;
            assert_eq!(agent.link.snapshot().paired.len(),1);
            phone.send(json!({"type":"poll","follow":false})).await;
            let initial=phone.read().await;
            assert_eq!(initial["holding"],true);
            assert_eq!(initial["following"],false);
            assert!(initial["output"].is_null());
            phone.send(json!({"type":"switch","target":"wrong","revision":initial["revision"],"seq":1})).await;
            assert_eq!(phone.read().await["result"],"changed");
            assert_eq!(agent.handoffs.snapshot().request,0);
            phone.send(json!({"type":"check","seq":2})).await;
            assert_eq!(phone.read().await["holding"],true);
            assert_eq!(agent.handoffs.snapshot().request,0);
            phone.send(json!({"type":"switch","target":target,"revision":initial["revision"],"seq":3})).await;
            let mut frame=phone.read().await;
            assert_eq!(frame["result"],"accepted");
            let mut writes=0;
            loop{
                if frame["change"]["live"]==true{
                    writes+=1;
                    assert_eq!(frame["change"]["target"],target);
                }
                if frame["phase"]=="completed"{break}
                frame=phone.poll().await;
            }
            assert_eq!(writes,1);
            assert_eq!(peer.link.local_state(),AgentState::Holding);
            assert!(phone.poll().await["change"].is_null());
            let mut reconnect=Phone::connect(&agent,&id).await;
            assert_eq!(reconnect.open(12).await["type"],"ready");
            assert!(reconnect.poll().await["change"].is_null());
            peer.handoffs.request(None).unwrap();
            wait_until("模拟电脑切回",||agent.link.local_state()==AgentState::Holding && !peer.handoffs.snapshot().busy).unwrap();
            assert!(reconnect.poll().await["change"].is_null());
            agent.handoffs.request(None).unwrap();
            wait_until("电脑热键",||!agent.handoffs.snapshot().busy).unwrap();
            assert_eq!(reconnect.poll().await["change"]["live"],true);
            assert!(reconnect.poll().await["change"].is_null());
            agent.link.unpair(&auth::parse_fingerprint(&target).unwrap()).unwrap();
            let restricted=agent.link.phone().grant.unwrap();
            assert!(!restricted.permissions.control && !restricted.permissions.follow && restricted.target.is_none());
            agent.link.revoke_phone(&auth::to_hex(&id.fingerprint)).unwrap();
            assert!(!agent.link.phone().online);
            let mut removed=Phone::connect(&agent,&id).await;
            assert_eq!(removed.open(12).await["type"],"unpaired");
            assert_eq!(agent.link.snapshot().paired.len(),0);
        }).await.unwrap();
    });
}
