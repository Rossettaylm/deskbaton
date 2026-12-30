package org.deskbaton.irprobe

import org.json.JSONException
import org.json.JSONObject

internal class Computer(
    val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val platform: String,
) {
    fun label(): String = if (platform == "macos") "Mac" else "Windows"

    fun defaultKey(): Remote.Key = if (platform == "macos") Remote.Key.BLUETOOTH else Remote.Key.LINE1

    fun encode(): String = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("ip", address)
        .put("port", port)
        .put("platform", platform)
        .toString()

    companion object {
        fun decode(text: String?): Computer? {
            if (text == null) return null
            return try {
                val data = JSONObject(text)
                val platform = data.getString("platform")
                val id = data.getString("id")
                val ip = data.getString("ip")
                val port = data.getInt("port")
                if (!Wire.validHash(id) || !Wire.local(ip) || port !in 1..65535 ||
                    (platform != "macos" && platform != "windows")
                ) return null
                Computer(id, data.getString("name"), ip, port, platform)
            } catch (_: JSONException) {
                null
            }
        }
    }
}
