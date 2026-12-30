package org.deskbaton.irprobe;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import org.json.JSONObject;

final class Link extends Thread {
    interface Listener {
        void compare(Link link, String name, String code, String fingerprint, String platform);
        boolean approved(Link link, Computer computer);
        void state(Link link, Scenes.Report report, JSONObject data, long sentAt);
        void closed(Link link, String message, boolean forgotten);
    }

    private static final class Fault extends IOException {
        Fault(String reason) {
            super(reason);
        }
    }
    final Computer endpoint;
    final boolean pair;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final ArrayBlockingQueue<Boolean> confirm = new ArrayBlockingQueue<>(1);
    private static final class Command {
        final JSONObject body;
        final long queued = SystemClock.elapsedRealtime();
        Command(JSONObject body) {
            this.body = body;
        }
    }
    private final ArrayBlockingQueue<Command> outgoing = new ArrayBlockingQueue<>(1);
    private final Socket raw = new Socket();
    private volatile boolean stopped;
    private volatile boolean follow;
    private volatile boolean wakeSaved;
    private boolean revoked;
    private long serial;
    private SSLSocket tls;

    Link(Computer c, boolean pair, Listener listener) {
        super("DeskBaton-link");
        this.endpoint = c;
        this.pair = pair;
        this.listener = listener;
    }

