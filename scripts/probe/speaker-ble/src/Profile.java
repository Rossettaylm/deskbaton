package org.deskbaton.speakerble;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

final class Profile {
    final UUID advertisement;
    final UUID service;

    Profile(InputStream input) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.US_ASCII));
        advertisement = field(reader.readLine(), "advertisement=");
        service = field(reader.readLine(), "service=");
        if (advertisement.equals(service) || reader.readLine() != null)
            throw new IOException("蓝牙配置重复或包含多余信息");
    }

    private static UUID field(String line, String key) throws IOException {
        if (line == null || !line.startsWith(key)) throw new IOException("缺少蓝牙配置");
        String value = line.substring(key.length());
        if (!value.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IOException("蓝牙标识格式无效");
        UUID uuid = UUID.fromString(value);
        if (uuid.equals(new UUID(0, 0))) throw new IOException("蓝牙标识为空");
        return uuid;
    }
}
