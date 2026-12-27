package org.deskbaton.irprobe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static org.deskbaton.irprobe.Remote.Key.*;

final class Panel extends ScrollView {
    interface Action {
        void send(Remote.Key key, View button);
        void confirm(Trial.Choice choice, View button);
    }

    private static final int BG = 0xff121315, TEXT = 0xfff2f1ee, SECONDARY = 0xffb0b0b5;
    private static final int ORANGE = 0xffff762d, GREEN = 0xff6ae0a1;
    private static final int ACCENT = 0xffff9a64, ERROR = 0xffff9b92;
    private static final String PICK = "先选一个候选键，再确认发送。请保持低音量。";
    private final Action action;
    private final Trial trial;
    private final int contentWidth;
    private TextView receipt;
    private TextView trialReceipt;
    private LinearLayout confirmation;
    private Button confirm;
    private final Runnable arm = () -> {
        confirm.setEnabled(true);
        confirm.setAlpha(1f);
    };
    private final Runnable expire = this::cancelTrial;

    Panel(Context context, String issue, Trial trial, Action action) {
        super(context);
        this.action = action;
        this.trial = trial;
        setBackgroundColor(BG);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);

        LinearLayout page = box(false);
        int width = getResources().getConfiguration().screenWidthDp;
        int height = getResources().getConfiguration().screenHeightDp;
        int side = dp(Math.max((width - 440) / 2, width < 360 ? 16 : 22));
        contentWidth = dp(width) - 2 * side;
        boolean compact = height < 730;
        page.setPadding(side, dp(compact ? 12 : 20), side, dp(20));
        addView(page, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout head = box(true);
        head.setGravity(Gravity.CENTER_VERTICAL);
        append(page, head, 0);
        head.addView(icon(R.drawable.icon, 33));
        TextView brand = label("DeskBaton", 19, TEXT, true);
        brand.setPadding(dp(8), 0, 0, 0);
        head.addView(brand, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        if (issue == null) head.addView(icon(R.drawable.ir, 16));
        TextView status = label(issue == null ? "红外就绪" : "红外不可用", 13,
            issue == null ? GREEN : SECONDARY, false);
        status.setPadding(dp(5), 0, 0, 0);
        head.addView(status);

        space(page, 0.6f);
        page.addView(new StereoView(context), new LinearLayout.LayoutParams(MATCH_PARENT,
            dp(compact ? 132 : Math.min(206, width / 2))));
        TextView name = label("漫步者 R1700BT+", 23, TEXT, true);
        name.setGravity(Gravity.CENTER);
        append(page, name, 1);
        receipt = label(issue == null ? "将手机顶部对准主音箱" : issue, 14, SECONDARY, false);
        receipt.setGravity(Gravity.CENTER);
        receipt.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        append(page, receipt, 6);

        if (issue == null) {
            space(page, 1);
            append(page, label("音箱输入", 17, TEXT, true), compact ? 16 : 22);
            LinearLayout sources = box(true);
            append(page, sources, 11);
            key(sources, LINE1, R.drawable.monitor, false);
            key(sources, LINE2, R.drawable.game, false);
            key(sources, BLUETOOTH, R.drawable.bt, false);

            space(page, 0.4f);
            append(page, label("音箱音量", 17, TEXT, true), compact ? 18 : 24);
            LinearLayout volume = box(true);
            append(page, volume, 11);
            key(volume, DOWN, R.drawable.minus, true);
            key(volume, MUTE, R.drawable.silent, false);
            key(volume, UP, R.drawable.plus, true);
            TextView hint = label("只发红外，音箱状态请听声音或看指示灯", 13, SECONDARY, false);
            hint.setGravity(Gravity.CENTER);
            append(page, hint, 16);
        } else {
            TextView help = label("请用原遥控器切换 LINE 1、LINE 2 或蓝牙，\n用音量加减键和静音键调节声音。", 15, TEXT, false);
            help.setGravity(Gravity.CENTER);
            append(page, help, 28);
        }
        if (trial != null) {
            trials(page, issue == null);
        } else {
            append(page, label("候选按键配置不可用", 14, SECONDARY, false), 20);
        }
        space(page, 0.5f);
    }

    void report(String message, boolean error, boolean candidate) {
        if (candidate && confirmation.getVisibility() == VISIBLE) return;
        TextView target = candidate ? trialReceipt : receipt;
        target.setText(message);
        target.setTextColor(error ? ERROR : ACCENT);
        target.setAlpha(0.55f);
        target.animate().alpha(1).setDuration(140).start();
    }

    private void trials(LinearLayout page, boolean ready) {
        Button toggle = control("试用 RC12B 按键", ACCENT);
        append(page, toggle, 18);
        LinearLayout body = box(false);
        body.setVisibility(GONE);
        append(page, body, 0);
        toggle.setOnClickListener(view -> {
            cancelTrial();
            boolean opening = body.getVisibility() == GONE;
            body.setVisibility(opening ? VISIBLE : GONE);
            toggle.setText(opening ? "收起 RC12B 按键" : "试用 RC12B 按键");
            if (opening) post(() -> smoothScrollTo(0, toggle.getTop()));
        });
        append(body, label(ready ? "以下按键均待验证，手机顶部对准主音箱。"
            : "仅供查看 · 此设备无法发射红外", 14, ACCENT, false), 14);
        group(body, ready, "蓝牙播放", "让 Mac 连接音箱并播放，手机保持断开。",
            Trial.Key.PREVIOUS, Trial.Key.PLAY_PAUSE, Trial.Key.NEXT);
        group(body, ready, "音效对照", "用同一片段对照原遥控器的音乐和电影模式。",
            Trial.Key.SOUND_A, Trial.Key.SOUND_B);
        group(body, ready, "待机 / 唤醒", "两份码表有分歧。保持后部电源开启，备好原遥控器。",
            Trial.Key.POWER_A, Trial.Key.POWER_B);
        if (ready) {
            trialReceipt = label(PICK, 14, SECONDARY, false);
            trialReceipt.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            append(body, trialReceipt, 19);
            confirmation = box(true);
            confirmation.setVisibility(GONE);
            append(body, confirmation, 10);
            Button cancel = control("取消", TEXT);
            cancel.setOnClickListener(view -> cancelTrial());
            column(confirmation, cancel);
        }
        append(body, label("高音和低音请用主箱侧面的旋钮调节。", 13, SECONDARY, false), 18);
    }

    private void group(LinearLayout body, boolean ready, String title, String hint, Trial.Key... keys) {
        append(body, label(title, 16, TEXT, true), 20);
        append(body, label(hint, 13, SECONDARY, false), 5);
        TextView[] options = new TextView[keys.length];
        int slotWidth = (contentWidth - dp(10) * (keys.length - 1)) / keys.length;
        boolean stack = false;
        for (int i = 0; i < keys.length; i++) {
            Trial.Key key = keys[i];
            String name = key.label + "\n" + trial.code(key);
            if (ready) {
                Button button = control(name, key.power() ? ACCENT : TEXT);
                button.setContentDescription("选择候选键，" + key.label + "，指令 " + trial.code(key));
                button.setOnClickListener(view -> choose(key));
                options[i] = button;
            } else {
                TextView preview = label(name, 14, TEXT, false);
                preview.setGravity(Gravity.CENTER);
                preview.setMinimumHeight(dp(56));
                preview.setBackground(shape(false));
                options[i] = preview;
            }
            if (options[i].getPaint().measureText(key.label) + dp(16) > slotWidth) stack = true;
        }
        LinearLayout row = box(!stack);
        append(body, row, 10);
        for (int i = 0; i < keys.length; i++) {
            if (stack) {
                options[i].setText(keys[i].label + " · " + trial.code(keys[i]));
                append(row, options[i], i == 0 ? 0 : 8);
            } else {
                column(row, options[i]);
            }
        }
    }

    private void choose(Trial.Key key) {
        cancelTrial();
        Trial.Choice choice = trial.choose(key, SystemClock.elapsedRealtime());
        if (choice == null) return;
        trialReceipt.setText("待发送 · " + key.label + " · " + trial.code(key)
            + (key.power() ? "\n可能中断声音，请先确认音箱当前状态。" : ""));
        trialReceipt.setTextColor(key.power() ? ERROR : TEXT);
        confirmation.setVisibility(VISIBLE);
        // 旧按键上尚未抬起的触摸不能确认新的选择。
        confirm = control("只发一次", ACCENT);
        column(confirmation, confirm);
        confirm.setEnabled(false);
        confirm.setAlpha(0.45f);
        confirm.setOnClickListener(view -> {
            if (view != confirm) return;
            hideConfirmation();
            action.confirm(choice, view);
            trial.cancel();
        });
        postDelayed(arm, Trial.ARM_MS);
        postDelayed(expire, Trial.EXPIRE_MS);
        post(() -> smoothScrollTo(0, getChildAt(0).getHeight()));
    }

    void cancelTrial() {
        if (confirmation == null || confirmation.getVisibility() != VISIBLE) return;
        trial.cancel();
        hideConfirmation();
    }

    private void hideConfirmation() {
        removeCallbacks(arm);
        removeCallbacks(expire);
        confirm.setOnClickListener(null);
        confirmation.removeView(confirm);
        confirm = null;
        confirmation.setVisibility(GONE);
        trialReceipt.setText(PICK);
        trialReceipt.setTextColor(SECONDARY);
    }

    private Button control(String title, int color) {
        Button b = new Button(getContext());
        b.setAllCaps(false);
        b.setText(title);
        b.setTextSize(14);
        b.setTextColor(color);
        b.setBackground(shape(false));
        b.setMinimumHeight(dp(50));
        b.setPadding(dp(6), dp(10), dp(6), dp(10));
        b.setFilterTouchesWhenObscured(true);
        return b;
    }

    private void key(LinearLayout row, Remote.Key key, int image, boolean orange) {
        boolean input = !key.device.isEmpty();
        LinearLayout button = new LinearLayout(getContext()) {
            @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
        };
        button.setOrientation(LinearLayout.VERTICAL);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(input ? 112 : 88));
        button.setPadding(dp(2), dp(10), dp(2), dp(10));
        button.setBackground(shape(orange));
        button.addView(icon(image, orange ? 35 : 25));
        if (input) {
            append(button, centered(key.label, 16, TEXT, true), 8);
            append(button, centered(key.device, 13, SECONDARY, false), 2);
        } else if (key == MUTE) {
            append(button, centered("静音 / 恢复", 13, TEXT, false), 6);
        }
        String description = input ? key.device + "，切换音箱到 " + key.label
            : key == MUTE ? "音箱静音或恢复" : "音箱" + key.label;
        button.setContentDescription(description);
        button.setFocusable(true);
        button.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setOnClickListener(view -> {
            cancelTrial();
            action.send(key, view);
        });
        column(row, button);
    }

    private RippleDrawable shape(boolean orange) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(19));
        shape.setColor(orange ? ORANGE : 0xff202125);
        if (!orange) shape.setStroke(dp(1), 0xff313236);
        return new RippleDrawable(ColorStateList.valueOf(orange ? 0x44000000 : 0x55ff914e), shape, null);
    }

    private void column(LinearLayout row, View button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(10));
        row.addView(button, params);
    }

    private LinearLayout box(boolean horizontal) {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setMotionEventSplittingEnabled(false);
        layout.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        return layout;
    }

    private void append(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private void space(LinearLayout page, float weight) {
        page.addView(new View(getContext()), new LinearLayout.LayoutParams(MATCH_PARENT, 0, weight));
    }

    private ImageView icon(int resource, int size) {
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(resource);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    private TextView centered(String value, int size, int color, boolean bold) {
        TextView t = label(value, size, color, bold);
        t.setGravity(Gravity.CENTER);
        t.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return t;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
