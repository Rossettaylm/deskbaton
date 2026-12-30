package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;

abstract class DeskView extends ScrollView {
    static final int ORANGE = 0xffff8845, ON = 0xff25170c;
    final boolean dark, narrow;
    final int ink, sub, line, card, slot, tint, accent, canvas, blue, red, green;
    private DeskToast toast;

    DeskView(Context context) {
        super(context);
        Configuration c = getResources().getConfiguration();
        dark = (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        narrow = c.screenWidthDp < 360;
        ink = dark ? 0xfff4f4f6 : 0xff1a1a20;
        sub = dark ? 0xffcdd3df : 0xff4c5264;
        line = dark ? 0xff34353c : 0xffe0e0e4;
        card = dark ? 0xff212227 : 0xffffffff;
        slot = dark ? 0xff2c2d33 : 0xfff3f3f6;
        tint = dark ? 0xff3d291e : 0xfffff2e6;
        accent = dark ? 0xffffc38e : 0xff8f3700;
        blue = dark ? 0xff78bcff : 0xff2973c9;
        red = dark ? 0xffff787f : 0xffcd2e3e;
        green = dark ? 0xff9ef1cc : 0xff145f45;
        canvas = dark ? 0xff121317 : 0xfff6f6f7;
    }

    final void showToast(Feedback message) {
        if (toast == null)
            toast = new DeskToast(this);
        toast.show(message);
    }

    final void clearToast() {
        if (toast != null)
            toast.dismiss();
    }

    @Override
    protected void onDetachedFromWindow() {
        clearToast();
        super.onDetachedFromWindow();
    }

    final int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
    final void spacer(LinearLayout parent, int width) {
        parent.addView(new Space(getContext()), new LinearLayout.LayoutParams(dp(width), 1));
    }
    final void pad(View v, int x, int y) {
        v.setPadding(dp(x), dp(y), dp(x), dp(y));
    }
    final LinearLayout.LayoutParams stretch() {
        return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
    }
    final LinearLayout row() {
        LinearLayout l = box(true);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    final LinearLayout box(boolean horizontal) {
        LinearLayout v = new LinearLayout(getContext()) {
            @Override
            public CharSequence getAccessibilityClassName() {
                return isClickable() ? Button.class.getName() : super.getAccessibilityClassName();
            }
        };
        v.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        return v;
    }
    final void append(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        p.topMargin = dp(top);
        parent.addView(child, p);
    }
    final TextView label(String text, int size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }
    final ImageView icon(int resource, int size, int color) {
        ImageView v = new ImageView(getContext());
        v.setImageResource(resource);
        if (color != 0)
            v.setColorFilter(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        v.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }
    final GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        if (border != 0)
            bg.setStroke(Math.max(1, dp(.9f)), border);
        return bg;
    }
    final RippleDrawable surface(int color, int radius, int border) {
        if (color == 0 && border == 0)
            return new RippleDrawable(ColorStateList.valueOf(0x2dff914f), null, shape(ink, radius, 0));
        return surface(shape(color, radius, border));
    }
    final RippleDrawable surface(GradientDrawable background) {
        return new RippleDrawable(ColorStateList.valueOf(0x2dff914f), background, null);
    }
}
