package org.deskbaton.clipboardprobe;

import java.util.function.Supplier;

final class Policy {
    enum Change { UNREADABLE, UNTRUSTED, CHANGED, SAME_TIMESTAMP }
    enum Writer { MATCH, OTHER, UNKNOWN, CHANGED, SKIPPED, UNAVAILABLE }

    static Writer writer(String token, Header before, String expected,
                         Supplier<String> source, Supplier<Header> after) {
        if (describe(token, before) != Result.SAMPLE_DESCRIPTION || before.version <= 0) {
            return Writer.SKIPPED;
        }
        String actual = source.get();
        if (!sameSample(token, before, after.get())) return Writer.CHANGED;
        if (actual == null || actual.isEmpty()) return Writer.UNKNOWN;
        return expected.equals(actual) ? Writer.MATCH : Writer.OTHER;
    }

    static Change compare(String token, Header before, Header now) {
        if (before == null || now == null || before.version <= 0 || now.version <= 0) {
            return Change.UNREADABLE;
        }
        if (describe(token, before) != Result.SAMPLE_DESCRIPTION
                || describe(token, now) != Result.SAMPLE_DESCRIPTION) return Change.UNTRUSTED;
        return before.version == now.version ? Change.SAME_TIMESTAMP : Change.CHANGED;
    }

    enum Result {
        NO_DESCRIPTION, OUTSIDE_RUN, NOT_PLAIN_TEXT, SENSITIVE, REMOTE_HINT,
        MATCH_UNKNOWN, MISMATCH, DENIED, PAUSED, CHANGED, NO_BODY, SAMPLE_DESCRIPTION, WRONG_WRITER
    }

    static final class Header {
        final CharSequence label;
        final long version;
        final boolean plain, sensitive, remote;

        Header(CharSequence label, long version, boolean plain, boolean sensitive, boolean remote) {
            this.label = label;
            this.version = version;
            this.plain = plain;
            this.sensitive = sensitive;
            this.remote = remote;
        }
    }

    static Result describe(String token, Header header) {
        if (header == null) return Result.NO_DESCRIPTION;
        if (header.label == null || !token.contentEquals(header.label)) return Result.OUTSIDE_RUN;
        if (header.sensitive) return Result.SENSITIVE;
        if (header.remote) return Result.REMOTE_HINT;
        if (!header.plain) return Result.NOT_PLAIN_TEXT;
        return Result.SAMPLE_DESCRIPTION;
    }

    static Result inspect(String token, Header header, Supplier<Result> read) {
        Result gate = describe(token, header);
        return gate == Result.SAMPLE_DESCRIPTION ? read.get() : gate;
    }

    static boolean sameSample(String token, Header before, Header now) {
        return compare(token, before, now) == Change.SAME_TIMESTAMP;
    }
}