    void confirm(boolean accept) {
        confirm.offer(accept);
    }
    void follow(boolean enabled) {
        follow = enabled;
    }
    void wakeSaved(boolean saved) {
        wakeSaved = saved;
    }
    boolean revoked() {
        return revoked;
    }
    void finish() {
        stopped = true;
        interrupt();
        try {
            raw.close();
        } catch (IOException ignored) {
        }
    }
    long request(String type, String target, long revision) {
        if (stopped || pair || !isAlive())
            return 0;
        try {
            boolean returning = "return".equals(type);
            if (returning)
                type = "switch";
            JSONObject cmd = new JSONObject().put("type", type);
            if (returning)
                cmd.put("wait_for_target", true);
            long seq = ++serial;
            if (!"forget".equals(type))
                cmd.put("seq", seq);
            if ("switch".equals(type))
                cmd.put("target", target);
            if ("switch".equals(type) || "game".equals(type) || "activate".equals(type) || "sleep".equals(type))
                cmd.put("revision", revision);
            return outgoing.offer(new Command(cmd)) ? seq : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private void send(JSONObject msg) throws Exception {
        if (stopped)
            throw new InterruptedException();
        Wire.send(tls.getOutputStream(), msg.toString());
    }

    private JSONObject read() throws Exception {
        JSONObject msg = new JSONObject(Wire.read(tls.getInputStream()));
        switch (msg.getString("type")) {
            case "version":
                throw new Fault("版本不一致，请同步更新电脑和手机");
            case "unpaired":
                revoked = true;
                throw new Fault("电脑已解除配对");
            case "occupied":
                throw new Fault("电脑已绑定手机，请先在电脑端解除配对");
            default:
                return msg;
        }
    }

    private JSONObject hello() throws Exception {
        Identity identity = Identity.get();
        if (!Wire.local(endpoint.address) || endpoint.port <= 0 || endpoint.port > 65535)
            throw new Fault("请使用局域网地址");
        raw.setTcpNoDelay(true);
        raw.connect(new InetSocketAddress(endpoint.address, endpoint.port), 2600);
        raw.setSoTimeout(5000);
        tls = identity.connect(raw, endpoint.id, pair);
        byte[] server = Wire.hash(tls.getSession().getPeerCertificates()[0].getEncoded());
        String fingerprint = Wire.hex(server);
        if (!pair && !endpoint.id.equals(fingerprint))
            throw new Fault("电脑身份已更改，请重新配对");
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        String name = "PLZ110".equals(Build.MODEL) ? "一加 15T" : Build.MODEL;
        send(new JSONObject()
                .put("type", "open")
                .put("version", Wire.VERSION)
                .put("name", name)
                .put("pair", pair)
                .put("commit", pair ? Wire.hex(Wire.hash(nonce)) : ""));
        JSONObject next = read();
        String expectedPlatform = endpoint.platform;
        if (pair) {
            if (!"challenge".equals(next.getString("type")) || next.getInt("version") != Wire.VERSION)
                throw new Fault("配对协议不一致");
            String pc = next.getString("name");
            String proposed = next.getString("platform");
            if (!"macos".equals(proposed) && !"windows".equals(proposed))
                throw new Fault("只支持 Mac 和 Windows");
            expectedPlatform = proposed;
            String code = Wire.code(identity.fingerprint, server, nonce, Wire.bytes(next.getString("nonce")));
            send(new JSONObject().put("type", "reveal").put("nonce", Wire.hex(nonce)));
            if (!"pending".equals(read().getString("type")))
                throw new Fault("电脑未允许配对");
            ui.post(() -> {
                if (!stopped)
                    listener.compare(this, pc, code, fingerprint, proposed);
            });
            Boolean yes = confirm.poll(115, TimeUnit.SECONDS);
            send(new JSONObject().put("type", "confirm").put("accept", Boolean.TRUE.equals(yes)));
            if (!Boolean.TRUE.equals(yes))
                throw new Fault("配对已取消");
            tls.setSoTimeout(125000);
            next = read();
        }
        if (!"ready".equals(next.optString("type")) || next.getInt("version") != Wire.VERSION)
            throw new Fault("连接版本不一致");
        String platform = next.getString("platform");
        if (!("macos".equals(platform) || "windows".equals(platform)))
            throw new Fault("只支持 Mac 和 Windows");
        if (!expectedPlatform.equals(platform))
            throw new Fault("设备平台已改变，请重新配对");
        if (pair) {
            Computer computer =
                new Computer(fingerprint, next.getString("name"), endpoint.address, endpoint.port, platform);
            ui.post(() -> {
                if (!stopped)
                    listener.approved(this, computer);
            });
        }
        return next;
    }

    @Override
    public void run() {
        String message = "连接已断开";
        boolean forgot = false;
        try {
            JSONObject hello = hello();
            if (pair)
                return;
            String run = hello.getString("run");
            tls.setSoTimeout(4800);
            boolean first = true;
            String sleepTicket = "";
            while (!stopped) {
                Command pending = first ? null : outgoing.poll(430, TimeUnit.MILLISECONDS);
                first = false;
                long sent = SystemClock.elapsedRealtime();
                if (pending != null && sent - pending.queued >= 2000)
                    throw new Fault("请求已过期，请确认画面后再试");
                JSONObject cmd = pending != null
                    ? pending.body
                    : new JSONObject().put("type", "poll").put("follow", follow).put("wake_saved", wakeSaved);
                if ("sleep".equals(cmd.optString("type")))
                    cmd.put("ticket", sleepTicket);
                send(cmd);
                JSONObject reply = read();
                if ("forgotten".equals(reply.getString("type")) && "forget".equals(cmd.optString("type"))) {
                    forgot = true;
                    message = "已解除配对";
                    break;
                }
                if (!"state".equals(reply.getString("type")) || cmd.optLong("seq") != reply.getLong("seq"))
                    throw new Fault("电脑回复与请求不匹配");
                JSONObject peer = reply.optJSONObject("peer");
                Scenes.Report report =
                    new Scenes.Report(endpoint.id, peer == null ? "" : peer.getString("fingerprint"),
                        reply.getLong("revision"), SystemClock.elapsedRealtime());
                report.phase = reply.getString("phase");
                report.holding = reply.getBoolean("holding");
                report.conflict = reply.getBoolean("conflict");
                report.control = reply.getBoolean("control");
                report.game = reply.getBoolean("game");
                report.wake = reply.getBoolean("wake") && report.control;
                sleepTicket = reply.isNull("sleep_ticket") ? "" : reply.getString("sleep_ticket");
                report.sleep = reply.getBoolean("sleep");
                report.sleepReady = !sleepTicket.isEmpty();
                report.sleepFailed = reply.getBoolean("sleep_failed");
                report.sleepBlock = reply.isNull("sleep_block") ? "" : reply.getString("sleep_block");
                report.shareStatus = reply.getBoolean("share_status");
                JSONObject device = reply.optJSONObject("device");
                if (report.shareStatus && device != null) {
                    if (!device.isNull("locked")) report.locked = device.getBoolean("locked");
                    if (!device.isNull("ac")) report.ac = device.getBoolean("ac");
                    if (!device.isNull("charging")) report.charging = device.getBoolean("charging");
                    if (!device.isNull("battery")) report.battery = device.getInt("battery");
                }
                report.peerOnline = peer != null && peer.getBoolean("online");
                report.following = reply.getBoolean("following");
                report.request = reply.getLong("request");
                report.busy = reply.getBoolean("busy");
                report.own = reply.getBoolean("own");
                report.output = reply.isNull("output") ? "" : reply.getString("output");
                report.run = run;
                ui.post(() -> {
                    if (!stopped)
                        listener.state(this, report, reply, sent);
                });
            }
        } catch (Fault e) {
            message = e.getMessage();
        } catch (SSLHandshakeException e) {
            message = "无法验证电脑身份或 TLS 连接";
        } catch (SecurityException e) {
            message = "请允许 DeskBaton 访问局域网";
        } catch (Exception e) {
            message = pair ? "请检查电脑地址、版本和配对请求" : "未连接，等待重试";
            if (!stopped)
                android.util.Log.d("DeskBaton", "连接结束 · " + e.getClass().getSimpleName());
        } finally {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
            String reason = message;
            boolean removed = forgot || revoked;
            ui.post(() -> {
                if (!stopped)
                    listener.closed(this, reason, removed);
            });
        }
    }
}
