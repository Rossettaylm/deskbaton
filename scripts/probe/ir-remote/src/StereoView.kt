package org.deskbaton.irprobe

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View

class StereoView(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun fill(color: Int) = p.apply {
        style = Paint.Style.FILL
        shader = null
        setColor(color)
    }

    private fun gradient(x: Float, y: Float, w: Float, h: Float, a: Int, b: Int) =
        fill(-1).apply { shader = LinearGradient(x, y, x + w, y + h, a, b, Shader.TileMode.CLAMP) }

    private fun shade(x: Float, y: Float, radius: Float, a: Int, b: Int) =
        fill(-1).apply { shader = RadialGradient(x, y, radius, a, b, Shader.TileMode.CLAMP) }

    private fun driver(c: Canvas, y: Float, size: Float) {
        c.save()
        c.translate(0f, y)
        c.scale(size, size)
        c.drawCircle(0f, 0f, 27f, gradient(0f, -27f, 8f, 54f, 0xff08090a.toInt(), 0xff48484b.toInt()))
        c.drawCircle(0f, 0f, 25.6f, gradient(-4f, -25f, 6f, 50f, 0xff636366.toInt(), 0xff131417.toInt()))
        c.drawCircle(0f, 0f, 24f, fill(0xff0e0d0e.toInt()))
        c.drawCircle(0f, 0f, 22f, gradient(-2f, -22f, 4f, 44f, 0xff505055.toInt(), 0xff1c1c1d.toInt()))
        c.drawCircle(0f, 0f, 18f, fill(0xff0c0d10.toInt()))
        c.drawCircle(0f, 0f, 17f, gradient(-6f, -16f, 12f, 34f, 0xff111215.toInt(), 0xff535358.toInt()))
        c.drawCircle(0f, 0f, 9.2f, fill(0xff0c0d10.toInt()))
        c.drawCircle(0f, 0f, 8.4f, shade(-3f, -5f, 12f, 0xff606165.toInt(), 0xff101113.toInt()))
        c.restore()
    }

    private fun speaker(c: Canvas, x: Float, main: Boolean) {
        c.save()
        c.translate(x, 86f)
        if (!main) c.scale(-1f, 1f)
        c.drawOval(-54f, 49f, 61f, 76f, shade(0f, 62f, 58f, 0xe0000000.toInt(), 0x00121212))
        c.drawRoundRect(-31f, 56f, 43f, 62f, 3f, 3f, fill(0xff080808.toInt()))
        val side = Path()
        side.moveTo(27f, -60f)
        side.lineTo(48f, -55f)
        side.lineTo(48f, 52f)
        side.lineTo(27f, 60f)
        side.close()
        c.drawPath(side, gradient(29f, 0f, 20f, 2f, 0xffae6137.toInt(), 0xff522c20.toInt()))
        c.save()
        c.clipPath(side)
        for (i in 0 until 18) {
            val u = 30 + i * 1.15f
            p.strokeWidth = if (i % 3 == 0) .8f else .38f
            c.drawLine(u, -60f, u + (i % 4) - 1f, 60f, fill(if (i % 2 == 0) 0x36351610 else 0x22f7ad69))
        }
        if (main) {
            c.drawRoundRect(36f, -26f, 45f, 25f, 3f, 3f, fill(0xff39241b.toInt()))
            for (k in -1..1) {
                c.drawOval(37f, k*14f-4.6f, 44f, k*14f+4.6f, fill(0xff151312.toInt()))
                c.drawOval(38f, k*14f-4f, 45f, k*14f+4f, gradient(40f, k*14f-4f, 0f, 8f, 0xff696563.toInt(), 0xff201e1b.toInt()))
            }
        }
        c.restore()
        c.skew(0f, -0.024f)
        c.drawRoundRect(-37f, -60f, 34f, 60f, 4f, 4f, gradient(-35f, -60f, 69f, 105f, 0xffdb965c.toInt(), 0xff683820.toInt()))
        c.drawRoundRect(-33f, -60f, 30f, 60f, 3f, 3f, gradient(-33f, -60f, 40f, 120f, 0xff535357.toInt(), 0xff151517.toInt()))
        c.drawRoundRect(-32f, -58f, 29f, 59f, 2f, 2f, gradient(-30f, -56f, 44f, 113f, 0xff313236.toInt(), 0xff1c1d1f.toInt()))
        c.translate(-1.5f, 0f)
        driver(c, -35f, .53f)
        driver(c, 9f, 1f)
        c.drawOval(-12f, 41f, 12f, 51f, gradient(0f, 39f, 0f, 13f, 0xff070708.toInt(), 0xff565659.toInt()))
        c.drawOval(-11f, 41f, 11f, 49f, fill(0xff090a0b.toInt()))
        if (main) c.drawCircle(22f, 46f, 1.7f, fill(0xfffa9658.toInt()))
        c.restore()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val scale = minOf(width / 320f, height / 174f)
        c.translate(width / 2f, height / 2f)
        c.scale(scale, scale)
        c.translate(-160f, -87f)
        c.save()
        c.translate(160f, 89f)
        c.scale(1.8f, 1f)
        c.drawCircle(0f, 0f, 87f, shade(0f, 0f, 87f, 0x32ff7431, 0x00ff7431))
        c.restore()
        c.drawRect(0f, 146f, 320f, 147f, shade(160f, 146f, 160f, 0x55e9ae8c, 0x00e9ae8c))
        speaker(c, 72f, false)
        speaker(c, 248f, true)
        val bars = intArrayOf(4, 10, 22, 13, 33, 54, 27, 17, 39, 24, 12, 20, 8, 4)
        for (i in bars.indices) {
            val x = 127.5f + i * 5
            val h = bars[i] / 2f
            c.drawRoundRect(x - 1.5f, 86f - h, x + 1.5f, 86f + h, 1.5f, 1.5f,
                gradient(0f, 86f - h, 0f, 2f*h, 0xffffa370.toInt(), 0xffff5d0a.toInt()))
        }
    }
}
