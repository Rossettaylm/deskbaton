package org.deskbaton.clipboardprobe

object Policy {
    enum class Change { UNREADABLE, UNTRUSTED, CHANGED, SAME_TIMESTAMP }
    enum class Writer { MATCH, OTHER, UNKNOWN, CHANGED, SKIPPED, UNAVAILABLE }
    enum class Result {
        NO_DESCRIPTION, OUTSIDE_RUN, NOT_PLAIN_TEXT, SENSITIVE, REMOTE_HINT,
        MATCH_UNKNOWN, MISMATCH, DENIED, PAUSED, CHANGED, NO_BODY, SAMPLE_DESCRIPTION, WRONG_WRITER
    }

    class Header(
        val label: CharSequence?,
        val version: Long,
        val plain: Boolean,
        val sensitive: Boolean,
        val remote: Boolean
    )

    fun writer(
        token: String, before: Header?, expected: String,
        source: () -> String?, after: () -> Header?
    ): Writer {
        if (before == null || before.version <= 0 || describe(token, before) != Result.SAMPLE_DESCRIPTION) {
            return Writer.SKIPPED
        }
        val actual = source()
        if (!sameSample(token, before, after())) return Writer.CHANGED
        if (actual.isNullOrEmpty()) return Writer.UNKNOWN
        return if (expected == actual) Writer.MATCH else Writer.OTHER
    }

    fun compare(token: String, before: Header?, now: Header?): Change {
        if (before == null || now == null || before.version <= 0 || now.version <= 0) {
            return Change.UNREADABLE
        }
        if (describe(token, before) != Result.SAMPLE_DESCRIPTION ||
            describe(token, now) != Result.SAMPLE_DESCRIPTION) return Change.UNTRUSTED
        return if (before.version == now.version) Change.SAME_TIMESTAMP else Change.CHANGED
    }

    fun describe(token: String, header: Header?) = when {
        header == null -> Result.NO_DESCRIPTION
        !token.contentEquals(header.label) -> Result.OUTSIDE_RUN
        header.sensitive -> Result.SENSITIVE
        header.remote -> Result.REMOTE_HINT
        !header.plain -> Result.NOT_PLAIN_TEXT
        else -> Result.SAMPLE_DESCRIPTION
    }

    fun inspect(token: String, header: Header?, read: (Header) -> Result): Result {
        val gate = describe(token, header)
        return if (gate == Result.SAMPLE_DESCRIPTION && header != null) read(header) else gate
    }

    fun sameSample(token: String, before: Header?, now: Header?) =
        compare(token, before, now) == Change.SAME_TIMESTAMP
}
