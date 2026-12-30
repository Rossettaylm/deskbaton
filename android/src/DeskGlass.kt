package org.deskbaton.irprobe

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow

@Immutable
internal class DeskColors(val dark: Boolean) {
    val ink = if (dark) Color(0xFFF4F4F6) else Color(0xFF1A1A20)
    val sub = if (dark) Color(0xFFCDD3DF) else Color(0xFF4C5264)
    val line = if (dark) Color(0xFF34353C) else Color(0xFFE0E0E4)
    val card = if (dark) Color(0xFF212227) else Color.White
    val slot = if (dark) Color(0xFF2C2D33) else Color(0xFFF3F3F6)
    val tint = if (dark) Color(0xFF3D291E) else Color(0xFFFFF2E6)
    val accent = if (dark) Color(0xFFFFC38E) else Color(0xFF8F3700)
    val blue = if (dark) Color(0xFF78BCFF) else Color(0xFF2973C9)
    val red = if (dark) Color(0xFFFF787F) else Color(0xFFCD2E3E)
    val green = if (dark) Color(0xFF9EF1CC) else Color(0xFF145F45)
    val canvas = if (dark) Color(0xFF121317) else Color(0xFFF6F6F7)
    val ORANGE = Color(0xFFFF8845)
    val ON = Color(0xFF25170C)

    fun tone(tone: Tone) = when (tone) {
        Tone.SUB -> sub
        Tone.ACCENT -> accent
        Tone.GREEN -> green
    }
}

private val graphite = DeskColors(true)
private val frost = DeskColors(false)
internal val palette: DeskColors
    @Composable get() = if (isSystemInDarkTheme()) graphite else frost

@Composable
internal fun DeskIcon(
    drawable: Int,
    size: Dp,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    Image(
        painterResource(drawable),
        contentDescription = null,
        modifier = modifier.size(size),
        colorFilter = if (color == Color.Unspecified) null else ColorFilter.tint(color),
    )
}

internal val glassEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
private val LocalBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

@Composable
internal fun GlassRoot(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val colors = palette
    val source = if (glassEnabled) rememberLayerBackdrop() else null
    Box(modifier.background(colors.canvas)) {
        // 只记录静态背景。前景与浮层都不能进入折射源。
        if (source != null) {
            Spacer(Modifier.matchParentSize().layerBackdrop(source).mesh(colors.dark))
        }
        CompositionLocalProvider(LocalBackdrop provides source) { content() }
    }
}

@Composable
internal fun GlassPane(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    overlay: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = palette
    val source = LocalBackdrop.current
    val shape = remember(radius) { RoundedCornerShape(radius) }
    if (source == null) {
        Box(modifier.border(1.dp, colors.line, shape).clip(shape).background(colors.card), content = content)
        return
    }
    val tint = when {
        overlay && colors.dark -> Color(0xB9212125)
        overlay -> Color(0xC7FFFFFF)
        colors.dark -> Color(0x4524262B)
        else -> Color(0x5AFFFFFF)
    }
    val edge = remember(colors) {
        Highlight(
            width = 0.8.dp,
            style = HighlightStyle.Default(color = Color.White.copy(alpha = if (colors.dark) 0.71f else 0.97f)),
        )
    }
    val shade = remember(overlay) {
        if (overlay) null else Shadow(3.dp, DpOffset(0.dp, 2.dp), Color(0x31000000))
    }
    Box(
        modifier.drawBackdrop(
            backdrop = source,
            shape = { shape },
            effects = {
                blur(if (overlay) 10.dp.toPx() else 2.2.dp.toPx())
                colorControls(saturation = 1.08f)
                lens(19.dp.toPx(), 32.dp.toPx(), depthEffect = true, chromaticAberration = true)
            },
            highlight = { edge },
            shadow = if (shade == null) null else ({ shade }),
            onDrawSurface = { drawRect(tint) },
        ),
        content = content,
    )
}

@Composable
internal fun Modifier.glassKey(radius: Dp): Modifier {
    val colors = palette
    val shape = RoundedCornerShape(radius)
    if (!glassEnabled) return border(1.dp, colors.line, shape).clip(shape).background(colors.slot)
    val face = remember(colors) {
        Brush.linearGradient(
            if (colors.dark) listOf(Color(0x32FFFFFF), Color(0x13FFFFFF), Color(0x20FFFFFF))
            else listOf(Color(0xEEFFFFFF), Color(0x506E7788), Color(0x37ABB3C3))
        )
    }
    val edge = if (colors.dark) Color(0x3BFFFFFF) else Color(0xDFFFFFFF)
    return border(0.9.dp, edge, shape).clip(shape).background(face)
}

private fun Modifier.mesh(dark: Boolean) = drawWithCache {
    val base = Brush.linearGradient(
        if (dark) listOf(Color(0xFF19191C), Color(0xFF101013), Color(0xFF1B1C21), Color(0xFF0B0B0D))
        else listOf(Color(0xFFFAFAFA), Color(0xFFE6E7EA), Color(0xFFF4F4F6), Color(0xFFE1E2E6)),
        start = Offset(50f, 0f),
        end = Offset(950f, 2000f),
    )
    val reflection = Brush.radialGradient(
        if (dark) listOf(Color(0x90747781), Color(0x603A3A43), Color(0x00393844))
        else listOf(Color(0xB7FFFFFF), Color(0x80FFFFFF), Color(0x00FFFFFF)),
        center = Offset.Zero,
        radius = 1f,
    )
    val warm = Brush.radialGradient(
        listOf(if (dark) Color(0x77944923) else Color(0x63FFBE8A), Color(0x00F4823E)),
        center = Offset.Zero,
        radius = 1f,
    )
    val pitch = 5.dp.roundToPx()
    val tile = ImageBitmap(pitch, pitch)
    val center = Offset(pitch * 0.5f, pitch * 0.5f)
    val paint = Paint()
    with(Canvas(tile)) {
        paint.color = if (dark) Color(0x18FFFFFF) else Color(0x80FFFFFF)
        drawCircle(center + Offset(0f, pitch * 0.07f), pitch * 0.145f, paint)
        paint.color = if (dark) Color(0x85060608) else Color(0x18414756)
        drawCircle(center, pitch * 0.145f, paint)
    }
    val mesh = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
    onDrawBehind {
        scale(size.width / 1000f, size.height / 2000f, Offset.Zero) {
            drawRect(base, size = Size(1000f, 2000f))
            glow(reflection, 80f, 500f, 900f, 230f)
            glow(warm, 1060f, 630f, 710f, 400f)
            glow(reflection, 980f, 1350f, 1100f, 290f)
            glow(warm, -120f, 1750f, 715f, 340f)
        }
        drawRect(mesh)
    }
}

private fun DrawScope.glow(brush: Brush, x: Float, y: Float, width: Float, height: Float) {
    withTransform({
        translate(x, y)
        rotate(-28f, Offset.Zero)
        scale(width, height, Offset.Zero)
    }) { drawCircle(brush, 1f, Offset.Zero) }
}
