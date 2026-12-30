package org.deskbaton.irprobe;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;
import com.kyant.backdrop.view.BackdropLayout;
import com.kyant.backdrop.view.GlassStyle;
import com.kyant.backdrop.view.GlassView;

final class DeskGlass {
    static final boolean ENABLED = Build.VERSION.SDK_INT >= 31;

    static View screen(Panel panel) {
        if (!ENABLED)
            return panel;
        BackdropLayout root = backdrop(panel);
        root.foreground().addView(panel, MATCH_PARENT, MATCH_PARENT);
        return root;
    }

    private static BackdropLayout backdrop(DeskView host) {
        BackdropLayout root = new BackdropLayout(host.getContext());
        root.content().addView(new Wallpaper(host), MATCH_PARENT, MATCH_PARENT);
        return root;
    }

    static FrameLayout pane(DeskView host, int radius) {
        if (!ENABLED) {
            FrameLayout plain = new FrameLayout(host.getContext());
            plain.setBackground(host.shape(host.card, radius, host.line));
            plain.setClipToOutline(true);
            return plain;
        }
        return lens(host, radius);
    }

    private static GlassView lens(DeskView host, int radius) {
        GlassView glass = new GlassView(host.getContext());
        GlassStyle style = glass.style;
        style.radius = radius;
        style.tint = host.dark ? 0x4524262b : 0x5affffff;
        style.blur = 2.2f;
        style.refractionHeight = 19;
        style.refractionAmount = 32;
        style.highlight = host.dark ? .71f : .97f;
        style.highlightWidth = .8f;
        style.saturation = 1.08f;
        style.shadow = 3;
        return glass;
    }

    static GradientDrawable key(DeskView host, int radius) {
        if (!ENABLED)
            return host.shape(host.slot, radius, host.line);
        GradientDrawable face = host.shape(0, radius, host.dark ? 0x3bffffff : 0xdfffffff);
        face.setOrientation(GradientDrawable.Orientation.TL_BR);
        face.setColors(host.dark ? new int[] {0x32ffffff, 0x13ffffff, 0x20ffffff}
                                 : new int[] {0xeeffffff, 0x506e7788, 0x37abb3c3});
        return face;
    }

    // Toast 和 Dialog 各有自己的窗口，只在本窗口采样背景。
    static View overlay(DeskView host, View body, int radius, boolean compact) {
        if (!ENABLED)
            return body;
        BackdropLayout root = backdrop(host);
        root.setBackground(host.shape(host.canvas, radius, 0));
        root.setClipToOutline(true);
        GlassView glass = lens(host, radius);
        glass.style.tint = host.dark ? 0xb9212125 : 0xc7ffffff;
        glass.style.shadow = 0;
        glass.style.blur = 10;
        int width = compact ? WRAP_CONTENT : MATCH_PARENT;
        glass.addView(body, width, WRAP_CONTENT);
        root.foreground().addView(glass, width, WRAP_CONTENT);
        return root;
    }

    private static final class Wallpaper extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Shader base, reflection, warm, mesh;

        Wallpaper(DeskView host) {
            super(host.getContext());
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            boolean dark = host.dark;
            base = new LinearGradient(50, 0, 950, 2000, dark
                ? new int[] {0xff19191c, 0xff101013, 0xff1b1c21, 0xff0b0b0d}
                : new int[] {0xfffafafa, 0xffe6e7ea, 0xfff4f4f6, 0xffe1e2e6}, null, Shader.TileMode.CLAMP);
            reflection = new RadialGradient(0, 0, 1, dark
                ? new int[] {0x90747781, 0x603a3a43, 0x00393844}
                : new int[] {0xb7ffffff, 0x80ffffff, 0x00ffffff}, null, Shader.TileMode.CLAMP);
            warm = new RadialGradient(0, 0, 1, dark ? 0x77944923 : 0x63ffbe8a,
                0x00f4823e, Shader.TileMode.CLAMP);
            int pitch = host.dp(5);
            Bitmap tile = Bitmap.createBitmap(pitch, pitch, Bitmap.Config.ARGB_8888);
            Canvas holes = new Canvas(tile);
            float mid = pitch * .5f;
            paint.setColor(dark ? 0x18ffffff : 0x80ffffff);
            holes.drawCircle(mid, mid + pitch * .07f, pitch * .145f, paint);
            paint.setColor(dark ? 0x85060608 : 0x18414756);
            holes.drawCircle(mid, mid, pitch * .145f, paint);
            paint.setColor(0xffffffff);
            mesh = new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        }

        // 浮窗由前景内容决定尺寸，背景只填充最终分配的空间。
        @Override protected void onMeasure(int width, int height) {
            setMeasuredDimension(resolveSize(0, width), resolveSize(0, height));
        }

        @Override protected void onDraw(Canvas c) {
            c.save();
            c.scale(getWidth() / 1000f, getHeight() / 2000f);
            paint.setShader(base);
            c.drawRect(0, 0, 1000, 2000, paint);
            glow(c, reflection, 80, 500, 900, 230);
            glow(c, warm, 1060, 630, 710, 400);
            glow(c, reflection, 980, 1350, 1100, 290);
            glow(c, warm, -120, 1750, 715, 340);
            c.restore();
            paint.setShader(mesh);
            c.drawRect(0, 0, getWidth(), getHeight(), paint);
        }

        private void glow(Canvas c, Shader shader, int x, int y, int width, int height) {
            c.save();
            c.translate(x, y);
            c.rotate(-28);
            c.scale(width, height);
            paint.setShader(shader);
            c.drawCircle(0, 0, 1, paint);
            c.restore();
        }
    }
}
