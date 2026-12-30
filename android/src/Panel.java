package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static org.deskbaton.irprobe.Remote.Key.*;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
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

    private final boolean tall, compact;
    private final Actions actions;
    private final String irError;
    private final LinearLayout content;
    private final TextView monitor, receipt, route, notice, syncText;
    final SceneCard mac, win;
    private final SceneCard game;
    private final LinearLayout sync;
    private final ImageView syncIcon;
    private final ObjectAnimator syncRotation;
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
        compact = c.screenWidthDp < 390;
        if (!DeskGlass.ENABLED)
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
        FrameLayout lens = DeskGlass.pane(this, 24);
        devices.addView(lens, MATCH_PARENT, MATCH_PARENT);
        lens.addView(icon(R.drawable.devices, 24, ink),
            new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        devices.setForeground(surface(0, 24, 0));
        lamp = new View(context);
        lamp.setTranslationZ(dp(4));
        FrameLayout.LayoutParams dot = new FrameLayout.LayoutParams(dp(10), dp(10), Gravity.END | Gravity.TOP);
        dot.setMargins(0, dp(3), dp(3), 0);
        devices.addView(lamp, dot);
        devices.setOnClickListener(v -> actions.devices());
        head.addView(devices, new LinearLayout.LayoutParams(dp(48), dp(48)));
        append(content, head, 0);

        space(.12f);
        LinearLayout title = row();
        title.addView(label("桌面场景", 16, ink, true), stretch());
        monitor = label("", 12, sub, false);
        title.addView(monitor);
        append(content, title, 16);
        LinearLayout cards = row();
        cards.setBaselineAligned(false);
        mac = new SceneCard(cards, R.drawable.mac, ink, "Mac", "macos", "USB-C · 蓝牙");
        win = new SceneCard(cards, R.drawable.win, blue, "Windows", "windows", "DP · LINE 1");
        game = new SceneCard(cards, R.drawable.switch_logo, red, "Switch", "game",
            irError == null ? "HDMI 1 · LINE 2" : "仅 HDMI 1");
        append(content, cards, 12);

        notice = label("", 13, accent, false);
        pad(notice, 12, 9);
        notice.setBackground(shape(tint, 10, 0));
        notice.setVisibility(GONE);
        notice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        append(content, notice, 9);

        space(.22f);
        LinearLayout deck = box(false);
        FrameLayout speaker = DeskGlass.pane(this, 26);
        int padding = narrow ? 11 : tall ? 18 : 14;
        pad(deck, padding, padding);
        speaker.addView(deck, MATCH_PARENT, WRAP_CONTENT);
        append(content, speaker, 16);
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
        syncRotation = ObjectAnimator.ofFloat(syncIcon, View.ROTATION, 0f, 360f);
        syncRotation.setStartDelay(350);
        syncRotation.setDuration(900);
        syncRotation.setRepeatCount(ObjectAnimator.INFINITE);
        syncRotation.setInterpolator(new LinearInterpolator());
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
            volume.setBackground(DeskGlass.key(this, 32));
            pad(volume, 4, 4);
            step(volume, DOWN, R.drawable.minus, "降低音箱音量");
            step(volume, MUTE, R.drawable.mute, "音箱静音或恢复");
            step(volume, UP, R.drawable.plus, "提高音箱音量");
            append(deck, volume, tall ? 16 : 11);
        } else {
            append(deck, label(irError + "，请用原遥控器操作音箱。", 13, sub, false), 6);
        }
        space(.66f);
    }

    void render(String holder, boolean canGame, String gameInfo, String badge, String target,
        boolean canSync, boolean checking, String message) {
        String stamp = holder + "|" + canGame + "|" + gameInfo + "|" + badge + "|" + target + "|" + canSync
            + "|" + checking + "|" + message;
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
        game.singleAction(canGame, gameInfo, R.drawable.arrow, "切换");
        route.setText(target);
        sync.setEnabled(canSync);
        sync.setAlpha(canSync || checking ? 1 : .48f);
        sync.setContentDescription("同步音箱，" + (checking ? "正在复核当前画面" : target));
        if (!checking)
            stopChecking();
        else if (!syncRotation.isStarted())
            syncRotation.start();
        syncText.setTextColor(wait ? ON : ink);
        syncIcon.setColorFilter(wait ? ON : ink);
        sync.getChildAt(0).setBackground(wait ? shape(ORANGE, 20, 0) : DeskGlass.key(this, 20));
        notice.setText(message);
        notice.setVisibility(message.isEmpty() ? GONE : VISIBLE);
    }

    void stopChecking() {
        syncRotation.cancel();
        syncIcon.setRotation(0f);
    }

    void report(Feedback result) {
        if (result.kind == Feedback.Kind.ERROR) {
            resetFeedback();
            return;
        }
        if (result.kind == Feedback.Kind.RECEIPT) {
            removeCallbacks(clearReceipt);
            receipt.setText(result.title);
            receipt.setTextColor(accent);
            postDelayed(clearReceipt, 1500);
        } else
            resetFeedback();
        stereo.pulse();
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

    final class SceneCard {
        final String platform, path;
        private final String name;
        private final FrameLayout glass = DeskGlass.pane(Panel.this, 22);
        private final LinearLayout tile = box(false), body = box(false), footer = row();
        private final ImageView logo, mark = icon(R.drawable.tick, 16, ON);
        private final ImageView symbol = icon(R.drawable.guide, 16, ink);
        private final TextView title, meta, info, action;
        private final View.OnClickListener sceneClick, powerClick;
        private int actionIcon;

        SceneCard(LinearLayout cards, int drawable, int color, String name, String platform, String path) {
            this.name = name;
            this.platform = platform;
            this.path = path;
            sceneClick = v -> actions.scene(platform);
            powerClick = v -> actions.power(platform);
            LinearLayout.LayoutParams column = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
            if (cards.getChildCount() > 0)
                column.setMarginStart(dp(8));
            cards.addView(glass, column);
            glass.addView(tile, MATCH_PARENT, MATCH_PARENT);
            pad(tile, 1, 1);
            int inset = dp(compact ? 4 : 8);
            body.setPadding(inset, dp(tall ? 16 : 12), inset, dp(12));
            tile.addView(body, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1));
            FrameLayout header = new FrameLayout(getContext());
            int size = tall ? 32 : 28;
            logo = icon(drawable, size, color);
            header.addView(logo, new FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER));
            mark.setBackground(shape(ORANGE, 8, 0));
            pad(mark, 2, 2);
            header.addView(mark, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP | Gravity.END));
            append(body, header, 0);
            title = label(name, compact ? 16 : 18, ink, true);
            title.setGravity(Gravity.CENTER);
            title.setMaxLines(1);
            if (title.getTextSize() > dp(13) + 1)
                title.setAutoSizeTextTypeUniformWithConfiguration(dp(13), Math.round(title.getTextSize()),
                    1, android.util.TypedValue.COMPLEX_UNIT_PX);
            title.setMinHeight(dp(24));
            append(body, title, 12);
            meta = label("", compact ? 11 : 12, sub, false);
            info = label("", compact ? 11 : 12, sub, false);
            for (TextView text : new TextView[] {meta, info}) {
                text.setGravity(Gravity.CENTER);
                text.setMinHeight(dp(18));
                text.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED);
                append(body, text, 4);
            }
            View divider = new View(getContext());
            divider.setBackgroundColor(DeskGlass.ENABLED ? (dark ? 0x30ffffff : 0x281a2038) : line);
            LinearLayout.LayoutParams rule = new LinearLayout.LayoutParams(MATCH_PARENT, dp(1));
            rule.setMargins(dp(10), 0, dp(10), 0);
            tile.addView(divider, rule);
            footer.setGravity(Gravity.CENTER);
            pad(footer, 2, 0);
            footer.addView(symbol);
            action = label("", compact ? 13 : 14, ink, true);
            action.setGravity(Gravity.CENTER);
            action.setMinHeight(dp(48));
            action.setPadding(dp(4), dp(6), 0, dp(6));
            footer.addView(action, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
            append(tile, footer, 0);
        }

        void singleAction(boolean enabled, String status, int icon, String label) {
            show(false, enabled, path, status, sub, label);
            setAction(icon, label, enabled, enabled ? accent : sub);
        }

        void computer(boolean current, boolean enabled, String detail, String status, int tone) {
            show(current, enabled, detail, status, tone, null);
        }

        void power(int icon, String label, boolean enabled) {
            setAction(icon, label, enabled, enabled ? ink : sub);
        }

        private void show(boolean current, boolean enabled, String detail, String status, int tone, String sharedAction) {
            boolean split = sharedAction == null;
            if (tile.getBackground() == null || tile.isSelected() != current || body.isClickable() != split) {
                int fill = current ? (DeskGlass.ENABLED ? (dark ? 0x83853408 : 0x56ffab59) : tint) : 0;
                tile.setSelected(current);
                tile.setBackground(split ? shape(fill, 22, 0) : surface(fill, 22, 0));
                tile.setForeground(current ? shape(0, 22, ORANGE) : null);
                body.setBackground(split ? surface(0, 0, 0) : null);
                footer.setBackground(split ? surface(0, 0, 0) : null);
                setTarget(tile, split ? null : sceneClick);
                setTarget(body, split ? sceneClick : null);
                setTarget(footer, split ? powerClick : null);
                mark.setVisibility(current ? VISIBLE : INVISIBLE);
            }
            View primary = split ? body : tile;
            primary.setEnabled(enabled);
            logo.setAlpha(current || enabled ? 1f : .55f);
            int titleColor = current || enabled ? ink : sub;
            if (title.getCurrentTextColor() != titleColor)
                title.setTextColor(titleColor);
            if (info.getCurrentTextColor() != tone)
                info.setTextColor(tone);
            if (!detail.contentEquals(meta.getText()) || !status.contentEquals(info.getText())
                || primary.getContentDescription() == null) {
                meta.setText(detail);
                info.setText(status);
                primary.setContentDescription(name + "，" + detail + "，" + status
                    + (split ? "" : "，" + sharedAction));
            }
        }

        private void setTarget(View view, View.OnClickListener listener) {
            view.setOnClickListener(listener);
            view.setClickable(listener != null);
            view.setFocusable(listener != null);
            view.setImportantForAccessibility(listener != null ? IMPORTANT_FOR_ACCESSIBILITY_YES
                : view == tile ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (listener == null) {
                view.setEnabled(true);
                view.setContentDescription(null);
            }
        }

        private void setAction(int icon, String label, boolean enabled, int color) {
            if (icon != actionIcon) {
                actionIcon = icon;
                symbol.setImageResource(icon);
            }
            if (action.getCurrentTextColor() != color) {
                symbol.setColorFilter(color);
                action.setTextColor(color);
            }
            footer.setEnabled(enabled);
            footer.setAlpha(enabled ? 1f : .65f);
            if (!label.contentEquals(action.getText())) {
                action.setText(label);
                if (footer.isClickable())
                    footer.setContentDescription(name + "，" + label);
            }
        }
    }

    private void source(LinearLayout group, Remote.Key key, int drawable, int color) {
        if (group.getChildCount() > 0)
            spacer(group, narrow ? 5 : 8);
        LinearLayout button = box(false);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(59));
        button.setBackground(surface(DeskGlass.key(this, 18)));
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
        button.setBackground(mute ? surface(DeskGlass.key(this, 26)) : surface(0, 26, 0));
        button.setContentDescription(title);
        button.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setOnClickListener(v -> actions.press(key));
        group.addView(button, new LinearLayout.LayoutParams(mute ? dp(50) : 0, dp(50), mute ? 0 : 1));
    }

    private void space(float weight) {
        content.addView(new Space(getContext()), new LinearLayout.LayoutParams(1, 0, weight));
    }
}
