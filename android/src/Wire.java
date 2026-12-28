package org.deskbaton.irprobe;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

final class Wire {
    static final int VERSION = 12;
    private static final int CHANNEL = 4;
    private static final int MAX = 4096;

    static boolean local(String address) {
        if (address == null || !address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))
            return false;
        String[] parts = address.split("\\.");
        for (String part : parts) {
            if (Integer.parseInt(part) > 255 || (part.length() > 1 && part.startsWith("0")))
                return false;
        }
        int a = Integer.parseInt(parts[0]), b = Integer.parseInt(parts[1]);
        return a == 10 || (a == 172 && b >= 16 && b < 32) || (a == 192 && b == 168) || (a == 169 && b == 254);
    }

    static InetSocketAddress manualAddress(String input) {
        String[] parts = input.trim().split(":", -1);
        if (parts.length > 2 || !local(parts[0]))
            return null;
        int port = 47800;
        if (parts.length == 2) {
            if (!parts[1].matches("[0-9]{1,5}"))
                return null;
            port = Integer.parseInt(parts[1]);
            if (port == 0 || port > 65535)
                return null;
        }
        return InetSocketAddress.createUnresolved(parts[0], port);
    }

    static String hex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) output.append(hex[(b & 255) >>> 4]).append(hex[b & 15]);
        return output.toString();
    }

    static byte[] bytes(String text) throws IOException {
        if (!text.matches("[0-9a-f]{64}"))
            throw new IOException("配对数据格式错误");
        byte[] result = new byte[32];
        for (int i = 0; i < 32; i++)
            result[i] = (byte) Integer.parseInt(text.substring(2 * i, 2 * i + 2), 16);
        return result;
    }

    static byte[] hash(byte[]... blocks) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (byte[] block : blocks) sha.update(block);
            return sha.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String code(byte[] client, byte[] server, byte[] nonce, byte[] theirs) {
        byte[] h = hash("deskbaton-pair-v1".getBytes(StandardCharsets.UTF_8), client, server, nonce, theirs);
        long number = ByteBuffer.wrap(h).getInt() & 0xffffffffL;
        return String.format(Locale.ROOT, "%06d", number % 1000000L);
    }

    static void send(OutputStream out, String value) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX)
            throw new IOException("手机请求过长");
        DataOutputStream stream = new DataOutputStream(out);
        stream.writeInt(data.length + 2);
        stream.writeByte(CHANNEL);
        stream.writeByte(0);
        stream.write(data);
        stream.flush();
    }

    static String read(InputStream in) throws IOException {
        DataInputStream stream = new DataInputStream(in);
        int size = stream.readInt();
        if (size < 2 || size > MAX + 2 || stream.readUnsignedShort() != (CHANNEL << 8)) {
            throw new IOException("电脑返回了无效控制帧");
        }
        byte[] bytes = new byte[size - 2];
        stream.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
