use super::*;
use crate::pairing;
use serde_json::{Value, json};

async fn receive<S: AsyncRead + Unpin>(
    s: &mut S,
    buf: &mut Vec<u8>,
    limit: Duration,
) -> Result<Command> {
    let frame = timeout(limit, read_frame(s, buf))
        .await
        .map_err(|_| Error::Timeout)??;
    parse(&frame)
}

async fn send<S: AsyncWrite + Unpin>(s: &mut S, value: Value) -> Result<()> {
    let frame = Frame {
        channel: ChannelId::CONTROLLER,
        kind: 0,
        payload: serde_json::to_vec(&value).map_err(|_| invalid())?,
    };
    if frame.payload.len() > MAX_MOBILE {
        return Err(invalid());
    }
    timeout(Duration::from_secs(2), s.write_all(&frame.encode()?))
        .await
        .map_err(|_| Error::Timeout)?
        .map_err(io)
}

pub(in crate::link) async fn serve_phone<S: AsyncRead + AsyncWrite + Unpin>(
    shared: &Shared,
    s: &mut S,
    mut buf: Vec<u8>,
    fp: Fingerprint,
    addr: IpAddr,
) -> Result<()> {
    let hub = shared.phone.get().ok_or_else(invalid)?;
    if !local(addr) || shared.store.find(&fp).is_some() || fp == shared.identity.fingerprint {
        return Err(invalid());
    }
    let Command::Open {
        version,
        name,
        pair,
        commit,
    } = receive(s, &mut buf, HANDSHAKE_TIMEOUT).await?
    else {
        return Err(invalid());
    };
    if version != PROTOCOL_VERSION {
        return send(s, json!({"type":"version","version":PROTOCOL_VERSION})).await;
    }
    let name = name.trim();
    if name.is_empty() || name.len() > 100 || name.chars().any(char::is_control) {
        return Err(invalid());
    }
    let id = shared.next_session.fetch_add(1, Ordering::Relaxed);
    let client = Client {
        shared,
        hub,
        fp,
        id,
    };
    if pair {
        if lock(&hub.access).grant.is_some() {
            return send(s, json!({"type":"occupied"})).await;
        }
        let commit = auth::parse_fingerprint(&commit).ok_or_else(invalid)?;
        let nonce = pairing::new_nonce()?;
        let name_pc = shared.local_id();
        let platform = lock(&shared.me).platform;
        send(
            s,
            json!({
                "type":"challenge", "nonce":auth::to_hex(&nonce), "name":name_pc,
                "version":PROTOCOL_VERSION, "platform":platform
            }),
        )
        .await?;
        let Command::Reveal {
            nonce: client_nonce,
        } = receive(s, &mut buf, HANDSHAKE_TIMEOUT).await?
        else {
            return Err(invalid());
        };
        let client_nonce = auth::parse_fingerprint(&client_nonce).ok_or_else(invalid)?;
        if !pairing::verify_commit(&commit, &client_nonce) {
            return Err(invalid());
        }
        let code = pairing::pairing_code(&fp, &shared.identity.fingerprint, &client_nonce, &nonce);
        let rx = client.request_approval(name, code)?;
        send(s, json!({"type":"pending"})).await?;
        let approved = async {
            let phone = async {
                if !matches!(
                    receive(s, &mut buf, PAIRING_TIMEOUT).await?,
                    Command::Confirm { accept: true }
                ) {
                    return Err(invalid());
                }
                Ok(())
            };
            let desktop = async { rx.await.map_err(|_| invalid())?.ok_or_else(invalid) };
            tokio::try_join!(phone, desktop)
        };
        let ((), grant) = timeout(PAIRING_TIMEOUT, approved)
            .await
            .map_err(|_| Error::Timeout)??;
        client.authorize(grant)?;
    }
    if !client.activate() {
        return send(s, json!({"type":"unpaired"})).await;
    }
    let mut cursor = Cursor::new(id, hub.handoffs.snapshot().request);
    let mut own = None;
    let name = shared.local_id();
    let platform = lock(&shared.me).platform;
    send(
        s,
        json!({
            "type":"ready", "version":PROTOCOL_VERSION, "name":name,
            "platform":platform, "run":hub.run
        }),
    )
    .await?;
    let mut output_due = Instant::now();
    let mut first = true;
    loop {
        let cmd = receive(s, &mut buf, Duration::from_secs(6)).await?;
        let grant = client.grant()?;
        let mut result = "ok";
        let mut reply = 0;
        match cmd {
            Command::Poll { follow } => {
                let subscribe =
                    follow && grant.permissions.follow && client.target(&grant).is_some();
                let changed = client.follow(subscribe)?;
                if changed {
                    let current = hub.handoffs.snapshot().request;
                    // 首次快照后，手机可能先发场景请求，再确认跟随订阅。
                    if own != Some(current) {
                        cursor.seen = current;
                    }
                }
                if first && !hub.handoffs.snapshot().busy {
                    client.check().await;
                }
            }
            Command::Check { seq } if cursor.accept(seq) => {
                reply = seq;
                if !client.check().await {
                    result = "changed";
                }
            }
            Command::Switch {
                target,
                revision,
                seq,
            } if cursor.accept(seq) => {
                reply = seq;
                if let Some(request) = client.switch(Some(&target), revision)? {
                    own = Some(request);
                    result = "accepted";
                } else {
                    result = "changed";
                }
            }
            Command::Game { revision, seq } if cursor.accept(seq) => {
                reply = seq;
                own = None;
                result = match client.switch(None, revision)? {
                    Some(request) => client.wait_for_hdmi1(request).await,
                    None => "changed",
                };
            }
            Command::Forget {} => {
                client.forget()?;
                return send(s, json!({"type":"forgotten"})).await;
            }
            _ => return Err(invalid()),
        }
        first = false;
        if reply == 0 && grant.permissions.output && Instant::now() >= output_due {
            output_due = Instant::now() + Duration::from_secs(5);
            client.refresh_audio().await;
        }
        let frame = client.snapshot(&mut cursor, own, result, reply)?;
        send(s, frame).await?;
        tokio::time::sleep(Duration::from_millis(80)).await;
    }
}

