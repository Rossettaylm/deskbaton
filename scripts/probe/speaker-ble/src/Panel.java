package org.deskbaton.speakerble;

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

final class Panel extends ScrollView {
    private static final int BG = 0xff121315, SURFACE = 0xff202125;
    private static final int TEXT = 0xfff2f1ee, SUB = 0xffb7b7bc, ORANGE = 0xffff762d;
    private final Runnable primary, cancel;
    private final TextView[] steps = new TextView[3];
    private final TextView title, detail;
    private final LinearLayout actions;
    private long nextTap;

    Panel(Context context, Runnable primary, Runnable cancel) {
        super(context);
        this.primary = primary;
        this.cancel = cancel;
        setBackgroundColor(BG);
        setFillViewport(true);
        setMotionEventSplittingEnabled(false);
        LinearLayout page = column();
        int side = dp(getResources().getConfiguration().screenWidthDp < 360 ? 16 : 22);
        page.setPadding(side, dp(20), side, dp(24));
        addView(page, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        add(page, head, 0);
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.icon);
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        head.addView(icon, dp(34), dp(34));
        TextView name = text("交棒 · 蓝牙检查", 19, TEXT, true);
        name.setPadding(dp(10), 0, 0, 0);
        head.addView(name);

        add(page, text("漫步者 R1700BT+", 24, TEXT, true), 32);
        add(page, text("请用 Mac 连接音箱，低音量播放。手机不要连接音箱音频。", 15, SUB, false), 9);
        LinearLayout stage = new LinearLayout(context);
        add(page, stage, 26);
        String[] labels = {"准备", "查找", "核对服务"};
        for (int i = 0; i < steps.length; i++) {
            steps[i] = text(labels[i], 13, SUB, true);
            steps[i].setGravity(Gravity.CENTER);
            steps[i].setPadding(0, dp(7), 0, dp(7));
            stage.addView(steps[i], new LinearLayout.LayoutParams(0, MATCH_PARENT, i == 2 ? 1.4f : 1));
        }

        LinearLayout card = column();
        card.setBackground(round(SURFACE, 20));
        int pad = dp(18);
        card.setPadding(pad, pad, pad, pad);
        add(page, card, 14);
        title = text("", 20, TEXT, true);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        add(card, title, 0);
        detail = text("", 15, SUB, false);
        add(card, detail, 8);
        actions = column();
        add(card, actions, 8);

        add(page, text("请留意 Mac 是否一直有声", 16, TEXT, true), 26);
        add(page, text("这里只检查服务，不发起配对、不调音。若系统询问配对，请取消。", 14, SUB, false), 7);
    }

    void show(Check.Phase phase) {
        actions.removeAllViews();
        String action = "重新查找";
        boolean cancellable = false;
        switch (phase) {
            case UNSUPPORTED:
                status(0, "低功耗蓝牙不可用", "请检查手机是否支持低功耗蓝牙。");
                action = "重新检查";
                break;
            case PERMISSION:
                status(0, "需要附近设备权限", "用于查找音箱和短暂连接。授权后需手动开始查找。");
                action = "申请附近设备权限";
                break;
            case DENIED:
                status(0, "未获得附近设备权限", "可再次申请。若系统不再询问，请在应用权限中允许「附近设备」。");
                action = "重新申请权限";
                break;
            case OFF:
                status(0, "手机蓝牙已关闭", "请在系统设置中打开蓝牙，再回到这里。");
                action = "重新检查";
                break;
            case READY:
                status(1, "可以开始查找", "最多查找 8 秒。找到候选音箱后，由你决定是否短连。");
                action = "查找音箱";
                break;
            case SCANNING:
                status(1, "正在查找音箱", "只查找同款广播，最多 8 秒。不会自动连接。");
                action = null;
                cancellable = true;
                break;
            case NONE:
                status(1, "未找到候选音箱", "这次没收到同款广播，暂时无法判断是否支持。可靠近音箱再试。");
                break;
            case MANY:
                status(1, "找到多个候选", "已停止查找，未连接。请确认附近只有自己的同款音箱后再试。");
                break;
            case SCAN_FAILED:
                status(1, "查找失败", "请检查手机蓝牙和附近设备权限，稍后再试。");
                break;
            case FOUND:
                status(2, "找到一个候选", "请确认附近只有自己的同款音箱。短连可能打断 Mac 播放。候选 30 秒后失效。");
                action = "确认并短连检查";
                cancellable = true;
                break;
            case EXPIRED:
                status(1, "候选已过期", "30 秒内未确认，未发起连接。请重新查找。");
                break;
            case CONNECTING:
                status(2, "正在短暂连接", "连接和核对服务合计最多 10 秒。若出现配对请求，请取消。");
                action = null;
                cancellable = true;
                break;
            case DISCOVERING:
                status(2, "正在核对服务", "只查看服务列表，检查结束后断开。");
                action = null;
                cancellable = true;
                break;
            case MATCH:
                status(2, "目标服务已匹配", "已结束短连。找到了候选服务，尚未验证能否调节高低音。");
                break;
            case MISSING:
                status(2, "服务列表未匹配", "本次列表中没有目标服务，暂时无法判断能否调音。");
                break;
            case INTERRUPTED:
                status(2, "连接提前断开", "未完成服务检查。请先确认 Mac 播放正常。");
                break;
            case TIMEOUT:
                status(2, "检查超时", "10 秒内未完成连接和服务检查，本轮已停止。");
                break;
            case FAILED:
                status(2, "未能完成检查", "连接或核对服务时出错。请检查蓝牙状态，稍后再试。");
                break;
            case CANCELLED:
                status(1, "检查已取消", "本轮已停止。需要时可重新查找。");
                break;
        }
        title.setTextColor(phase == Check.Phase.MATCH ? 0xff6ae0a1
            : phase == Check.Phase.FOUND ? 0xffff9a64 : TEXT);
        if (action != null) button(action, primary, true, phase == Check.Phase.FOUND ? 600 : 0);
        if (cancellable) button("取消", cancel, false, 0);
    }

    private void status(int step, String heading, String note) {
        for (int i = 0; i < steps.length; i++) {
            steps[i].setBackground(i == step ? round(0xff46291c, 12) : null);
            steps[i].setTextColor(i == step ? 0xffffa779 : SUB);
        }
        title.setText(heading);
        detail.setText(note);
    }

    private void button(String label, Runnable callback, boolean main, int delay) {
        Button button = new Button(getContext());
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(16);
        button.setTextColor(main ? BG : TEXT);
        button.setMinimumHeight(dp(54));
        button.setPadding(dp(10), dp(12), dp(10), dp(12));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000),
            round(main ? ORANGE : 0xff36373c, 15), null));
        button.setFilterTouchesWhenObscured(true);
        add(actions, button, 11);
        hold(button, Math.max(delay, nextTap - SystemClock.elapsedRealtime()));
        button.setOnClickListener(view -> {
            long now = SystemClock.elapsedRealtime();
            if (view.getParent() != actions || !view.isEnabled() || !hasWindowFocus() || now < nextTap) return;
            nextTap = now + 450;
            hold(view, 450);
            callback.run();
        });
    }

    private void hold(View button, long delay) {
        if (delay <= 0) return;
        button.setEnabled(false);
        button.setAlpha(0.5f);
        button.postDelayed(() -> {
            if (button.getParent() == actions) {
                button.setEnabled(true);
                button.setAlpha(1f);
            }
        }, delay);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setMotionEventSplittingEnabled(false);
        return layout;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setLineSpacing(dp(2), 1f);
        return view;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
