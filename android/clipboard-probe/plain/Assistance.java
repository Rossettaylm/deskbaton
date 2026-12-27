package org.deskbaton.clipboardprobe;

import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

final class Assistance {
    void controls(ProbeActivity activity, LinearLayout layout, TextView status) {}
    void connect(ProbeActivity activity, String token, Consumer<String> done) {
        done.accept("not_in_plain_build");
    }
    void begin(Clips.Step step) {}
    String report(long start) { return "not_in_plain_build"; }
    void close() {}
    void destroy() {}
}
