package org.deskbaton.speakerble

import java.io.IOException
import java.io.InputStream
import java.util.UUID

class Profile(input: InputStream) {
    val advertisement: UUID
    val service: UUID

    init {
        val reader = input.bufferedReader(Charsets.US_ASCII)
        advertisement = field(reader.readLine(), "advertisement=")
        service = field(reader.readLine(), "service=")
        if (advertisement == service || reader.readLine() != null) {
            throw IOException("蓝牙配置重复或包含多余信息")
        }
    }

    private fun field(line: String?, key: String): UUID {
        if (line == null || !line.startsWith(key)) throw IOException("缺少蓝牙配置")
        val value = line.substring(key.length)
        if (!value.matches(Regex("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))) {
            throw IOException("蓝牙标识格式无效")
        }
        val uuid = UUID.fromString(value)
        if (uuid == UUID(0, 0)) throw IOException("蓝牙标识为空")
        return uuid
    }
}
