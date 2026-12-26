package org.deskbaton.irprobe;

import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.function.BooleanSupplier;

final class LanWake {
    static boolean send(ConnectivityManager cm, String address, String mac, BooleanSupplier current)
        throws IOException, InterruptedException {
        byte[] bytes = WakePacket.magic(mac);
        Network network = cm.getActiveNetwork();
        if (bytes == null || network == null)
            return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        LinkProperties links = cm.getLinkProperties(network);
        if (caps == null || links == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))
            return false;
        for (LinkAddress local : links.getLinkAddresses()) {
            byte[] b =
                WakePacket.broadcast(local.getAddress().getAddress(), local.getPrefixLength(), address);
            if (b == null)
                continue;
            InetAddress[] destinations = {InetAddress.getByAddress(b),
                InetAddress.getByAddress(new byte[] {-1, -1, -1, -1}), InetAddress.getByName(address)};
            boolean sent = false;
            try (DatagramSocket socket = new DatagramSocket()) {
                network.bindSocket(socket);
                socket.setBroadcast(true);
                for (int i = 0; i < 3; i++) {
                    if (i != 0)
                        Thread.sleep(500);
                    if (!network.equals(cm.getActiveNetwork()))
                        return sent;
                    for (InetAddress to : destinations) {
                        if (!current.getAsBoolean())
                            return sent;
                        try {
                            socket.send(new DatagramPacket(bytes, bytes.length, to, 9));
                            sent = true;
                        } catch (IOException ignored) {
                            // 有的接入点只允许其中一种广播或单播。
                        }
                    }
                }
            }
            return sent;
        }
        return false;
    }
}
