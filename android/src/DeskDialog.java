package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Layout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

class DeskDialog extends DeskView {
    enum Style { CENTER, SHEET, DANGER }

    final LinearLayout body = box(false);
    final Dialog modal;
    private final boolean sheet, destructive;

    DeskDialog(Context context) {
        this(context, Style.CENTER);
    }

    DeskDialog(Context context, Style style) {
        super(context);
        sheet = style == Style.SHEET;
        destructive = style == Style.DANGER;
        modal = new Dialog(context, dark ? android.R.style.Theme_Material_Dialog_NoActionBar
                                         : android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        modal.setCanceledOnTouchOutside(true);
        Window window = modal.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(dark ? .62f : .42f);
        window.setGravity(sheet ? Gravity.BOTTOM : Gravity.CENTER);
        if (!DeskGlass.ENABLED) {
            int base = dark && !sheet ? card : canvas;
            GradientDrawable background = shape(base, 24, 0);
            if (!sheet) {
                int top = destructive ? (dark ? 0xff41252a : 0xffffe7e8) : tint;
                background.setColors(new int[] {top, base, base}, new float[] {0f, .43f, 1f});
            }
            setBackground(background);
            setClipToOutline(true);
        }
        setVerticalScrollBarEnabled(false);
        int padding = sheet ? 18 : narrow ? 16 : 20;
        pad(body, padding, getResources().getConfiguration().screenHeightDp < 400 ? 12 : padding);
        addView(body, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        modal.setContentView(DeskGlass.overlay(this, this, 24, false));
    }

    void show(Runnable closed) {
        modal.setOnDismissListener(d -> closed.run());
        int available = getResources().getDisplayMetrics().widthPixels - (sheet ? 0 : dp(narrow ? 28 : 40));
        modal.getWindow().setLayout(Math.min(available, dp(sheet ? 480 : 400)), WRAP_CONTENT);
        modal.show();
    }

    void dismiss() {
        modal.dismiss();
    }

    boolean isShowing() {
        return modal.isShowing();
    }

    void requireChoice() {
        modal.setCancelable(false);
        modal.setCanceledOnTouchOutside(false);
    }

    ImageView closeButton(Runnable close) {
        ImageView exit = icon(R.drawable.close, 48, sub);
        pad(exit, 14, 14);
        exit.setBackground(surface(slot, 24, 0));
        exit.setContentDescription("关闭");
        exit.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        exit.setOnClickListener(v -> close.run());
        return exit;
    }

    LinearLayout header(int resource, String title, String subtitle) {
        LinearLayout head = row();
        if (resource == 0) {
            ProgressBar pending = new ProgressBar(getContext());
            pending.setIndeterminateTintList(ColorStateList.valueOf(ORANGE));
            pad(pending, 5, 5);
            head.addView(pending, new LinearLayout.LayoutParams(dp(42), dp(42)));
        } else {
            boolean platform = resource == R.drawable.mac || resource == R.drawable.win;
            int color = resource == R.drawable.win ? blue : platform ? ink : destructive && !dark ? Color.WHITE : ON;
            int fill = destructive ? red : platform ? (dark ? slot : card) : ORANGE;
            ImageView mark = icon(resource, 44, color);
            pad(mark, 10, 10);
            mark.setBackground(shape(fill, 14, 0));
            head.addView(mark);
        }
        spacer(head, 12);
        LinearLayout caption = box(false);
        TextView heading = label(title, narrow ? 18 : 20, ink, true);
        heading.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
        heading.setAccessibilityHeading(true);
        append(caption, heading, 0);
        if (!subtitle.isEmpty())
            append(caption, label(subtitle, 13, sub, false), 3);
        head.addView(caption, stretch());
        append(body, head, 0);
        return head;
    }

    void message(String text) {
        TextView note = label(text, 15, sub, false);
        note.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
        note.setLineSpacing(dp(4), 1);
        append(body, note, 16);
    }

    void warning(String text) {
        TextView note = label(text, 14, accent, false);
        note.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
        pad(note, 12, 10);
        note.setLineSpacing(dp(3), 1);
        note.setBackground(shape(tint, 12, 0));
        append(body, note, 12);
    }

    void code(String digits) {
        TextView code = label(digits.substring(0, 3) + " " + digits.substring(3), 32, accent, true);
        code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        code.setLetterSpacing(.1f);
        code.setMaxLines(1);
        code.setAutoSizeTextTypeUniformWithConfiguration(18, 34, 1, TypedValue.COMPLEX_UNIT_SP);
        code.setGravity(Gravity.CENTER);
        code.setContentDescription("配对码 " + digits.replace("", " ").trim());
        pad(code, 8, 14);
        code.setBackground(shape(tint, 15, 0));
        append(body, code, 18);
    }

    void fingerprint(String value) {
        String groups = value.length() == 64 ? value.replaceAll("(.{8})(?=.)", "$1 ") : value;
        TextView fingerprint = label(groups, 13, sub, false);
        fingerprint.setTypeface(Typeface.MONOSPACE);
        fingerprint.setTextDirection(TEXT_DIRECTION_LTR);
        fingerprint.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
        fingerprint.setLineSpacing(dp(2), 1);
        append(body, label(value.length() == 64 ? "电脑指纹" : "电脑指纹前 12 位", 12, sub, true), 16);
        append(body, fingerprint, 5);
    }

    LinearLayout group(LinearLayout parent, String name) {
        if (!name.isEmpty())
            append(parent, label(name, 12, sub, true), 18);
        LinearLayout rows = box(false);
        rows.setBackground(DeskGlass.ENABLED
            ? shape(dark ? 0x19ffffff : 0x96ffffff, 16, dark ? 0x30ffffff : 0xddffffff)
            : shape(dark && !sheet ? slot : card, 16, line));
        append(parent, rows, name.isEmpty() ? 16 : 7);
        return rows;
    }

    private void divider(LinearLayout rows, int start) {
        if (rows.getChildCount() == 0)
            return;
        View rule = new View(getContext());
        rule.setBackgroundColor(line);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, 1);
        params.setMargins(dp(start), 0, dp(14), 0);
        rows.addView(rule, params);
    }

    void item(LinearLayout rows, int resource, String name, String detail, Runnable select) {
        divider(rows, 48);
        LinearLayout button = row();
        button.setMinimumHeight(dp(54));
        pad(button, 14, 11);
        int color = resource == R.drawable.win ? blue : resource == R.drawable.switch_logo ? red : ink;
        button.addView(icon(resource, 21, color));
        spacer(button, 12);
        LinearLayout text = box(false);
        append(text, label(name, 15, ink, true), 0);
        if (!detail.isEmpty())
            append(text, label(detail, 13, sub, false), 4);
        button.addView(text, stretch());
        if (select != null) {
            button.setBackground(surface(0, 14, 0));
            button.addView(icon(R.drawable.arrow, 15, sub));
            button.setOnClickListener(v -> select.run());
        }
        append(rows, button, 0);
    }

    TextView value(LinearLayout rows, String title) {
        divider(rows, 14);
        float font = getResources().getConfiguration().fontScale;
        boolean stack = font > (narrow ? 1.15f : 1.4f);
        LinearLayout entry = stack ? box(false) : row();
        pad(entry, 14, 11);
        entry.addView(label(title, stack ? 12 : 14, sub, stack));
        TextView text = label("", 14, ink, false);
        text.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
        if (stack) {
            append(entry, text, 4);
        } else {
            spacer(entry, 12);
            text.setGravity(Gravity.END);
            entry.addView(text, stretch());
        }
        append(rows, entry, 0);
        return text;
    }

    private View button(String text, int fill, int color, int border, Runnable click) {
        LinearLayout button = row();
        button.setMinimumHeight(dp(48));
        button.setBackground(surface(fill, 14, border));
        button.setGravity(Gravity.CENTER);
        pad(button, 8, 10);
        TextView caption = label(text, 15, color, true);
        caption.setGravity(Gravity.CENTER);
        button.addView(caption);
        button.setOnClickListener(v -> {
            if (isShowing())
                click.run();
        });
        return button;
    }

    private Runnable finish(Runnable action) {
        return () -> {
            dismiss();
            if (action != null)
                action.run();
        };
    }

    void option(String text, boolean danger, Runnable action) {
        append(body, button(text, danger ? 0 : tint, danger ? red : accent, 0, finish(action)), 10);
    }

    void actions(String back, Runnable cancel, String ok, Runnable accept) {
        actionRow(back, cancel, ok, finish(accept));
    }

    final void actionRow(String back, Runnable cancel, String ok, Runnable accept) {
        View secondary = button(back, dark ? slot : card, ink, line, finish(cancel));
        if (ok == null) {
            append(body, secondary, 20);
            return;
        }
        View primary = button(ok, destructive ? red : ORANGE, destructive && !dark ? Color.WHITE : ON, 0,
            accept);
        if (getResources().getConfiguration().fontScale > 1.3f) {
            append(body, primary, 20);
            append(body, secondary, 8);
        } else {
            LinearLayout pair = row();
            pair.addView(secondary, stretch());
            spacer(pair, 10);
            pair.addView(primary, stretch());
            append(body, pair, 20);
        }
    }
}
