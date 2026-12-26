package org.deskbaton.irprobe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
    }

    private static final int BG = 0xff121315, TEXT = 0xfff2f1ee, SECONDARY = 0xffb0b0b5;
    private static final int ORANGE = 0xffff762d, GREEN = 0xff6ae0a1;
    private final Action action;
    private TextView receipt;

    Panel(Context context, String issue, Action action) {
        super(context);
        this.action = action;
        setBackgroundColor(BG);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);

        LinearLayout page = box(false);
        int width = getResources().getConfiguration().screenWidthDp;
        int height = getResources().getConfiguration().screenHeightDp;
        int side = dp(Math.max((width - 440) / 2, width < 360 ? 16 : 22));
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
            TextView hint = label("轻点调节音箱，电脑系统音量保持不变", 13, SECONDARY, false);
            hint.setGravity(Gravity.CENTER);
            append(page, hint, 16);
        } else {
            TextView help = label("请用原遥控器切换 LINE 1、LINE 2 或蓝牙，\n用音量加减键和静音键调节声音。", 15, TEXT, false);
            help.setGravity(Gravity.CENTER);
            append(page, help, 28);
        }
        space(page, 0.5f);
    }

    void report(String message, boolean error) {
        receipt.setText(message);
        receipt.setTextColor(error ? 0xffff9b92 : 0xffff9a64);
        receipt.setAlpha(0.55f);
        receipt.animate().alpha(1).setDuration(140).start();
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
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(19));
        shape.setColor(orange ? ORANGE : 0xff202125);
        if (!orange) shape.setStroke(dp(1), 0xff313236);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(orange ? 0x44000000 : 0x55ff914e), shape, null));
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
        button.setOnClickListener(view -> action.send(key, view));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(10));
        row.addView(button, params);
    }

    private LinearLayout box(boolean horizontal) {
        LinearLayout layout = new LinearLayout(getContext());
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