struct Client<'a> {
    shared: &'a Shared,
    hub: &'a Hub,
    fp: Fingerprint,
    id: u64,
}

impl Drop for Client<'_> {
    fn drop(&mut self) {
        let mut a = lock(&self.hub.access);
        let pending = a.pending.as_ref().is_some_and(|p| p.request.id == self.id);
        let online = a.online == self.id;
        if pending {
            a.pending = None
        }
        if online {
            a.online = 0;
            a.output = None;
            self.hub.signals.active.store(0, Ordering::Release);
        }
        drop(a);
        if pending || online {
            self.shared.phone_changed()
        }
    }
}

impl Client<'_> {
    fn request_approval(
        &self,
        name: &str,
        code: String,
    ) -> Result<oneshot::Receiver<Option<Grant>>> {
        let mut a = lock(&self.hub.access);
        if a.pending.is_some() || a.grant.is_some() || self.shared.store.find(&self.fp).is_some() {
            return Err(invalid());
        }
        let (answer, rx) = oneshot::channel();
        a.pending = Some(Pending {
            request: PhoneRequest {
                id: self.id,
                name: name.to_owned(),
                fingerprint: auth::to_hex(&self.fp),
                code,
            },
            answer,
        });
        drop(a);
        self.shared.phone_changed();
        Ok(rx)
    }
    fn authorize(&self, grant: Grant) -> Result<()> {
        let mut a = lock(&self.hub.access);
        if a.grant.is_some()
            || grant.fingerprint != auth::to_hex(&self.fp)
            || self.shared.store.find(&self.fp).is_some()
            || (grant.target.is_some() && self.target(&grant).is_none())
        {
            return Err(invalid());
        }
        self.hub.reset(&mut a, Some(grant))?;
        a.pending = None;
        Ok(())
    }
    fn activate(&self) -> bool {
        let mut a = lock(&self.hub.access);
        if a.grant
            .as_ref()
            .is_none_or(|g| g.fingerprint != auth::to_hex(&self.fp))
            || self.shared.store.find(&self.fp).is_some()
        {
            return false;
        }
        a.online = self.id;
        self.hub.signals.active.store(0, Ordering::Release);
        drop(a);
        self.shared.phone_changed();
        true
    }
    fn current<'a>(&self, a: &'a Access) -> Result<&'a Grant> {
        a.grant
            .as_ref()
            .filter(|g| a.online == self.id && g.fingerprint == auth::to_hex(&self.fp))
            .ok_or_else(invalid)
    }
    fn grant(&self) -> Result<Grant> {
        self.current(&lock(&self.hub.access)).cloned()
    }
    fn target(&self, g: &Grant) -> Option<PairedPeer> {
        g.target.as_ref()?.resolve(&self.shared.store)
    }
    fn forget(&self) -> Result<()> {
        let mut a = lock(&self.hub.access);
        self.current(&a)?;
        self.hub.reset(&mut a, None)?;
        drop(a);
        self.shared.phone_changed();
        Ok(())
    }
    fn follow(&self, enabled: bool) -> Result<bool> {
        let a = lock(&self.hub.access);
        self.current(&a)?;
        let next = if enabled { self.id } else { 0 };
        let changed = self.hub.signals.active.swap(next, Ordering::AcqRel) != next;
        drop(a);
        if changed {
            self.shared.phone_changed()
        }
        Ok(changed)
    }
    async fn check(&self) -> bool {
        let ticket = {
            let mut a = lock(&self.hub.access);
            if self.current(&a).is_err()
                || a.last_check
                    .is_some_and(|t| t.elapsed() < Duration::from_millis(800))
            {
                return false;
            }
            a.last_check = Some(Instant::now());
            let Ok(ticket) = self.hub.handoffs.check_position() else {
                return false;
            };
            ticket
        };
        timeout(Duration::from_secs(3), async {
            while !self.hub.handoffs.checked(ticket) {
                tokio::time::sleep(Duration::from_millis(25)).await
            }
        })
        .await
        .is_ok()
    }
    async fn refresh_audio(&self) {
        let source = self.hub.audio.clone();
        let next = timeout(
            Duration::from_millis(750),
            tokio::task::spawn_blocking(move || source.output_name()),
        )
        .await
        .ok()
        .and_then(|result| result.ok())
        .and_then(Result::ok)
        .map(|s| s.chars().take(100).collect::<String>());
        let mut a = lock(&self.hub.access);
        if self.current(&a).is_ok() && next != a.output {
            a.output = next;
            drop(a);
            self.shared.phone_changed();
        }
    }
    async fn wait_for_hdmi1(&self, request: u64) -> &'static str {
        timeout(Duration::from_secs(3), async {
            loop {
                let p = self.hub.handoffs.snapshot();
                if p.request != request {
                    return "changed";
                }
                if !p.busy {
                    return if p.phase == Phase::Hdmi1Requested {
                        "hdmi1_requested"
                    } else {
                        "failed"
                    };
                }
                tokio::time::sleep(Duration::from_millis(8)).await;
            }
        })
        .await
        .unwrap_or("unknown")
    }

    fn switch(&self, fp: Option<&str>, revision: u64) -> Result<Option<u64>> {
        let mut a = lock(&self.hub.access);
        let grant = self.current(&a)?;
        if !grant.permissions.control
            || a.last_switch
                .is_some_and(|t| t.elapsed() < Duration::from_secs(1))
            || *lock(&self.shared.state) != AgentState::Holding
            || lock(&self.shared.conns)
                .values()
                .any(|c| c.state == AgentState::Holding)
        {
            return Ok(None);
        }
        let Some(peer) = self.target(grant) else {
            return Ok(None);
        };
        if lock(&self.shared.conns)
            .get(&peer.device_id())
            .is_some_and(|c| !peer.matches(&c.fingerprint))
        {
            return Ok(None);
        }
        let queued = match fp {
            Some(pin) if peer.fingerprint == pin => self
                .hub
                .handoffs
                .request_if_idle(peer.device_id(), revision)?,
            None if self.hub.game_allowed(self.shared, grant) => {
                self.hub.handoffs.request_hdmi1(revision)?
            }
            _ => return Ok(None),
        };
        if queued.is_some() {
            a.last_switch = Some(Instant::now())
        }
        Ok(queued.map(|p| p.request))
    }
    fn snapshot(
        &self,
        cursor: &mut Cursor,
        own: Option<u64>,
        result: &str,
        seq: u64,
    ) -> Result<Value> {
        let a = lock(&self.hub.access);
        let grant = self.current(&a)?;
        let target = self.target(grant);
        let p = self.hub.handoffs.snapshot();
        let following =
            self.hub.signals.active.load(Ordering::Acquire) == self.id && target.is_some();
        let holding = *lock(&self.shared.state) == AgentState::Holding;
        let conflict = holding
            && lock(&self.shared.conns)
                .values()
                .any(|c| c.state == AgentState::Holding);
        let change = self.hub.signals.latest(self.id, own).and_then(|mark| {
            let peer = target.as_ref().filter(|peer|peer.device_id() == mark.target)?;
            let mine = own == Some(mark.request);
            if !grant.permissions.follow && !mine {
                return None;
            }
            let live = (following || mine) && cursor.take_live(&mark, p.request);
            let missed = mark.session == 0 && grant.permissions.follow && mark.at.elapsed() < Duration::from_secs(86400);
            if !live && !missed {
                return None;
            }
            Some(json!({
                "request":mark.request,"target":peer.fingerprint,"live":live,"missed":missed,
                "age_ms":mark.at.elapsed().as_millis(),"started_ms":mark.started.elapsed().as_millis()
            }))
        });
        let peer = target.as_ref().map(|peer| {
            json!({
                "fingerprint":peer.fingerprint,"name":peer.name,
                "platform":peer.platform,"online":self.shared.is_connected(&peer.device_id())
            })
        });
        Ok(
            json!({"type":"state","seq":seq,"result":result,"revision":p.revision,"request":p.request,
                "phase":p.phase,"busy":p.busy,"holding":holding&&!conflict,"conflict":conflict,"peer":peer,
                "control":grant.permissions.control&&target.is_some(),"following":following,
                "game":self.hub.game_allowed(self.shared,grant),
                "output":a.output,"change":change,"own":own==Some(p.request)
            }),
        )
    }
}
