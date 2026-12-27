package org.deskbaton.irprobe;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

final class StereoView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean compact;
    private final ValueAnimator wave = ValueAnimator.ofFloat(0f, 1f);
    private float phase;

    void pulse() {
        wave.cancel();
        wave.start();
    }

    void stopPulse() {
        wave.cancel();
        phase = 0;
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    StereoView(Context context) {
        this(context, false);
    }

    StereoView(Context context, boolean compact) {
        super(context);
        this.compact = compact;
        wave.setDuration(560);
        wave.setInterpolator(new android.view.animation.LinearInterpolator());
        wave.addUpdateListener(anim -> {
            phase = anim.getAnimatedFraction();
            invalidate();
        });
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private Paint fill(int color) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setColor(color);
        return p;
    }

    private Paint gradient(float x, float y, float w, float h, int a, int b) {
        fill(0xffffffff).setShader(new LinearGradient(x, y, x + w, y + h, a, b, Shader.TileMode.CLAMP));
        return p;
    }

    private Paint shade(float x, float y, float radius, int a, int b) {
        fill(0xffffffff).setShader(new RadialGradient(x, y, radius, a, b, Shader.TileMode.CLAMP));
        return p;
    }

    private void driver(Canvas c, float y, float size) {
        c.save();
        c.translate(0, y);
        c.scale(size, size);
        c.drawCircle(0, 0, 27, gradient(0, -27, 8, 54, 0xff08090a, 0xff48484b));
        c.drawCircle(0, 0, 25.6f, gradient(-4, -25, 6, 50, 0xff636366, 0xff131417));
        c.drawCircle(0, 0, 24, fill(0xff0e0d0e));
        c.drawCircle(0, 0, 22, gradient(-2, -22, 4, 44, 0xff505055, 0xff1c1c1d));
        c.drawCircle(0, 0, 18, fill(0xff0c0d10));
        c.drawCircle(0, 0, 17, gradient(-6, -16, 12, 34, 0xff111215, 0xff535358));
        c.drawCircle(0, 0, 9.2f, fill(0xff0c0d10));
        c.drawCircle(0, 0, 8.4f, shade(-3, -5, 12, 0xff606165, 0xff101113));
        c.restore();
    }

    private void speaker(Canvas c, float x, boolean main) {
        c.save();
        c.translate(x, 86);
        if (!main) c.scale(-1, 1);
        c.drawOval(-54, 49, 61, 76, shade(0, 62, 58, 0xe0000000, 0x00121212));
        c.drawRoundRect(-31, 56, 43, 62, 3, 3, fill(0xff080808));
        Path side = new Path();
        side.moveTo(27, -60);
        side.lineTo(48, -55);
        side.lineTo(48, 52);
        side.lineTo(27, 60);
        side.close();
        c.drawPath(side, gradient(29, 0, 20, 2, 0xffae6137, 0xff522c20));
        c.save();
        c.clipPath(side);
        for (int i = 0; i < 18; i++) {
            float u = 30 + i * 1.15f;
            p.setStrokeWidth(i % 3 == 0 ? .8f : .38f);
            c.drawLine(u, -60, u + (i % 4) - 1, 60, fill((i % 2 == 0) ? 0x36351610 : 0x22f7ad69));
        }
        if (main) {
            c.drawRoundRect(36, -26, 45, 25, 3, 3, fill(0xff39241b));
            for (int k = -1; k <= 1; k++) {
                c.drawOval(37, k*14-4.6f, 44, k*14+4.6f, fill(0xff151312));
                c.drawOval(38, k*14-4, 45, k*14+4, gradient(40, k*14-4, 0, 8, 0xff696563, 0xff201e1b));
            }
        }
        c.restore();
        c.skew(0, -0.024f);
        c.drawRoundRect(-37, -60, 34, 60, 4, 4, gradient(-35, -60, 69, 105, 0xffdb965c, 0xff683820));
        c.drawRoundRect(-33, -60, 30, 60, 3, 3, gradient(-33, -60, 40, 120, 0xff535357, 0xff151517));
        c.drawRoundRect(-32, -58, 29, 59, 2, 2, gradient(-30, -56, 44, 113, 0xff313236, 0xff1c1d1f));
        c.translate(-1.5f, 0);
        driver(c, -35, .53f);
        driver(c, 9, 1);
        c.drawOval(-12, 41, 12, 51, gradient(0, 39, 0, 13, 0xff070708, 0xff565659));
        c.drawOval(-11, 41, 11, 49, fill(0xff090a0b));
        if (main) c.drawCircle(22, 46, 1.7f, fill(0xfffa9658));
        c.restore();
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (compact) {
            float unit = Math.min(getWidth() / 250f, getHeight() / 84f);
            c.translate(getWidth() / 2f, getHeight() / 2f);
            c.scale(unit, unit);
            c.save();
            c.translate(0, -43);
            c.scale(.5f, .5f);
            speaker(c, -180, false);
            speaker(c, 180, true);
            c.restore();
            int[] levels = {4, 10, 15, 8, 19, 26, 13, 7, 17, 22, 10, 15, 8, 5};
            for (int i=0; i<levels.length; i++) {
                float x = 6*i - 39, h = levels[i] * .5f;
                float distance = (phase * (levels.length + 10) - 5 - i) / 5;
                if (Math.abs(distance) < 1)
                    h += (1 - distance * distance) * (3 + 6 * Math.cos(distance * 5));
                h = Math.max(2, h);
                c.drawRoundRect(x-1.55f, -10-h, x+1.55f, -10+h, 1.55f, 1.55f, fill(0xfff88440));
            }
            return;
        }
        float scale = Math.min(getWidth() / 320f, getHeight() / 174f);
        c.translate(getWidth() / 2f, getHeight() / 2f);
        c.scale(scale, scale);
        c.translate(-160, -87);
        c.save();
        c.translate(160, 89);
        c.scale(1.8f, 1);
        c.drawCircle(0, 0, 87, shade(0, 0, 87, 0x32ff7431, 0x00ff7431));
        c.restore();
        c.drawRect(0, 146, 320, 147, shade(160, 146, 160, 0x55e9ae8c, 0x00e9ae8c));
        speaker(c, 72, false);
        speaker(c, 248, true);
        int[] bars = {4, 10, 22, 13, 33, 54, 27, 17, 39, 24, 12, 20, 8, 4};
        for (int i = 0; i < bars.length; i++) {
            float x = 127.5f + i * 5, h = bars[i] / 2f;
            c.drawRoundRect(x - 1.5f, 86 - h, x + 1.5f, 86 + h, 1.5f, 1.5f,
                gradient(0, 86 - h, 0, 2*h, 0xffffa370, 0xffff5d0a));
        }
    }
}
