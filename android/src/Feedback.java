package org.deskbaton.irprobe;

final class Feedback {
    enum Kind { INFO, SUCCESS, ERROR, RECEIPT }

    final Kind kind;
    final String title, detail;

    private Feedback(Kind kind, String title, String detail) {
        this.kind = kind;
        this.title = title;
        this.detail = detail;
    }

    static Feedback info(String title) {
        return info(title, "");
    }

    static Feedback info(String title, String detail) {
        return new Feedback(Kind.INFO, title, detail);
    }

    static Feedback success(String title) {
        return new Feedback(Kind.SUCCESS, title, "");
    }

    static Feedback error(String title, String detail) {
        return new Feedback(Kind.ERROR, title, detail);
    }

    static String sceneNotice(String command) {
        switch (command) {
            case "sleep": return "正在请求电脑睡眠…";
            case "game": return "正在请求 HDMI 1…";
            case "check": return "";
            default: return "正在请求交棒…";
        }
    }

    static Feedback sleepBlocked(String computer, Scenes.SleepState state) {
        if (state == Scenes.SleepState.READY)
            return error(computer + " 未受理睡眠请求", state.hint);
        return info(computer + " · " + state.label, state.hint);
    }

    static Feedback infrared(Remote.Key key, boolean sent, String scene) {
        if ("game".equals(scene))
            return sent ? info("已请求 HDMI 1，已发送 LINE 2", "请确认画面和声音")
                        : error("已请求 HDMI 1，红外发送失败", "可单独点 LINE 2 重试");
        if (!scene.isEmpty())
            return sent ? success(key.device + " 已接管，已发送 " + key.label)
                        : error(key.device + " 已接管，红外发送失败", "可点「同步音箱」重试");
        if (!sent)
            return error("红外发送失败 · " + key.label, "请重试");
        // 音量和静音的连续按键回执留在声纹下方。
        return new Feedback(key.device.isEmpty() ? Kind.RECEIPT : Kind.SUCCESS, "已发送 · " + key.label, "");
    }

    int duration() {
        return !detail.isEmpty() || title.length() > 18 ? 5500 : 2500;
    }
}
