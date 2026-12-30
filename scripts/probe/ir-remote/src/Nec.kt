package org.deskbaton.irprobe

object Nec {
    const val HZ = 38_000

    fun pattern(command: Int): IntArray {
        require(command in 0..255)
        val times = IntArray(67)
        times[0] = 9000
        times[1] = 4500
        var i = 2
        for (byte in intArrayOf(0x10, 0xe7, command, command xor 0xff)) {
            for (bit in 0..7) {
                times[i++] = 562
                times[i++] = if (byte and (1 shl bit) == 0) 562 else 1687
            }
        }
        times[i] = 562
        return times
    }
}
