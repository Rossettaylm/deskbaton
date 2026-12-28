package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static org.deskbaton.irprobe.Remote.Key.*;

import android.content.Context;
import android.content.res.Configuration;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

final class Panel extends DeskView {
    interface Actions {
        void devices();
        void scene(String platform);
        void power(String platform);
        void sync();
        void press(Remote.Key key);
    }

    private final boolean tall;
    private final Actions actions;
    private final String irError;
    private final LinearLayout content;
    private final TextView macMeta, winMeta, monitor, receipt, route, notice, syncText;
    private final ImageView macMark, winMark;
    private final LinearLayout mac, win, sync, game;
    private final TextView gameMeta;
    private final PowerButton macPower, winPower;
    private final ImageView syncIcon;
    private final FrameLayout devices;
    private final StereoView stereo;
    private TextView menuStatus;
    private String deviceStatus = "";
    private int statusColor;
    private final Runnable clearReceipt = this::resetFeedback;
    private final View lamp;
    private String lastRender = "";

    Panel(Context context, String irError, Actions actions) {
        super(context);
        this.irError = irError;
        this.actions = actions;
        Configuration c = getResources().getConfiguration();
        tall = !narrow && c.screenHeightDp >= 800;
        setBackgroundColor(canvas);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        content = box(false);
        int side = dp(Math.max((c.screenWidthDp - 444) / 2, narrow ? 14 : 18));
        content.setPadding(side, dp(14), side, dp(14));
        addView(content, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout head = row();
        head.addView(icon(R.drawable.baton, 32, 0));
        TextView name = label("DeskBaton", narrow ? 18 : 20, ink, true);
        name.setLetterSpacing(-.035f);
        name.setPadding(dp(8), 0, 0, 0);
        head.addView(name, stretch());
        devices = new FrameLayout(context);
        devices.setBackground(surface(card, 24, line));
        devices.addView(icon(R.drawable.devices, 24, ink),
            new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        lamp = new View(context);
        FrameLayout.LayoutParams dot = new FrameLayout.LayoutParams(dp(10), dp(10), Gravity.END | Gravity.TOP);
        dot.setMargins(0, dp(3), dp(3), 0);
        devices.addView(lamp, dot);
        devices.setOnClickListener(v -> actions.devices());
        head.addView(devices, new LinearLayout.LayoutParams(dp(48), dp(48)));
        append(content, head, 0);

        space(.4f);
        LinearLayout title = row();
        title.addView(label("桌面场景", 16, ink, true), stretch());
        monitor = label("", 12, sub, false);
        title.addView(monitor);
        append(content, title, 14);
        LinearLayout cards = row();
        macMark = icon(R.drawable.tick, 18, accent);
        winMark = icon(R.drawable.tick, 18, accent);
        macMeta = label("", 12, sub, false);
        winMeta = label("", 12, sub, false);
        mac = sceneCard(R.drawable.mac, ink, "Mac 工作", macMark, macMeta, "macos");
        win = sceneCard(R.drawable.win, blue, "Windows", winMark, winMeta, "windows");
        cards.addView(mac, stretch());
        spacer(cards, 10);
        cards.addView(win, stretch());
        append(content, cards, 10);
        LinearLayout power = row();
        int powerWidth = (dp(c.screenWidthDp) - side * 2 - dp(10)) / 2;
        macPower = new PowerButton("macos", powerWidth);
        winPower = new PowerButton("windows", powerWidth);
        power.addView(macPower.button, stretch());
        spacer(power, 10);
        power.addView(winPower.button, stretch());
        append(content, power, 6);
        game = row();
        game.setMinimumHeight(dp(tall ? 68 : 58));
        pad(game, narrow ? 11 : 15, 9);
        game.setBackground(surface(card, 16, line));
        game.addView(icon(R.drawable.switch_logo, 22, red));
        TextView play = label("玩 Switch", narrow ? 13 : 15, ink, true);
        play.setPadding(dp(9), 0, 0, 0);
        game.addView(play, stretch());
        gameMeta = label("", narrow ? 11 : 12, sub, false);
        game.addView(gameMeta);
        spacer(game, 5);
        game.addView(icon(R.drawable.arrow, 14, sub));
        game.setOnClickListener(v -> actions.scene("game"));
        append(content, game, 10);

        notice = label("", 13, accent, false);
        pad(notice, 12, 9);
        notice.setBackground(shape(tint, 10, 0));
        notice.setVisibility(GONE);
        notice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        append(content, notice, 9);

        space(.42f);
        LinearLayout deck = box(false);
        deck.setBackground(shape(card, 19, line));
        int padding = narrow ? 11 : tall ? 18 : 14;
        pad(deck, padding, padding);
        append(content, deck, 16);
        LinearLayout deckHead = row();
        LinearLayout caption = box(false);
        caption.addView(label("漫步者 R1700BT+", narrow ? 14 : 15, ink, true));
        LinearLayout target = row();
        target.addView(icon(R.drawable.signal, 14, sub));
        spacer(target, 4);
        route = label("离线红外遥控", narrow ? 11 : 12, sub, false);
        target.addView(route);
        append(caption, target, 3);
        deckHead.addView(caption, stretch());
        sync = row();
        sync.setMinimumHeight(dp(48));
        syncIcon = icon(R.drawable.sync, 16, ink);
        LinearLayout syncBody = row();
        pad(syncBody, narrow ? 7 : 11, 9);
        syncBody.addView(syncIcon);
        spacer(syncBody, 4);
        syncText = label("同步音箱", narrow ? 12 : 13, ink, true);
        syncBody.addView(syncText);
        sync.addView(syncBody);
        sync.setOnClickListener(v -> actions.sync());
        deckHead.addView(sync);
        append(deck, deckHead, 0);
        FrameLayout picture = new FrameLayout(context);
        stereo = new StereoView(context, true);
        picture.addView(stereo, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        receipt = label("", narrow ? 11 : 12, sub, false);
        resetFeedback();
        receipt.setGravity(Gravity.CENTER);
        receipt.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        receipt.setTranslationY(dp(17));
        picture.addView(receipt, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
        int height = Math.max(86, Math.min(146, c.screenHeightDp / 7));
        deck.addView(picture, new LinearLayout.LayoutParams(MATCH_PARENT, dp(height)));

        if (irError == null) {
            LinearLayout sources = row();
            source(sources, LINE1, R.drawable.win, blue);
            source(sources, LINE2, R.drawable.switch_logo, red);
            source(sources, BLUETOOTH, R.drawable.mac, ink);
            append(deck, sources, 8);
            LinearLayout volume = row();
            volume.setBackground(shape(slot, 32, 0));
            pad(volume, 4, 4);
            step(volume, DOWN, R.drawable.minus, "降低音箱音量");
            step(volume, MUTE, R.drawable.mute, "音箱静音或恢复");
            step(volume, UP, R.drawable.plus, "提高音箱音量");
            append(deck, volume, tall ? 16 : 11);
        } else {
            append(deck, label(irError + "，请用原遥控器选源和调音量。", 13, sub, false), 6);
        }
        space(.48f);
    }

    void render(String holder, String macInfo, String winInfo, boolean enableMac, boolean enableWin,
        boolean canGame, String gameInfo, String badge, String target, boolean canSync, String message) {
        String stamp = holder + "|" + macInfo + "|" + winInfo + "|" + enableMac + "|" + enableWin + "|"
            + canGame + "|" + gameInfo + "|" + badge + "|" + target + "|" + canSync + "|" + message;
        if (stamp.equals(lastRender))
            return;
        lastRender = stamp;
        boolean ready = "联动就绪".equals(badge),
                wait = "音箱待同步".equals(badge) || "等待画面".equals(badge) || "正在唤醒".equals(badge)
            || "正在交棒".equals(badge);
        deviceStatus = badge;
        statusColor = ready ? green : wait ? accent : sub;
        if (menuStatus != null) {
            menuStatus.setText(badge);
            menuStatus.setTextColor(statusColor);
        }
        devices.setContentDescription("设备与联动，" + badge);
        lamp.setVisibility(ready || wait ? VISIBLE : INVISIBLE);
        lamp.setBackground(shape(ready ? (dark ? 0xff67c996 : 0xff36976c) : ORANGE, 6, card));
        boolean onMac = "macos".equals(holder), onWin = "windows".equals(holder);
        monitor.setText(onMac ? "P275MV · USB-C" : onWin ? "P275MV · DP" : "");
        showCard(mac, macMark, macMeta, onMac, enableMac, macInfo, "Mac 工作");
        showCard(win, winMark, winMeta, onWin, enableWin, winInfo, "Windows");
        game.setEnabled(canGame);
        game.setAlpha(canGame ? 1 : .62f);
        gameMeta.setText(gameInfo);
        game.setContentDescription("玩 Switch，" + gameInfo);
        route.setText(target);
        sync.setEnabled(canSync);
        sync.setAlpha(canSync ? 1 : .48f);
        sync.setContentDescription("同步音箱，" + target);
        syncText.setTextColor(wait ? ON : ink);
        syncIcon.setColorFilter(wait ? ON : ink);
        sync.getChildAt(0).setBackground(shape(wait ? ORANGE : card, 11, wait ? ORANGE : line));
        notice.setText(message);
        notice.setVisibility(message.isEmpty() ? GONE : VISIBLE);
    }

    private final class PowerButton {
        final LinearLayout button = row();
        final TextView info = label("", narrow ? 11 : 12, sub, false);
        final TextView action = label("", narrow ? 12 : 13, accent, true);
        final View dot = new View(getContext());
        String last = "";

        PowerButton(String platform, int width) {
            button.setMinimumHeight(dp(48));
            button.setBackground(surface(card, 14, line));
            int inset = narrow ? 8 : 12;
            pad(button, inset, 6);
            button.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
            spacer(button, 6);
            float needed = info.getPaint().measureText("已锁屏 100%")
                + action.getPaint().measureText(Scenes.SleepState.PROTECTED.label) + dp(2 * inset + 16);
            if (width < needed) {
                LinearLayout text = box(false);
                append(text, info, 0);
                append(text, action, 3);
                button.addView(text, stretch());
            } else {
                button.addView(info, stretch());
                spacer(button, 3);
                button.addView(action);
            }
            button.setOnClickListener(v -> actions.power(platform));
        }

        void show(String name, String status, String label, boolean online, boolean enabled) {
            String stamp = name + "|" + status + "|" + label + "|" + online + "|" + enabled;
            if (last.equals(stamp))
                return;
            last = stamp;
            button.setVisibility(name.isEmpty() ? INVISIBLE : VISIBLE);
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : .6f);
            dot.setBackground(shape(online ? green : sub, 4, 0));
            info.setText(status);
            action.setText(label);
            button.setContentDescription(name + "，" + status + (label.isEmpty() ? "" : "，" + label));
        }
    }

    void power(String platform, String name, String status, String action, boolean online, boolean enabled) {
        PowerButton item = "macos".equals(platform) ? macPower : winPower;
        item.show(name, status, action, online, enabled);
        View row = (View)item.button.getParent();
        row.setVisibility(macPower.button.getVisibility() == VISIBLE
            || winPower.button.getVisibility() == VISIBLE ? VISIBLE : GONE);
    }

    void report(String message, boolean error) {
        receipt.setText(message);
        receipt.setTextColor(error ? red : accent);
        removeCallbacks(clearReceipt);
        if (error)
            stereo.stopPulse();
        else
            stereo.pulse();
        postDelayed(clearReceipt, error ? 3000 : 1500);
    }

    void resetFeedback() {
        removeCallbacks(clearReceipt);
        stereo.stopPulse();
        receipt.setText(irError == null ? "手机顶部 → 右音箱" : "红外不可用");
        receipt.setTextColor(sub);
    }

    final class DeviceMenu extends DeskDialog {
        private final LinearLayout entries = box(false);
        private final TextView status = label(deviceStatus, 12, statusColor, true);

        DeviceMenu(Runnable close) {
            super(Panel.this.getContext(), Style.SHEET);
            LinearLayout head = row();
            LinearLayout title = box(false);
            TextView heading = label("设备与联动", 20, ink, true);
            heading.setAccessibilityHeading(true);
            append(title, heading, 0);
            menuStatus = status;
            append(title, status, 4);
            head.addView(title, stretch());
            head.addView(closeButton(close));
            append(body, head, 0);
            append(body, entries, 0);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (menuStatus == status)
                menuStatus = null;
        }

        void clear() {
            entries.removeAllViews();
        }

        LinearLayout group(String name) {
            return group(entries, name);
        }
    }

    private void showCard(LinearLayout button, ImageView mark, TextView meta, boolean selected,
        boolean enabled, String detail, String name) {
        button.setEnabled(enabled);
        button.setAlpha(enabled || selected ? 1f : .62f);
        button.setBackground(surface(selected ? tint : card, 16, selected ? ORANGE : line));
        mark.setVisibility(selected ? VISIBLE : INVISIBLE);
        meta.setText(detail);
        button.setContentDescription(name + "，" + detail + (selected ? "，当前电脑" : ""));
    }

    private LinearLayout sceneCard(
        int drawable, int color, String name, ImageView mark, TextView meta, String platform) {
        LinearLayout tile = box(false);
        pad(tile, narrow ? 12 : 16, tall ? 20 : 15);
        LinearLayout first = row();
        first.addView(icon(drawable, tall ? 28 : 24, color));
        first.addView(new Space(getContext()), stretch());
        first.addView(mark);
        append(tile, first, 0);
        TextView title = label(name, tall ? 18 : 16, ink, true);
        title.setMinHeight(dp(tall ? 26 : 23));
        append(tile, title, tall ? 16 : 11);
        meta.setMinHeight(dp(18));
        append(tile, meta, 3);
        tile.setOnClickListener(v -> actions.scene(platform));
        return tile;
    }

    private void source(LinearLayout group, Remote.Key key, int drawable, int color) {
        if (group.getChildCount() > 0)
            spacer(group, narrow ? 5 : 8);
        LinearLayout button = box(false);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(59));
        button.setBackground(surface(slot, 12, 0));
        LinearLayout top = row();
        top.addView(icon(drawable, 14, color));
        spacer(top, 4);
        top.addView(label(key.label, narrow ? 12 : 14, ink, true));
        button.addView(top, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        button.setOnClickListener(v -> actions.press(key));
        button.setContentDescription("只切音箱到" + key.label + "，" + key.device);
        group.addView(button, stretch());
    }

    private void step(LinearLayout group, Remote.Key key, int drawable, String title) {
        boolean mute = key == MUTE;
        ImageView button = icon(drawable, mute ? 25 : 31, ink);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pad(button, 0, mute ? 12 : 8);
        button.setBackground(surface(mute ? card : slot, 26, 0));
        button.setContentDescription(title);
        button.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setOnClickListener(v -> actions.press(key));
        group.addView(button, new LinearLayout.LayoutParams(mute ? dp(50) : 0, dp(50), mute ? 0 : 1));
    }

    private void space(float weight) {
        content.addView(new Space(getContext()), new LinearLayout.LayoutParams(1, 0, weight));
    }
}
