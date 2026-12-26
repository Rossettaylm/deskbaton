package org.deskbaton.irprobe;

import java.nio.ByteBuffer;
import java.util.Arrays;

final class WakePacket {
    static byte[] magic(String mac) {
        if (mac == null || !mac.matches("([0-9a-f]{2}:){5}[0-9a-f]{2}") || "00:00:00:00:00:00".equals(mac))
            return null;
        byte[] bytes = new byte[102];
        Arrays.fill(bytes, 0, 6, (byte) 0xff);
        for (int i = 0; i < 6; i++)
            bytes[6 + i] = (byte) Integer.parseInt(mac.substring(i * 3, i * 3 + 2), 16);
        if ((bytes[6] & 1) != 0)
            return null;
        for (int i = 12; i < bytes.length; i += 6) System.arraycopy(bytes, 6, bytes, i, 6);
        return bytes;
    }

    static byte[] broadcast(byte[] local, int prefix, String target) {
        if (local.length != 4 || !Wire.local(target) || prefix > 30 || prefix < 8)
            return null;
        int host = 0;
        for (String part : target.split("[.]")) host = (host << 8) | Integer.parseInt(part);
        int ip = ByteBuffer.wrap(local).getInt();
        int mask = -1 << (32 - prefix);
        int minimum = target.startsWith("10.") ? 8 : target.startsWith("172.") ? 12 : 16;
        if (prefix < minimum || (ip & mask) != (host & mask) || ip == host || (host & ~mask) == 0
            || (host | mask) == -1)
            return null;
        return ByteBuffer.allocate(4).putInt(ip | ~mask).array();
    }
}
