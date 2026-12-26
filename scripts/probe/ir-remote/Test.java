package org.deskbaton.irprobe;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.deskbaton.irprobe.Remote.Key.*;

public class Test {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void verify(Remote r, Remote.Key key, long expected) {
        int[] p = r.pattern(key);
        check(p.length == 67 && p[0] == 9000 && p[1] == 4500 && p[66] == 562 && Nec.HZ == 38000);
        long result = 0;
        for (int i = 2; i < 66; i += 2) {
            check(p[i] == 562 && (p[i+1] == 562 || p[i+1] == 1687));
            result = (result << 1) + (p[i+1] > 1000 ? 1 : 0);
        }
        check(result == expected);
        System.out.printf("%s %08X OK%n", key, result);
    }

    public static void main(String[] args) throws Exception {
        Remote r;
        try (FileInputStream file = new FileInputStream("assets/edifier.properties")) {
            r = new Remote(file);
        }
        verify(r, LINE1, 0x08E7B04FL);
        verify(r, LINE2, 0x08E7A857L);
        verify(r, BLUETOOTH, 0x08E73AC5L);
        verify(r, DOWN, 0x08E7E21DL);
        verify(r, MUTE, 0x08E7827DL);
        verify(r, UP, 0x08E7609FL);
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
