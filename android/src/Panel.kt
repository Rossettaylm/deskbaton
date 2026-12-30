package org.deskbaton.irprobe

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.deskbaton.irprobe.Remote.Key

@Composable
internal fun HomeScreen(state: HomeState, actions: HomeActions) {
    val height = LocalConfiguration.current.screenHeightDp
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val narrow = maxWidth < 360.dp
        val compact = maxWidth < 390.dp
        val tall = !narrow && height >= 800
        val margin = if (narrow) 14.dp else 18.dp
        Column(
            Modifier.widthIn(max = 444.dp + margin * 2).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = margin, vertical = 14.dp),
        ) {
            Header(state, narrow, actions::devices)
            Spacer(Modifier.weight(0.12f))
            SceneSection(state, actions, compact, tall)
            Spacer(Modifier.weight(0.22f))
            SpeakerDeck(state, actions, narrow, tall, (height / 7).coerceIn(86, 146).dp)
            Spacer(Modifier.weight(0.66f))
        }
    }
}

@Composable
private fun Modifier.action(description: String, enabled: Boolean = true, onClick: () -> Unit) =
    clickable(
        interactionSource = null,
        indication = ripple(color = palette.ORANGE),
        role = Role.Button,
        enabled = enabled,
        onClick = onClick,
    ).clearAndSetSemantics { contentDescription = description }

@Composable
private fun Label(
    text: String,
    size: Int,
    color: Color,
    modifier: Modifier = Modifier,
    bold: Boolean = false,
    centered: Boolean = false,
    fit: Boolean = false,
) {
    val minSize = with(LocalDensity.current) { 11.dp.toSp() }
    BasicText(
        text,
        modifier,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            lineBreak = LineBreak.Heading,
        ),
        maxLines = if (fit) 1 else Int.MAX_VALUE,
        autoSize = if (fit && minSize < size.sp) TextAutoSize.StepBased(minSize, size.sp) else null,
    )
}

@Composable
private fun Header(state: HomeState, narrow: Boolean, devices: () -> Unit) {
    val colors = palette
    Row(verticalAlignment = Alignment.CenterVertically) {
        DeskIcon(R.drawable.baton, 32.dp)
        BasicText(
            "DeskBaton",
            Modifier.weight(1f).padding(start = 8.dp),
            style = TextStyle(
                fontSize = if (narrow) 18.sp else 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.035).em,
                color = colors.ink,
            ),
        )
        Box {
            GlassPane(Modifier.size(48.dp), radius = 24.dp) {
                Box(
                    Modifier.fillMaxSize().action("设备与联动，${state.badge}", onClick = devices),
                    contentAlignment = Alignment.Center,
                ) {
                    DeskIcon(R.drawable.devices, 24.dp, colors.ink)
                }
            }
            if (state.badgeTone != Tone.SUB) {
                val lamp = when {
                    state.badgeTone == Tone.ACCENT -> colors.ORANGE
                    colors.dark -> Color(0xFF67C996)
                    else -> Color(0xFF36976C)
                }
                Spacer(
                    Modifier.align(Alignment.TopEnd).padding(3.dp).size(10.dp)
                        .background(lamp, CircleShape).border(0.9.dp, colors.card, CircleShape)
                )
            }
        }
    }
}

private enum class Scene(val platform: String, val title: String, val icon: Int) {
    MAC("macos", "Mac", R.drawable.mac),
    WIN("windows", "Windows", R.drawable.win),
    GAME("game", "Switch", R.drawable.switch_logo);

    fun color(colors: DeskColors) = when (this) {
        MAC -> colors.ink
        WIN -> colors.blue
        GAME -> colors.red
    }
}

