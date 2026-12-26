package org.deskbaton.irprobe;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

@SuppressWarnings("deprecation")
final class Discovery implements NsdManager.DiscoveryListener {
    interface Listener {
        void found(Computer computer);
    }
    private static final String SERVICE = "_deskbaton._tcp.";
    private final NsdManager nsd;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
    private final Listener listener;
    private boolean active, busy;

    Discovery(Context context, Listener listener) {
        this.listener = listener;
        nsd = context.getSystemService(NsdManager.class);
    }

    void start() {
        if (active || nsd == null)
            return;
        try {
            active = true;
            nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, this);
        } catch (RuntimeException e) {
            active = false;
        }
    }

    void close() {
        if (active)
            try {
                nsd.stopServiceDiscovery(this);
            } catch (RuntimeException ignored) {
            }
        active = false;
        queue.clear();
    }

    private void next() {
        if (busy || !active || queue.isEmpty())
            return;
        busy = true;
        try {
            nsd.resolveService(queue.removeFirst(), new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo s, int error) {
                    finish(null);
                }
                @Override
                public void onServiceResolved(NsdServiceInfo s) {
                    finish(s);
                }
            });
        } catch (RuntimeException e) {
            finish(null);
        }
    }

    private void finish(NsdServiceInfo s) {
        ui.post(() -> {
            busy = false;
            if (!active)
                return;
            if (s != null) {
                String address = null;
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    for (InetAddress ip : s.getHostAddresses()) {
                        if (Wire.local(ip.getHostAddress())) {
                            address = ip.getHostAddress();
                            break;
                        }
                    }
                } else if (s.getHost() != null)
                    address = s.getHost().getHostAddress();
                byte[] value = s.getAttributes().get("fp");
                String pin = value == null ? "" : new String(value, StandardCharsets.US_ASCII);
                if (pin.matches("[0-9a-f]{64}") && Wire.local(address) && s.getPort() > 0
                    && s.getPort() <= 65535) {
                    listener.found(new Computer(pin, s.getServiceName(), address, s.getPort(), ""));
                }
            }
            next();
        });
    }

    @Override
    public void onServiceFound(NsdServiceInfo s) {
        ui.post(() -> {
            if (active && queue.size() < 16) {
                queue.add(s);
                next();
            }
        });
    }
    @Override
    public void onStartDiscoveryFailed(String type, int code) {
        ui.post(this::close);
    }
    @Override
    public void onStopDiscoveryFailed(String type, int code) {}
    @Override
    public void onServiceLost(NsdServiceInfo s) {}
    @Override
    public void onDiscoveryStarted(String type) {}
    @Override
    public void onDiscoveryStopped(String type) {}
}
