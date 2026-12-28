package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.net.InetSocketAddress;
import java.util.function.Consumer;

final class AddressDialog extends DeskDialog {
    private final TextView error = label("请检查局域网 IPv4 和端口（1–65535）", 13, red, false);

    AddressDialog(Context context, Consumer<InetSocketAddress> connect) {
        super(context);
        header(R.drawable.plus, "添加电脑", "请输入同一局域网内的电脑地址");
        boolean stacked = getResources().getConfiguration().fontScale > 1.15f;
        LinearLayout fields = box(!stacked);
        EditText address = field(fields, "局域网 IPv4", "192.168.1.10", true, stacked);
        EditText port = field(fields, "端口（可选）", "47800", false, stacked);
        append(body, fields, 18);
        error.setVisibility(GONE);
        error.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        append(body, error, 8);
        Runnable submit = () -> {
            String ip = address.getText().toString().trim();
            String number = port.getText().toString().trim();
            InetSocketAddress target = Wire.manualAddress(number.isEmpty() ? ip : ip + ":" + number);
            if (target == null) {
                error.setVisibility(VISIBLE);
                return;
            }
            dismiss();
            connect.accept(target);
        };
        actionRow("取消", null, "连接", submit);
        port.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO || !isShowing())
                return false;
            submit.run();
            return true;
        });
        address.requestFocus();
        modal.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private EditText field(LinearLayout fields, String title, String example, boolean ip, boolean stacked) {
        LinearLayout column = box(false);
        TextView caption = label(title, 13, sub, true);
        EditText input = new EditText(getContext()) {
            @Override
            protected void onTextChanged(CharSequence text, int start, int before, int after) {
                super.onTextChanged(text, start, before, after);
                error.setVisibility(GONE);
            }
        };
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setSingleLine(true);
        // 仅选择数字键盘，保留 IPv4 的多个点号和粘贴地址中的端口。
        input.setRawInputType(InputType.TYPE_CLASS_NUMBER | (ip ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        input.setImeOptions((ip ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_GO)
            | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setTextColor(ink);
        if (input.getTextCursorDrawable() != null)
            input.getTextCursorDrawable().mutate().setTint(ORANGE);
        input.setHighlightColor(0x55ff8845);
        input.setHintTextColor(sub);
        input.setHint(example);
        input.setTextSize(16);
        input.setMinimumHeight(dp(50));
        input.setBackground(shape(dark ? slot : card, 13, line));
        input.setOnFocusChangeListener((v, focus) ->
            v.setBackground(shape(dark ? slot : card, 13, focus ? ORANGE : line)));
        pad(input, 10, 10);
        append(column, caption, 0);
        append(column, input, 7);
        if (stacked) {
            append(fields, column, ip ? 0 : 12);
        } else {
            if (!ip)
                spacer(fields, 10);
            fields.addView(column, new LinearLayout.LayoutParams(0, WRAP_CONTENT, ip ? 1.85f : 1));
        }
        return input;
    }
}
