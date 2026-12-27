package org.deskbaton.irprobe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Locale;

final class Trial {
    static final int ARM_MS = 500, EXPIRE_MS = 15_000;

    enum Key {
        PREVIOUS("上一曲"), PLAY_PAUSE("播放 / 暂停"), NEXT("下一曲"),
        SOUND_A("音效 A"), SOUND_B("音效 B"),
        POWER_A("待机 / 唤醒 A"), POWER_B("待机 / 唤醒 B");

        final String label;

        Key(String label) {
            this.label = label;
        }

        boolean power() {
            return this == POWER_A || this == POWER_B;
        }
    }

    static final class Choice {
        final Key key;
        private final long session;
        private final long start;

        private Choice(Key key, long session, long start) {
            this.key = key;
            this.session = session;
            this.start = start;
        }
    }

    private final EnumMap<Key, Integer> codes = new EnumMap<>(Key.class);
    private final Remote remote;
    private Choice pending;

    Trial(Remote remote, InputStream source) throws IOException {
        this.remote = remote;
        BufferedReader reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.US_ASCII));
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) continue;
            if (!line.matches("[A-Z_]+=[0-9a-fA-F]{2}")) throw new IOException("候选按键配置无效");
            int split = line.indexOf('=');
            Key key;
            try {
                key = Key.valueOf(line.substring(0, split));
            } catch (IllegalArgumentException e) {
                throw new IOException("无法识别的候选按键", e);
            }
            int code = Integer.parseInt(line.substring(split + 1), 16);
            if (codes.containsKey(key) || codes.containsValue(code) || remote.uses(code))
                throw new IOException("候选按键配置重复");
            codes.put(key, code);
        }
        if (codes.size() != Key.values().length) throw new IOException("候选按键配置不完整");
    }

    int[] pattern(Key key) {
        return Nec.pattern(codes.get(key));
    }

    String code(Key key) {
        return String.format(Locale.ROOT, "%02X", codes.get(key));
    }

    Choice choose(Key key, long now) {
        long session = remote.foregroundSession();
        pending = session < 0 ? null : new Choice(key, session, now);
        return pending;
    }

    void cancel() {
        pending = null;
    }

    long confirm(Choice choice, long now) {
        if (choice == null || pending != choice) return -1;
        pending = null;
        long age = now - choice.start;
        if (age < ARM_MS || age >= EXPIRE_MS) return -1;
        return remote.reserve(choice.session, now, choice.key.power() ? 3000 : 1000);
    }
}
