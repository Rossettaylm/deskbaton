package org.deskbaton.irprobe;

import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Properties;

final class Remote {
    enum Key {
        LINE1("LINE 1", "Windows"), LINE2("LINE 2", "Switch"), BLUETOOTH("蓝牙", "Mac"),
        DOWN("音量减", ""), MUTE("静音切换", ""), UP("音量加", "");

        final String label;
        final String device;

        Key(String label, String device) {
            this.label = label;
            this.device = device;
        }
    }

    private final EnumMap<Key, Integer> codes = new EnumMap<>(Key.class);
    private long nextPress;
    private long nextMute;
    private long session;
    private boolean foreground;
    private boolean busy;

    Remote(InputStream source) throws IOException {
        Properties config = new Properties();
        config.load(source);
        for (Key key : Key.values()) {
            String value = config.getProperty(key.name(), "");
            if (!value.matches("[0-9a-fA-F]{2}")) throw new IOException("红外按键配置无效");
            int code = Integer.parseInt(value, 16);
            if (codes.containsValue(code)) throw new IOException("红外按键配置重复");
            codes.put(key, code);
        }
    }

    int[] pattern(Key key) {
        return Nec.pattern(codes.get(key));
    }

    boolean uses(int code) {
        return codes.containsValue(code);
    }

    synchronized void setForeground(boolean active) {
        foreground = active;
        session++;
    }

    synchronized long press(Key key, long now) {
        if (key == Key.MUTE && now < nextMute) return -1;
        long ticket = reserve(session, now, key == Key.UP || key == Key.DOWN ? 165 : 325);
        if (ticket >= 0 && key == Key.MUTE) nextMute = now + 800;
        return ticket;
    }

    synchronized long foregroundSession() {
        return foreground ? session : -1;
    }

    synchronized long reserve(long expectedSession, long now, int interval) {
        if (!current(expectedSession) || busy || now < nextPress) return -1;
        busy = true;
        nextPress = now + interval;
        return session;
    }

    synchronized boolean current(long ticket) {
        return foreground && ticket == session;
    }

    synchronized void finish() {
        busy = false;
    }
}
