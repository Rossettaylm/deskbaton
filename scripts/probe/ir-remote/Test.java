package org.deskbaton.irprobe;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.deskbaton.irprobe.Remote.Key.*;

public class Test {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void verify(int[] p, Enum<?> key, long expected) {
        check(p.length == 67 && p[0] == 9000 && p[1] == 4500 && p[66] == 562 && Nec.HZ == 38000);
        long result = 0;
        for (int i = 2; i < 66; i += 2) {
            check(p[i] == 562 && (p[i+1] == 562 || p[i+1] == 1687));
            result = (result << 1) + (p[i+1] > 1000 ? 1 : 0);
        }
        check(result == expected);
        System.out.printf("%s %08X OK%n", key, result);
    }

    private static void candidateCodes(Remote r) throws IOException {
        check(Remote.Key.values().length == 6);
        check(!Files.exists(Paths.get("assets/rc12b.properties")));
        byte[] profile = Files.readAllBytes(Paths.get("probe-assets/rc12b.properties"));
        Trial t = new Trial(r, new ByteArrayInputStream(profile));
        check("00".equals(t.code(Trial.Key.POWER_B)));
        verify(t.pattern(Trial.Key.PREVIOUS), Trial.Key.PREVIOUS, 0x08E722DDL);
        verify(t.pattern(Trial.Key.PLAY_PAUSE), Trial.Key.PLAY_PAUSE, 0x08E7FA05L);
        verify(t.pattern(Trial.Key.NEXT), Trial.Key.NEXT, 0x08E7BA45L);
        verify(t.pattern(Trial.Key.SOUND_A), Trial.Key.SOUND_A, 0x08E758A7L);
        verify(t.pattern(Trial.Key.SOUND_B), Trial.Key.SOUND_B, 0x08E7D827L);
        verify(t.pattern(Trial.Key.POWER_A), Trial.Key.POWER_A, 0x08E7629DL);
        verify(t.pattern(Trial.Key.POWER_B), Trial.Key.POWER_B, 0x08E700FFL);
        String good = new String(profile, StandardCharsets.US_ASCII);
        for (String bad : new String[]{"", good.replace("PREVIOUS=44", ""),
            good.replace("44", "0D"), good.replace("44", "5f"), good.replace("44", "4"),
            good.replace("44", "FF0"), good.replace("44", "zz"), good + "\nOTHER=98",
            good + "\nPREVIOUS=22"}) {
            try {
                new Trial(r, new ByteArrayInputStream(bad.getBytes(StandardCharsets.US_ASCII)));
                throw new AssertionError("接受了无效的候选配置");
            } catch (IOException expected) {}
        }
    }

    private static void singlePress() throws IOException {
        Remote r;
        Trial t;
        try (FileInputStream base = new FileInputStream("assets/edifier.properties");
             FileInputStream extra = new FileInputStream("probe-assets/rc12b.properties")) {
            r = new Remote(base);
            t = new Trial(r, extra);
        }
        check(t.choose(Trial.Key.PREVIOUS, 0) == null);
        r.setForeground(true);
        Trial.Choice early = t.choose(Trial.Key.PREVIOUS, 100);
        check(t.confirm(early, 599) < 0);
        Trial.Choice replaced = t.choose(Trial.Key.NEXT, 600);
        Trial.Choice current = t.choose(Trial.Key.PLAY_PAUSE, 700);
        check(t.confirm(replaced, 1200) < 0);
        long playing = t.confirm(current, 1200);
        check(r.current(playing));
        check(r.press(UP, 2500) < 0);
        r.finish();
        check(t.confirm(current, 2600) < 0);
        Trial.Choice canceled = t.choose(Trial.Key.SOUND_A, 3000);
        t.cancel();
        check(t.confirm(canceled, 3600) < 0);
        Trial.Choice expired = t.choose(Trial.Key.SOUND_B, 4000);
        check(t.confirm(expired, 19000) < 0);
        Trial.Choice old = t.choose(Trial.Key.POWER_A, 20000);
        r.setForeground(false);
        r.setForeground(true);
        check(t.confirm(old, 20900) < 0);

        long line = r.press(LINE1, 22000);
        check(r.current(line));
        Trial.Choice busy = t.choose(Trial.Key.NEXT, 22200);
        check(t.confirm(busy, 22900) < 0);
        r.finish();
        check(t.confirm(busy, 23500) < 0);
        Trial.Choice sound = t.choose(Trial.Key.SOUND_B, 24000);
        check(r.current(t.confirm(sound, 24500)));
        r.finish();
        check(r.press(DOWN, 25499) < 0);
        for (Trial.Key key : new Trial.Key[]{Trial.Key.POWER_A, Trial.Key.POWER_B}) {
            long now = key == Trial.Key.POWER_A ? 25500 : 30500;
            Trial.Choice power = t.choose(key, now);
            long pending = t.confirm(power, now + 500);
            check(r.current(pending));
            r.setForeground(false);
            check(!r.current(pending));
            r.finish();
            r.setForeground(true);
            check(t.confirm(t.choose(Trial.Key.POWER_A, now + 1000), now + 3499) < 0);
            check(r.press(DOWN, now + 3500) >= 0);
            r.finish();
        }
        System.out.println("候选改选、取消、超时、忙时丢弃、单次确认、待机冷却与失焦 OK");
    }

    public static void main(String[] args) throws Exception {
        Remote r;
        try (FileInputStream file = new FileInputStream("assets/edifier.properties")) {
            r = new Remote(file);
        }
        verify(r.pattern(LINE1), LINE1, 0x08E7B04FL);
        verify(r.pattern(LINE2), LINE2, 0x08E7A857L);
        verify(r.pattern(BLUETOOTH), BLUETOOTH, 0x08E73AC5L);
        verify(r.pattern(DOWN), DOWN, 0x08E7E21DL);
        verify(r.pattern(MUTE), MUTE, 0x08E7827DL);
        verify(r.pattern(UP), UP, 0x08E7609FL);
        candidateCodes(r);
        singlePress();
        for (String bad : new String[]{"", "LINE1=0DD", "LINE1=15\nLINE2=15", "LINE1=XY"}) {
            try {
                new Remote(new ByteArrayInputStream(bad.getBytes(StandardCharsets.US_ASCII)));
                throw new AssertionError();
            } catch (IOException expected) {}
        }
        check(r.press(UP, 0) < 0);
        r.setForeground(true);
        long down = r.press(DOWN, 0);
        check(r.current(down) && r.press(UP, 400) < 0);
        r.finish();
        check(r.press(UP, 100) < 0 && r.press(UP, 200) >= 0);
        r.finish();
        long mute = r.press(MUTE, 400);
        check(r.current(mute));
        r.finish();
        check(r.press(MUTE, 950) < 0 && r.press(MUTE, 1400) >= 0);
        r.finish();
        long pending = r.press(LINE1, 2000);
        r.setForeground(false);
        check(!r.current(pending));
        r.finish();
        check(r.press(BLUETOOTH, 3000) < 0);
        r.setForeground(true);
        check(!r.current(pending) && r.press(LINE2, 4000) >= 0);
        System.out.println("配置校验、前台限制、按键间隔、忙时丢弃与旧会话失效 OK");
    }
}
