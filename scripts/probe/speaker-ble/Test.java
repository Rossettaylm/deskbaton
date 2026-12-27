package org.deskbaton.speakerble;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.deskbaton.speakerble.Check.Phase.*;

public final class Test {
    private static int checks;

    private static void expect(boolean ok) {
        if (!ok) throw new AssertionError("断言失败 " + (checks + 1));
        checks++;
    }

    private static Profile parse(String text) throws IOException {
        return new Profile(new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)));
    }

    private static void profiles() throws IOException {
        String source = new String(Files.readAllBytes(Paths.get("assets/r1700bt.properties")),
                StandardCharsets.US_ASCII);
        Profile p = parse(source);
        expect(p.advertisement.toString().equals("0000c400-0000-1000-8000-00805f9b34fb"));
        expect(p.service.toString().equals("4809c401-1a48-11e9-ab14-d663bd873d93"));
        for (String bad : new String[]{"", "service=" + p.service, source + "\n" + source,
                source.replace("0000c400", "1"), source.replace("4809c401", "zzzzzzzz"),
                source.replace("service=", "address="), source + "\nunknown=12",
                source.replace(p.service.toString(), p.advertisement.toString()),
                source.replace(p.advertisement.toString(), "00000000-0000-0000-0000-000000000000")}) {
            try {
                parse(bad);
                throw new AssertionError("接受了无效配置");
            } catch (IOException expected) {
                checks++;
            }
        }
    }

    private static int find(Check<String> c, long now) {
        int id = c.start(now);
        c.hit(id, "a", now + 1);
        c.hit(id, new String("a"), now + 200);
        c.tick(id, now + 7999);
        expect(c.phase() == SCANNING && c.select(id, now + 7999) == null);
        c.tick(id, now + 8000);
        expect(c.phase() == FOUND && c.active());
        return id;
    }

    public static void main(String[] args) throws Exception {
        profiles();
        Check<String> c = new Check<>();
        for (Check.Phase unavailable : new Check.Phase[]{PERMISSION, DENIED, OFF, UNSUPPORTED}) {
            c.reset(unavailable);
            expect(!c.active() && c.start(0) == -1 && c.select(c.id(), 1) == null);
        }
        c.reset(READY);
        int empty = c.start(0);
        c.hit(empty, "too late", 8000);
        expect(c.phase() == NONE);
        int many = c.start(9000);
        c.hit(many, "a", 9400);
        c.hit(many, "b", 9401);
        expect(c.phase() == MANY && c.select(many, 17500) == null);
        int old = find(c, 18000);
        expect(c.start(26000) == -1);
        expect(c.select(old, 56000) == null && c.phase() == EXPIRED);
        int current = find(c, 57000);
        c.tick(old, 120000);
        c.lost(old, 120000);
        expect(c.select(old, 65001) == null && c.phase() == FOUND);
        expect("a".equals(c.select(current, 65002)) && c.phase() == CONNECTING);
        expect(c.select(current, 65003) == null);
        c.services(current, true, 65100);
        expect(c.phase() == CONNECTING);
        c.connected(current, 74000);
        expect(c.phase() == DISCOVERING && c.deadline() == 75002);
        c.services(current, true, 75002);
        expect(c.phase() == TIMEOUT && !c.active());

        int cancelled = find(c, 80000);
        c.reset(CANCELLED);
        expect(c.select(cancelled, 89000) == null && !c.active());
        int id = c.start(90000);
        c.hit(cancelled, "a", 90050);
        c.failed(cancelled, 90100);
        c.tick(id, 98000);
        expect(c.phase() == NONE);
        c.failed(c.start(99000), 99001);
        expect(c.phase() == SCAN_FAILED);
        int delayedError = c.start(100000);
        c.hit(delayedError, "a", 100001);
        c.failed(delayedError, 108000);
        expect(c.phase() == SCAN_FAILED && c.select(delayedError, 108010) == null);
        int lateSecond = c.start(109000);
        c.hit(lateSecond, "a", 109001);
        c.hit(lateSecond, "b", 117001);
        expect(c.phase() == MANY && c.select(lateSecond, 117010) == null);

        long time = 120000;
        for (Check.Phase terminal : new Check.Phase[]{MATCH, MISSING, INTERRUPTED, FAILED,
                CANCELLED, DENIED, TIMEOUT}) {
            c.reset(READY);
            int run = find(c, time);
            c.select(run, time + 8100);
            c.connected(run, time + 8300);
            if (terminal == MATCH || terminal == MISSING) c.services(run, terminal == MATCH, time + 8301);
            else if (terminal == INTERRUPTED) c.lost(run, time + 8400);
            else if (terminal == FAILED) c.failed(run, time + 8500);
            else if (terminal == TIMEOUT) c.tick(run, time + 18100);
            else c.reset(terminal);
            c.connected(run, time + 19000);
            c.services(run, terminal != MATCH, time + 19500);
            c.lost(run, time + 20000);
            expect(c.phase() == terminal && !c.active());
            time += 21000;
        }
        System.out.println("配置、扫描、唯一候选、本人确认、期限、断开与旧回调 " + checks + " 项通过");
    }
}
