package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static org.deskbaton.irprobe.Remote.Key.*;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;

final class Panel extends ScrollView {
    interface Actions {
        void devices();
        void scene(String platform);
        void sync();
        void press(Remote.Key key);
    }

    private static final int ORANGE = 0xffff8845, ON = 0xff25170c;
    private final boolean dark, narrow;
    private final int ink, sub, line, card, slot, tint, accent, apple, blue, red, green;
    private final Actions actions;
    private final String irError;
    private final LinearLayout content;
    private final TextView macMark, winMark, macMeta, winMeta, monitor, receipt, help, route, notice, status,
        syncText;
    private final LinearLayout mac, win, sync, indicator, game;
    private final TextView gameMeta;
    private final ImageView syncIcon, chevron;
    private final View lamp;
    private String lastRender = "";

    Panel(Context context, String irError, Actions actions) {
        super(context);
        this.irError = irError;
        this.actions = actions;
        Configuration c = getResources().getConfiguration();
        dark = (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        narrow = c.screenWidthDp < 360;
        ink = dark ? 0xfff4f4f6 : 0xff1a1a20;
        sub = dark ? 0xffb2b4be : 0xff656670;
        line = dark ? 0xff34353c : 0xffe0e0e4;
        card = dark ? 0xff212227 : 0xffffffff;
        slot = dark ? 0xff2c2d33 : 0xfff3f3f6;
        tint = dark ? 0xff3d291e : 0xfffff2e6;
        accent = dark ? 0xffffac79 : 0xff9c420b;
        apple = ink;
        blue = dark ? 0xff78bcff : 0xff2973c9;
        red = dark ? 0xffff787f : 0xffcd2e3e;
        green = dark ? 0xff94dfb8 : 0xff176c48;
        setBackgroundColor(dark ? 0xff121317 : 0xfff6f6f7);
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
        LinearLayout open = row();
        open.setMinimumHeight(dp(48));
        indicator = row();
        indicator.setPadding(dp(11), dp(7), dp(9), dp(7));
        lamp = new View(context);
        indicator.addView(lamp, new LinearLayout.LayoutParams(dp(7), dp(7)));
        status = label("独立控制", 12, sub, true);
        status.setPadding(dp(6), 0, dp(4), 0);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        indicator.addView(status);
        chevron = icon(R.drawable.arrow, 13, sub);
        chevron.setRotation(90);
        indicator.addView(chevron);
        open.addView(indicator);
        open.setOnClickListener(v -> actions.devices());
        open.setContentDescription("设备与联动");
        add(head, open);
        append(content, head, 0);

        space(.4f);
        LinearLayout title = row();
        title.addView(label("桌面场景", 16, ink, true), stretch());
        monitor = label("", 12, sub, false);
        title.addView(monitor);
        append(content, title, 14);
        LinearLayout cards = row();
        macMark = mark();
        winMark = mark();
        macMeta = label("", 12, sub, false);
        winMeta = label("", 12, sub, false);
        mac = sceneCard(R.drawable.mac, apple, "Mac 工作", macMark, macMeta, "macos");
        win = sceneCard(R.drawable.win, blue, "Windows", winMark, winMeta, "windows");
        cards.addView(mac, stretch());
        spacer(cards, 10);
        cards.addView(win, stretch());
        append(content, cards, 10);
        game = row();
        game.setMinimumHeight(dp(58));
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

        space(.8f);
        LinearLayout deck = box(false);
        deck.setBackground(shape(card, 19, line));
        int padding = narrow ? 11 : 14;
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
        picture.addView(
            new StereoView(context, true), new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        receipt = label(irError == null ? "对准主音箱" : "红外不可用", narrow ? 11 : 12, sub, false);
        receipt.setGravity(Gravity.CENTER);
        receipt.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        receipt.setTranslationY(dp(17));
        picture.addView(receipt, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
        int height = Math.max(86, Math.min(108, c.screenHeightDp / 8));
        deck.addView(picture, new LinearLayout.LayoutParams(MATCH_PARENT, dp(height)));

        if (irError == null) {
            LinearLayout sources = row();
            source(sources, LINE1, R.drawable.win, blue);
            source(sources, LINE2, R.drawable.switch_logo, red);
            source(sources, BLUETOOTH, R.drawable.mac, apple);
            append(deck, sources, 8);
            LinearLayout volume = row();
            volume.setBackground(shape(slot, 32, 0));
            pad(volume, 4, 4);
            step(volume, DOWN, R.drawable.minus, "降低音箱音量");
            step(volume, MUTE, R.drawable.mute, "音箱静音或恢复");
            step(volume, UP, R.drawable.plus, "提高音箱音量");
            append(deck, volume, 11);
        } else {
            append(deck, label(irError + "，请用原遥控器选源和调音量。", 13, sub, false), 6);
        }
        help = label("", 12, sub, false);
        help.setGravity(Gravity.CENTER);
        help.setLineSpacing(dp(2), 1);
        append(content, help, 14);
        space(.55f);
        TextView manage = label("设备与联动  ›", 13, sub, true);
        manage.setGravity(Gravity.CENTER);
        manage.setMinimumHeight(dp(48));
        manage.setOnClickListener(v -> actions.devices());
        append(content, manage, 5);
    }

    void render(String holder, String macInfo, String winInfo, boolean enableMac, boolean enableWin,
        boolean canGame, String gameInfo, String badge, String target, boolean canSync, String message,
        String footer) {
        String stamp = holder + "|" + macInfo + "|" + winInfo + "|" + enableMac + "|" + enableWin + "|"
            + canGame + "|" + gameInfo + "|" + badge + "|" + target + "|" + canSync + "|" + message + "|"
            + footer;
        if (stamp.equals(lastRender))
            return;
        lastRender = stamp;
        boolean ready = "联动就绪".equals(badge),
                wait = "音箱待同步".equals(badge) || "等待画面".equals(badge) || "正在唤醒".equals(badge)
            || "正在交棒".equals(badge);
        int tone = ready ? green : wait ? accent : sub;
        status.setText(badge);
        status.setTextColor(tone);
        ((View) indicator.getParent()).setContentDescription(badge + "，查看设备与联动");
        chevron.setColorFilter(tone);
        indicator.setBackground(shape(ready ? (dark ? 0xff18362d : 0xffe3f3e9) : wait ? tint : slot, 20, 0));
        lamp.setBackground(shape(ready ? (dark ? 0xff67c996 : 0xff36976c) : wait ? ORANGE : sub, 6, 0));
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
        help.setText(footer);
    }

    void report(String message, boolean error) {
        receipt.setText(message);
        receipt.setTextColor(error ? red : accent);
        receipt.animate().cancel();
        receipt.setAlpha(.5f);
        receipt.animate().alpha(1).setDuration(145).start();
    }

    private void showCard(LinearLayout button, TextView mark, TextView meta, boolean selected,
        boolean enabled, String detail, String name) {
        button.setEnabled(enabled);
        button.setAlpha(enabled || selected ? 1f : .62f);
        button.setBackground(surface(selected ? tint : card, 16, selected ? ORANGE : line));
        mark.setVisibility(selected ? VISIBLE : INVISIBLE);
        meta.setText(detail);
        button.setContentDescription(name + "，" + detail + (selected ? "，当前电脑" : ""));
    }

    private TextView mark() {
        TextView view = label("当前", 12, accent, true);
        ImageView image = icon(R.drawable.tick, 15, accent);
        android.graphics.drawable.Drawable d = image.getDrawable().mutate();
        d.setTint(accent);
        d.setBounds(0, 0, dp(15), dp(15));
        view.setCompoundDrawables(d, null, null, null);
        view.setCompoundDrawablePadding(dp(3));
        return view;
    }

    private LinearLayout sceneCard(
        int drawable, int color, String name, TextView mark, TextView meta, String platform) {
        LinearLayout tile = box(false);
        pad(tile, narrow ? 12 : 16, 15);
        LinearLayout first = row();
        first.addView(icon(drawable, 24, color));
        first.addView(new Space(getContext()), stretch());
        first.addView(mark);
        append(tile, first, 0);
        append(tile, label(name, 16, ink, true), 11);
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
        add(button, top);
        TextView platform = label(key.device, 11, sub, false);
        platform.setGravity(Gravity.CENTER);
        append(button, platform, 3);
        button.setOnClickListener(v -> actions.press(key));
        button.setContentDescription("只切音箱到" + key.label + "，" + key.device);
        group.addView(button, stretch());
    }

    private void step(LinearLayout group, Remote.Key key, int drawable, String title) {
        boolean mute = key == MUTE;
        ImageView button = icon(drawable, mute ? 25 : 31, mute ? ON : ink);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pad(button, 0, mute ? 12 : 8);
        button.setBackground(surface(mute ? ORANGE : slot, 26, 0));
        button.setContentDescription(title);
        button.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setOnClickListener(v -> actions.press(key));
        group.addView(button, new LinearLayout.LayoutParams(mute ? dp(50) : 0, dp(50), mute ? 0 : 1));
    }

    private int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
    private void space(float weight) {
        content.addView(new Space(getContext()), new LinearLayout.LayoutParams(1, 0, weight));
    }
    private void spacer(LinearLayout parent, int width) {
        parent.addView(new Space(getContext()), new LinearLayout.LayoutParams(dp(width), 1));
    }
    private void pad(View v, int x, int y) {
        v.setPadding(dp(x), dp(y), dp(x), dp(y));
    }
    private LinearLayout.LayoutParams stretch() {
        return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
    }
    private LinearLayout row() {
        LinearLayout l = box(true);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private LinearLayout box(boolean horizontal) {
        LinearLayout v = new LinearLayout(getContext()) {
            @Override
            public CharSequence getAccessibilityClassName() {
                return isClickable() ? Button.class.getName() : super.getAccessibilityClassName();
            }
        };
        v.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        return v;
    }
    private void append(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        p.topMargin = dp(top);
        parent.addView(child, p);
    }
    private void add(LinearLayout parent, View child) {
        parent.addView(child, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
    }
    private TextView label(String text, int size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }
    private ImageView icon(int resource, int size, int color) {
        ImageView v = new ImageView(getContext());
        v.setImageResource(resource);
        if (color != 0)
            v.setColorFilter(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        v.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }
    private GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        if (border != 0)
            bg.setStroke(Math.max(1, dp(.9f)), border);
        return bg;
    }
    private RippleDrawable surface(int color, int radius, int border) {
        return new RippleDrawable(ColorStateList.valueOf(0x2dff914f), shape(color, radius, border), null);
    }
}
