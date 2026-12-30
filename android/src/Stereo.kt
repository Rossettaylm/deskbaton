package org.deskbaton.irprobe

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

@Composable
internal fun Stereo(state: SpeakerState?, ir: Boolean, narrow: Boolean, modifier: Modifier) {
    val phase = remember { Animatable(0f) }
    var receipt by remember(state) { mutableStateOf(state?.receipt) }
    LaunchedEffect(state) {
        phase.snapTo(0f)
        if (state != null) phase.animateTo(1f, tween(560, easing = LinearEasing))
    }
    LaunchedEffect(state) {
        if (state?.receipt != null) {
            delay(1500)
            receipt = null
        }
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // 让静止的箱体留在独立图层，红外回执只需重绘声纹。
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val unit = min(size.width / 250f, size.height / 84f)
            withTransform({
                translate(center.x, center.y)
                scale(unit * 0.5f, unit * 0.5f, Offset.Zero)
            }) {
                speaker(-180f, false)
                speaker(180f, true)
            }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val unit = min(size.width / 250f, size.height / 84f)
            withTransform({
                translate(center.x, center.y)
                scale(unit, unit, Offset.Zero)
            }) { waveform(phase.value) }
        }
        BasicText(
            text = receipt ?: if (ir) "手机顶部 → 右音箱" else "红外不可用",
            modifier = Modifier.offset(y = 17.dp)
                .widthIn(max = minOf(maxWidth * 0.55f, maxHeight * 1.64f))
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = TextStyle(color = if (receipt == null) palette.sub else palette.accent),
            autoSize = TextAutoSize.StepBased(8.sp, if (narrow) 11.sp else 12.sp),
            maxLines = 1,
        )
    }
}

private val levels = intArrayOf(4, 10, 15, 8, 19, 26, 13, 7, 17, 22, 10, 15, 8, 5)

private fun DrawScope.waveform(phase: Float) {
    levels.forEachIndexed { i, level ->
        val distance = (phase * (levels.size + 10) - 5f - i) / 5f
        val pulse = if (abs(distance) < 1f) {
            (1 - distance * distance) * (3 + 6 * cos(distance * 5))
        } else 0f
        val height = (level * 0.5f + pulse).coerceAtLeast(2f)
        drawRoundRect(
            Color(0xFFF88440),
            Offset(6f * i - 40.55f, -10f - height),
            Size(3.1f, 2 * height),
            CornerRadius(1.55f),
        )
    }
}

private fun gradient(x: Float, y: Float, width: Float, height: Float, start: Long, end: Long) =
    Brush.linearGradient(listOf(Color(start), Color(end)), Offset(x, y), Offset(x + width, y + height))

private fun DrawScope.driver(y: Float, scale: Float) {
    withTransform({
        translate(0f, y)
        scale(scale, scale, Offset.Zero)
    }) {
        drawCircle(gradient(0f, -27f, 8f, 54f, 0xFF08090A, 0xFF48484B), 27f, Offset.Zero)
        drawCircle(gradient(-4f, -25f, 6f, 50f, 0xFF636366, 0xFF131417), 25.6f, Offset.Zero)
        drawCircle(Color(0xFF0E0D0E), 24f, Offset.Zero)
        drawCircle(gradient(-2f, -22f, 4f, 44f, 0xFF505055, 0xFF1C1C1D), 22f, Offset.Zero)
        drawCircle(Color(0xFF0C0D10), 18f, Offset.Zero)
        drawCircle(gradient(-6f, -16f, 12f, 34f, 0xFF111215, 0xFF535358), 17f, Offset.Zero)
        drawCircle(Color(0xFF0C0D10), 9.2f, Offset.Zero)
        val center = Brush.radialGradient(
            listOf(Color(0xFF606165), Color(0xFF101113)), Offset(-3f, -5f), 12f
        )
        drawCircle(center, 8.4f, Offset.Zero)
    }
}

private fun DrawScope.speaker(x: Float, main: Boolean) {
    withTransform({
        translate(x, 0f)
        if (!main) scale(-1f, 1f, Offset.Zero)
    }) {
        val shadow = Brush.radialGradient(
            listOf(Color(0xE0000000), Color(0x00121212)), Offset(0f, 62f), 58f
        )
        drawOval(shadow, Offset(-54f, 49f), Size(115f, 27f))
        drawRoundRect(Color(0xFF080808), Offset(-31f, 56f), Size(74f, 6f), CornerRadius(3f))
        woodPanel(main)
        withTransform({ transform(Matrix().apply { this[0, 1] = -0.024f }) }) {
            drawRoundRect(
                gradient(-35f, -60f, 69f, 105f, 0xFFDB965C, 0xFF683820),
                Offset(-37f, -60f), Size(71f, 120f), CornerRadius(4f)
            )
            drawRoundRect(
                gradient(-33f, -60f, 40f, 120f, 0xFF535357, 0xFF151517),
                Offset(-33f, -60f), Size(63f, 120f), CornerRadius(3f)
            )
            drawRoundRect(
                gradient(-30f, -56f, 44f, 113f, 0xFF313236, 0xFF1C1D1F),
                Offset(-32f, -58f), Size(61f, 117f), CornerRadius(2f)
            )
            withTransform({ translate(-1.5f, 0f) }) {
                driver(-35f, 0.53f)
                driver(9f, 1f)
                drawOval(
                    gradient(0f, 39f, 0f, 13f, 0xFF070708, 0xFF565659),
                    Offset(-12f, 41f), Size(24f, 10f)
                )
                drawOval(Color(0xFF090A0B), Offset(-11f, 41f), Size(22f, 8f))
                if (main) drawCircle(Color(0xFFFA9658), 1.7f, Offset(22f, 46f))
            }
        }
    }
}

private fun DrawScope.woodPanel(main: Boolean) {
    val side = Path().apply {
        moveTo(27f, -60f)
        lineTo(48f, -55f)
        lineTo(48f, 52f)
        lineTo(27f, 60f)
        close()
    }
    drawPath(side, gradient(29f, 0f, 20f, 2f, 0xFFAE6137, 0xFF522C20))
    clipPath(side) {
        repeat(18) { i ->
            val u = 30f + i * 1.15f
            drawLine(
                if (i % 2 == 0) Color(0x36351610) else Color(0x22F7AD69),
                Offset(u, -60f), Offset(u + i % 4 - 1, 60f),
                if (i % 3 == 0) 0.8f else 0.38f,
            )
        }
        if (main) {
            drawRoundRect(Color(0xFF39241B), Offset(36f, -26f), Size(9f, 51f), CornerRadius(3f))
            for (k in -1..1) {
                val y = k * 14f
                drawOval(Color(0xFF151312), Offset(37f, y - 4.6f), Size(7f, 9.2f))
                drawOval(
                    gradient(40f, y - 4f, 0f, 8f, 0xFF696563, 0xFF201E1B),
                    Offset(38f, y - 4f), Size(7f, 8f)
                )
            }
        }
    }
}