@Composable
private fun SceneSection(state: HomeState, actions: HomeActions, compact: Boolean, tall: Boolean) {
    val colors = palette
    val monitor = when (state.holder) {
        "macos" -> "P275MV · USB-C"
        "windows" -> "P275MV · DP"
        else -> ""
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label("桌面场景", 16, colors.ink, Modifier.weight(1f).semantics { heading() }, bold = true)
        if (monitor.isNotEmpty()) Label(monitor, 12, colors.sub)
    }
    val game = CardState(
        state.canGame,
        if (state.irError == null) "HDMI 1 · LINE 2" else "仅 HDMI 1",
        state.gameInfo,
    )
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val tile = Modifier.weight(1f).fillMaxHeight()
        SceneCard(Scene.MAC, state.mac, actions, compact, tall, tile)
        SceneCard(Scene.WIN, state.win, actions, compact, tall, tile)
        SceneCard(Scene.GAME, game, actions, compact, tall, tile)
    }
    if (state.message.isNotEmpty()) {
        Label(
            state.message, 13, colors.accent,
            Modifier.fillMaxWidth().padding(top = 9.dp)
                .background(colors.tint, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun SceneCard(
    scene: Scene,
    state: CardState,
    actions: HomeActions,
    compact: Boolean,
    tall: Boolean,
    modifier: Modifier,
) {
    val colors = palette
    val shape = RoundedCornerShape(22.dp)
    val frame = if (state.current) modifier.border(1.dp, colors.ORANGE, shape) else modifier
    val fill = when {
        !state.current -> Color.Transparent
        !glassEnabled -> colors.tint
        colors.dark -> Color(0x83853408)
        else -> Color(0x56FFAB59)
    }
    val split = state.power != null
    val footer = state.power ?: if (scene == Scene.GAME) {
        PowerState(R.drawable.arrow, "切换", state.enabled)
    } else {
        PowerState(R.drawable.plus, "去配对", state.enabled)
    }
    val summary = "${scene.title}，${state.detail}，${state.status}"
    // 未配对和游戏场景整卡只有一个操作，已配对的电源键有独立焦点。
    val primary = Modifier.action(if (split) summary else "$summary，${footer.label}", state.enabled) {
        actions.scene(scene.platform)
    }
    GlassPane(frame) {
        Column(
            Modifier.fillMaxSize().background(fill, shape)
                .then(if (split) Modifier else primary).padding(1.dp)
        ) {
            SceneBody(
                scene, state, compact, tall,
                Modifier.fillMaxWidth().weight(1f).then(if (split) primary else Modifier),
            )
            val rule = when {
                !glassEnabled -> colors.line
                colors.dark -> Color(0x30FFFFFF)
                else -> Color(0x281A2038)
            }
            Spacer(Modifier.padding(horizontal = 10.dp).fillMaxWidth().height(1.dp).background(rule))
            val tap = if (split) {
                Modifier.action("${scene.title}，${footer.label}", footer.enabled) { actions.power(scene.platform) }
            } else Modifier
            val color = when {
                !footer.enabled -> colors.sub
                split -> colors.ink
                else -> colors.accent
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).then(tap)
                    .alpha(if (footer.enabled) 1f else 0.65f)
                    .padding(horizontal = 2.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                DeskIcon(footer.icon, 16.dp, color)
                Spacer(Modifier.width(4.dp))
                Label(footer.label, if (compact) 13 else 14, color, bold = true, centered = true)
            }
        }
    }
}

@Composable
private fun SceneBody(
    scene: Scene,
    state: CardState,
    compact: Boolean,
    tall: Boolean,
    modifier: Modifier,
) {
    val colors = palette
    val active = state.current || state.enabled
    val size = if (compact) 11 else 12
    Column(
        modifier.padding(horizontal = if (compact) 4.dp else 8.dp)
            .padding(top = if (tall) 16.dp else 12.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            DeskIcon(
                scene.icon, if (tall) 32.dp else 28.dp, scene.color(colors),
                Modifier.alpha(if (active) 1f else 0.55f),
            )
            if (state.current) {
                DeskIcon(
                    R.drawable.tick, 12.dp, colors.ON,
                    Modifier.align(Alignment.TopEnd).background(colors.ORANGE, CircleShape).padding(2.dp),
                )
            }
        }
        Box(Modifier.padding(top = 12.dp).heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
            Label(
                scene.title, if (compact) 16 else 18, if (active) colors.ink else colors.sub,
                bold = true, centered = true, fit = true,
            )
        }
        val line = Modifier.padding(top = 4.dp).heightIn(min = 18.dp)
        Box(line, contentAlignment = Alignment.Center) {
            Label(state.detail, size, colors.sub, centered = true)
        }
        Box(line, contentAlignment = Alignment.Center) {
            Label(state.status, size, colors.tone(state.tone), centered = true)
        }
    }
}

@Composable
private fun SpeakerDeck(
    state: HomeState,
    actions: HomeActions,
    narrow: Boolean,
    tall: Boolean,
    pictureHeight: Dp,
) {
    val colors = palette
    val inset = when {
        narrow -> 11.dp
        tall -> 18.dp
        else -> 14.dp
    }
    GlassPane(Modifier.fillMaxWidth().padding(top = 16.dp), radius = 26.dp) {
        Column(Modifier.fillMaxWidth().padding(inset)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("漫步者 R1700BT+", if (narrow) 14 else 15, colors.ink, bold = true)
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        DeskIcon(R.drawable.signal, 14.dp, colors.sub)
                        Spacer(Modifier.width(4.dp))
                        Label(state.target, if (narrow) 11 else 12, colors.sub)
                    }
                }
                SyncButton(state, narrow, actions::sync)
            }
            Stereo(
                state.speaker, state.irError == null, narrow,
                Modifier.fillMaxWidth().height(pictureHeight),
            )
            if (state.irError == null) {
                SpeakerKeys(actions, narrow, tall)
            } else {
                Label(
                    "${state.irError}，请用原遥控器操作音箱。", 13, colors.sub,
                    Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SyncButton(state: HomeState, narrow: Boolean, sync: () -> Unit) {
    val colors = palette
    val pending = state.badgeTone == Tone.ACCENT
    val color = if (pending) colors.ON else colors.ink
    val status = if (state.checking) "正在复核当前画面" else state.target
    val surface = if (pending) Modifier.background(colors.ORANGE, CircleShape) else Modifier.glassKey(20.dp)
    val spin = if (state.checking) {
        val rotation = rememberInfiniteTransition(label = "同步复核").animateFloat(
            0f, 360f,
            infiniteRepeatable(tween(900, easing = LinearEasing), initialStartOffset = StartOffset(350)),
            label = "旋转",
        )
        Modifier.graphicsLayer { rotationZ = rotation.value }
    } else Modifier
    Box(
        Modifier.heightIn(min = 48.dp).alpha(if (state.canSync || state.checking) 1f else 0.48f)
            .clip(CircleShape).action("同步音箱，$status", state.canSync, sync),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            surface.padding(horizontal = if (narrow) 7.dp else 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DeskIcon(R.drawable.sync, 16.dp, color, spin)
            Spacer(Modifier.width(4.dp))
            Label("同步音箱", if (narrow) 12 else 13, color, bold = true)
        }
    }
}

@Composable
private fun SpeakerKeys(actions: HomeActions, narrow: Boolean, tall: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 5.dp else 8.dp),
    ) {
        val source = Modifier.weight(1f).heightIn(min = 59.dp).glassKey(18.dp)
        SourceKey(Key.LINE1, Scene.WIN, narrow, actions, source)
        SourceKey(Key.LINE2, Scene.GAME, narrow, actions, source)
        SourceKey(Key.BLUETOOTH, Scene.MAC, narrow, actions, source)
    }
    Row(
        Modifier.fillMaxWidth().padding(top = if (tall) 16.dp else 11.dp)
            .glassKey(32.dp).padding(4.dp)
    ) {
        val step = Modifier.weight(1f).height(50.dp).clip(CircleShape)
        Box(step.action("降低音箱音量") { actions.press(Key.DOWN) }, contentAlignment = Alignment.Center) {
            DeskIcon(R.drawable.minus, 34.dp, palette.ink)
        }
        Box(
            Modifier.size(50.dp).glassKey(26.dp).action("音箱静音或恢复") { actions.press(Key.MUTE) },
            contentAlignment = Alignment.Center,
        ) {
            DeskIcon(R.drawable.mute, 26.dp, palette.ink)
        }
        Box(step.action("提高音箱音量") { actions.press(Key.UP) }, contentAlignment = Alignment.Center) {
            DeskIcon(R.drawable.plus, 34.dp, palette.ink)
        }
    }
}

@Composable
private fun SourceKey(key: Key, scene: Scene, narrow: Boolean, actions: HomeActions, modifier: Modifier) {
    Row(
        modifier.action("只切音箱到${key.label}，${key.device}") { actions.press(key) }.padding(4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeskIcon(scene.icon, 14.dp, scene.color(palette))
        Spacer(Modifier.width(4.dp))
        Label(key.label, if (narrow) 12 else 14, palette.ink, bold = true, centered = true, fit = true)
    }
}
