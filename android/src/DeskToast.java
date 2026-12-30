package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static android.view.accessibility.AccessibilityManager.FLAG_CONTENT_ICONS;
import static android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT;

import android.graphics.Rect;
import android.text.Layout;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

final class DeskToast {
    private final DeskView host;
    private final LinearLayout row;
    private final PopupWindow window;
    private final ImageView icon;
    private final TextView title, detail;
    private final Runnable hide = this::dismiss;
    private Feedback.Kind kind;

    DeskToast(DeskView host) {
        this.host = host;
        row = host.row();
        boolean compact = host.getResources().getConfiguration().screenHeightDp < 800;
        int vertical = host.dp(compact ? 7 : 10);
        row.setPadding(host.dp(14), vertical, host.dp(18), vertical);
        icon = host.icon(R.drawable.guide, 32, host.accent);
        host.pad(icon, 6, 6);
        row.addView(icon);
        host.spacer(row, 11);
        LinearLayout body = host.box(false);
        body.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        title = host.label("", 15, host.ink, true);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        detail = host.label("", 14, host.sub, false);
        int available = host.dp(host.getResources().getConfiguration().screenWidthDp - 2 * 10);
        int maxWidth = Math.min(host.dp(300), available - row.getPaddingLeft() - row.getPaddingRight()
            - icon.getLayoutParams().width - host.dp(11));
        for (TextView text : new TextView[] {title, detail}) {
            text.setMaxWidth(Math.max(host.dp(80), maxWidth));
            text.setLineSpacing(host.dp(2), 1);
            text.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
        }
        body.addView(title, WRAP_CONTENT, WRAP_CONTENT);
        LinearLayout.LayoutParams below = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        below.topMargin = host.dp(compact ? 2 : 4);
        body.addView(detail, below);
        detail.setVisibility(View.GONE);
        row.addView(body);
        window = new PopupWindow(row, WRAP_CONTENT, WRAP_CONTENT, false);
        window.setTouchable(false);
        window.setIsLaidOutInScreen(true);
        window.setIsClippedToScreen(true);
        window.setAnimationStyle(android.R.style.Animation_Toast);
        window.setBackgroundDrawable(host.shape(host.dark ? host.slot : host.card, 18,
            host.dark ? 0xff45464f : host.line));
        window.setElevation(host.dp(4));
    }

    void show(Feedback message) {
        host.removeCallbacks(hide);
        if (kind != message.kind) {
            kind = message.kind;
            boolean error = kind == Feedback.Kind.ERROR;
            boolean done = kind == Feedback.Kind.SUCCESS;
            icon.setImageResource(error ? R.drawable.alert : done ? R.drawable.tick : R.drawable.guide);
            icon.setColorFilter(error ? host.red : done ? DeskView.ON : host.accent);
            int tint = error ? (host.dark ? 0xff41252a : 0xffffe7e8) : done ? DeskView.ORANGE : host.tint;
            icon.setBackground(host.shape(tint, 16, 0));
        }
        if (!message.title.contentEquals(title.getText()))
            title.setText(message.title);
        if (!message.detail.contentEquals(detail.getText())) {
            detail.setText(message.detail);
            detail.setVisibility(message.detail.isEmpty() ? View.GONE : View.VISIBLE);
            row.setMinimumWidth(!message.detail.isEmpty() && host.getWidth() < host.dp(390)
                ? host.getWidth() - host.dp(20) : 0);
        }
        if (!window.isShowing())
            open();
        AccessibilityManager accessibility = host.getContext().getSystemService(AccessibilityManager.class);
        host.postDelayed(hide, accessibility.getRecommendedTimeoutMillis(
            message.duration(), FLAG_CONTENT_TEXT | FLAG_CONTENT_ICONS));
    }

    private void open() {
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        if (host instanceof Panel && ((Panel)host).spaceBelowControls() >= row.getMeasuredHeight() + host.dp(32)) {
            window.showAtLocation(host, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, host.dp(22));
        } else {
            Rect visible = new Rect();
            host.getWindowVisibleDisplayFrame(visible);
            window.showAtLocation(host, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, visible.top + host.dp(6));
        }
    }

    void dismiss() {
        host.removeCallbacks(hide);
        window.dismiss();
    }
}
