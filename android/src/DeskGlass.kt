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
import androidx.compose.ui.graphics.BlendMode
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
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

@Immutable
internal class DeskColors(val dark: Boolean) {
    val ink = if (dark) Color(0xFFF4F4F6) else Color(0xFF1A1A20)
    val sub = if (dark) Color(0xFFCDD3DF) else Color(0xFF364053)
    val line = if (dark) Color(0xFF34353C) else Color(0xFFE0E0E4)
    val card = if (dark) Color(0xFF212227) else Color.White
    val slot = if (dark) Color(0xFF2C2D33) else Color(0xFFF3F3F6)
    val tint = if (dark) Color(0xFF3D291E) else Color(0xFFFFF2E6)
    val accent = if (dark) Color(0xFFFFC38E) else Color(0xFF813000)
    val blue = if (dark) Color(0xFF78BCFF) else Color(0xFF2973C9)
    val red = if (dark) Color(0xFFFF787F) else Color(0xFFB32235)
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

internal enum class GlassLevel(val blur: Dp, val rim: Dp, val bend: Dp) {
    Panel(1.6.dp, 14.dp, 28.dp),
    Dialog(5.dp, 18.dp, 38.dp),
    Toast(4.dp, 10.dp, 21.dp),
    Control(1.dp, 8.dp, 13.dp),
}

@Composable
internal fun GlassPane(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    level: GlassLevel = GlassLevel.Panel,
    controls: Boolean = level == GlassLevel.Dialog || level == GlassLevel.Toast,
    content: @Composable BoxScope.() -> Unit,
) {
    // Backdrop 导出的底面不含子节点，内层玻璃不会把文字和图标一起折射。
    val surface = if (controls && glassEnabled) rememberLayerBackdrop() else null
    Box(modifier.glass(radius, level, export = surface)) {
        if (surface == null) content()
        else CompositionLocalProvider(LocalBackdrop provides surface) { content() }
    }
}

@Composable
internal fun Modifier.glassKey(radius: Dp, tint: Color = Color.Transparent): Modifier =
    glass(radius, GlassLevel.Control, tint)

@Composable
private fun Modifier.glass(
    radius: Dp,
    level: GlassLevel,
    tint: Color = Color.Transparent,
    export: LayerBackdrop? = null,
): Modifier {
    val colors = palette
    val source = LocalBackdrop.current
    val shape = remember(radius) { RoundedCornerShape(radius) }
    val control = level == GlassLevel.Control
    if (source == null) {
        return border(1.dp, colors.line, shape).clip(shape)
            .background(if (control) colors.slot else colors.card).background(tint)
    }
    val dark = colors.dark
    val coat = when {
        tint != Color.Transparent -> tint.copy(alpha = tint.alpha.coerceAtMost(.92f))
        control -> if (dark) Color(0x16FFFFFF) else Color(0x4AFFFFFF)
        level == GlassLevel.Dialog || level == GlassLevel.Toast -> if (dark) Color(0x6521232B) else Color(0x59F8FBFF)
        dark -> Color(0x4024262B)
        else -> Color(0x39F9FBFF)
    }
    val polish = remember(dark, tint) {
        val reflection = if (dark || tint != Color.Transparent) Color(0x27FFFFFF) else Color(0x72FFFFFF)
        Brush.linearGradient(
            0f to reflection,
            .34f to Color(0x06FFFFFF),
            .72f to Color(0x09242F43),
            1f to Color(0x1DFFFFFF),
        )
    }
    val edge = remember(dark, level) {
        Highlight(
            width = if (control) .7.dp else 1.1.dp,
            blurRadius = .32.dp,
            style = HighlightStyle.Default(
                color = Color.White.copy(alpha = if (dark) .63f else .94f),
                angle = 56f, falloff = 1.8f,
            ),
        )
    }
    val shade = remember(level, dark) {
        when (level) {
            GlassLevel.Dialog -> Shadow(16.dp, DpOffset(0.dp, 8.dp), if (dark) Color(0x85000000) else Color(0x58202A3B))
            GlassLevel.Toast -> Shadow(10.dp, DpOffset(0.dp, 4.dp), Color(0x66141C2A))
            GlassLevel.Panel -> Shadow(8.dp, DpOffset(0.dp, 4.dp), if (dark) Color(0x68000000) else Color(0x44404C60))
            GlassLevel.Control -> Shadow(3.dp, DpOffset(0.dp, 1.5.dp), Color(0x2A101825))
        }
    }
    val inner = remember(dark) {
        InnerShadow(3.dp, DpOffset(0.dp, (-2).dp), if (dark) Color(0x77000000) else Color(0x723D516E))
    }
    return drawBackdrop(
        backdrop = source,
        shape = { shape },
        effects = {
            blur(level.blur.toPx())
            colorControls(saturation = if (control) 1f else 1.12f)
            lens(level.rim.toPx(), level.bend.toPx(), depthEffect = true, chromaticAberration = !control)
        },
        highlight = { edge },
        shadow = { shade },
        innerShadow = if (control) null else ({ inner }),
        exportedBackdrop = export,
        onDrawBackdrop = { draw ->
            draw()
            // 只在已柔化首页的对话框透出下层轮廓，顶部提示要盖住导航文字。
            if (level == GlassLevel.Dialog) drawRect(Color.White, alpha = .74f, blendMode = BlendMode.DstIn)
        },
        onDrawSurface = {
            drawRect(coat)
            drawRect(polish)
        },
    )
}

private fun Modifier.mesh(dark: Boolean) = drawWithCache {
    val base = Brush.linearGradient(
        if (dark) listOf(Color(0xFF19191C), Color(0xFF101013), Color(0xFF1B1C21), Color(0xFF0B0B0D))
        else listOf(Color(0xFFE4E9F0), Color(0xFFAAB5C3), Color(0xFFE4E9EF), Color(0xFFACB6C4)),
        start = Offset(50f, 0f),
        end = Offset(950f, 2000f),
    )
    val reflection = Brush.radialGradient(
        if (dark) listOf(Color(0x90747781), Color(0x603A3A43), Color(0x00393844))
        else listOf(Color.White, Color(0xCBFFFFFF), Color(0x00F3F7FF)),
        center = Offset.Zero,
        radius = 1f,
    )
    val warm = Brush.radialGradient(
        listOf(if (dark) Color(0x77944923) else Color(0xABFFAB75), Color(0x00F4823E)),
        center = Offset.Zero,
        radius = 1f,
    )
    val satin = Brush.linearGradient(
        0f to Color.Transparent,
        .12f to Color(0x87FFFFFF),
        .26f to Color(0x09FFFFFF),
        .33f to Color(0x58738198),
        .38f to Color(0x95FFFFFF),
        .5f to Color(0x00FFFFFF),
        .59f to Color(0x407084A3),
        .66f to Color(0x8FFFFFFF),
        .8f to Color(0x15FFFFFF),
        1f to Color(0x3081899F),
        start = Offset.Zero, end = Offset(890f, 2000f),
    )
    val pitch = 5.dp.roundToPx()
    val tile = ImageBitmap(pitch, pitch)
    val center = Offset(pitch * 0.5f, pitch * 0.5f)
    val paint = Paint()
    with(Canvas(tile)) {
        paint.color = if (dark) Color(0x18FFFFFF) else Color(0x80FFFFFF)
        drawCircle(center + Offset(0f, pitch * 0.07f), pitch * 0.145f, paint)
        paint.color = if (dark) Color(0x85060608) else Color(0x30364557)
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
            drawRect(satin, size = Size(1000f, 2000f), alpha = if (dark) .07f else .82f)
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
