package org.deskbaton.irprobe;

import org.json.JSONException;
import org.json.JSONObject;

final class Computer {
    final String name, id, address, platform;
    final int port;
    Computer(String id, String name, String address, int port, String platform) {
        this.name = name;
        this.id = id;
        this.address = address;
        this.port = port;
        this.platform = platform;
    }

    String label() {
        return "macos".equals(platform) ? "Mac" : "Windows";
    }
    Remote.Key defaultKey() {
        return "macos".equals(platform) ? Remote.Key.BLUETOOTH : Remote.Key.LINE1;
    }

    String encode() {
        try {
            return new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("ip", address)
                .put("port", port)
                .put("platform", platform)
                .toString();
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
    }

    static Computer decode(String text) {
        try {
            JSONObject data = new JSONObject(text);
            String platform = data.getString("platform"), id = data.getString("id"),
                   ip = data.getString("ip");
            int port = data.getInt("port");
            if (!id.matches("[0-9a-f]{64}") || !Wire.local(ip) || port < 1 || port > 65535
                || !("macos".equals(platform) || "windows".equals(platform)))
                return null;
            return new Computer(id, data.getString("name"), ip, port, platform);
        } catch (JSONException ex) {
            return null;
        }
    }
}
