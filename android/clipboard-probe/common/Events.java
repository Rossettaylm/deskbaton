package org.deskbaton.clipboardprobe;

import java.util.ArrayList;
import java.util.List;

final class Events {
    private static final class Event {
        final long at;
        final boolean focused;
        final Policy.Result result;
        final Policy.Writer writer;

        Event(long at, boolean focused, Policy.Result result, Policy.Writer writer) {
            this.at = at;
            this.focused = focused;
            this.result = result;
            this.writer = writer;
        }
    }

    private final List<Event> events = new ArrayList<>();

    synchronized void add(long at, boolean focused, Policy.Result result, Policy.Writer writer) {
        events.add(new Event(at, focused, result, writer));
    }

    synchronized String report(long started, boolean focused) {
        int count = 0;
        long first = -1, match = -1, verified = -1;
        String result = "NONE";
        for (Event event : events) {
            if (event.at < started || event.focused != focused) continue;
            if (count++ == 0) {
                first = event.at - started;
                result = event.result.name();
            }
            if (event.result == Policy.Result.MATCH_UNKNOWN) {
                if (match < 0) match = event.at - started;
                if (verified < 0 && event.writer == Policy.Writer.MATCH) verified = event.at - started;
            }
        }
        return "callbacks=" + count + " first_ms=" + first + " first=" + result + " match_ms=" + match
                + " verified_ms=" + verified;
    }
}
