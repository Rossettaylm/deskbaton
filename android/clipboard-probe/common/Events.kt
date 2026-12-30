package org.deskbaton.clipboardprobe

class Events {
    private class Event(
        val at: Long,
        val focused: Boolean,
        val result: Policy.Result,
        val writer: Policy.Writer
    )

    private val events = mutableListOf<Event>()

    @Synchronized
    fun add(at: Long, focused: Boolean, result: Policy.Result, writer: Policy.Writer) {
        events.add(Event(at, focused, result, writer))
    }

    @Synchronized
    fun report(started: Long, focused: Boolean): String {
        var count = 0
        var first = -1L
        var match = -1L
        var verified = -1L
        var result = "NONE"
        for (event in events) {
            if (event.at < started || event.focused != focused) continue
            if (count++ == 0) {
                first = event.at - started
                result = event.result.name
            }
            if (event.result == Policy.Result.MATCH_UNKNOWN) {
                if (match < 0) match = event.at - started
                if (verified < 0 && event.writer == Policy.Writer.MATCH) verified = event.at - started
            }
        }
        return "callbacks=$count first_ms=$first first=$result match_ms=$match verified_ms=$verified"
    }
}
