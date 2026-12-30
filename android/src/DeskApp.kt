package org.deskbaton.irprobe

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

// 相同的提示也要重新计时。
internal class ToastEvent(val message: Feedback)

@Composable
internal fun DeskApp(
    home: HomeState,
    actions: HomeActions,
    computers: Connections,
    toast: ToastEvent?,
    expire: (ToastEvent) -> Unit,
) {
    val colors = palette
    val scheme = if (colors.dark) darkColorScheme(primary = colors.accent) else lightColorScheme(primary = colors.accent)
    MaterialTheme(colorScheme = scheme) {
        val page = computers.page
        GlassRoot(Modifier.fillMaxSize()) {
            HomeScreen(home, actions)
            if (page == null && toast != null) DeskToast(toast, expire)
        }
        if (page != null) {
            key(page::class) {
                DeviceWindow(page, computers, home, toast, expire)
            }
        }
    }
}

@Composable
private fun DeviceWindow(
    page: Page, computers: Connections, home: HomeState, toast: ToastEvent?, expire: (ToastEvent) -> Unit,
) {
    val sheet = page is Page.Devices
    val cancelable = page !is Page.Pairing
    Dialog(
        onDismissRequest = { if (cancelable) computers.dismiss() },
        properties = DialogProperties(
            dismissOnBackPress = cancelable, dismissOnClickOutside = cancelable,
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (cancelable) {
                Spacer(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { computers.dismiss() } })
            }
            val compact = LocalConfiguration.current.screenWidthDp < 360
            val margin = if (sheet) 0.dp else if (compact) 14.dp else 20.dp
            val inset = if (sheet) 18.dp else if (compact) 16.dp else 20.dp
            GlassRoot(
                Modifier.align(if (sheet) Alignment.BottomCenter else Alignment.Center)
                    .safeDrawingPadding().padding(horizontal = margin)
                    .widthIn(max = if (sheet) 480.dp else 400.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp)),
            ) {
                GlassPane(Modifier.fillMaxWidth(), radius = 24.dp, overlay = true) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = inset, vertical = if (LocalConfiguration.current.screenHeightDp < 400) 12.dp else inset),
                    ) {
                        DevicePage(page, computers, home)
                    }
                }
            }
            if (toast != null) DeskToast(toast, expire)
        }
    }
}

@Composable
private fun BoxScope.DeskToast(event: ToastEvent, expire: (ToastEvent) -> Unit) {
    val message = event.message
    val minimum = message.duration().toLong()
    val duration = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        minimum, containsIcons = true, containsText = true, containsControls = false,
    ) ?: minimum
    LaunchedEffect(event, duration) {
        delay(duration)
        expire(event)
    }
    val colors = palette
    val (icon, foreground, background) = when (message.kind) {
        Feedback.Kind.ERROR -> Triple(R.drawable.alert, colors.red, colors.red.copy(alpha = .15f))
        Feedback.Kind.SUCCESS -> Triple(R.drawable.tick, colors.ON, colors.ORANGE)
        else -> Triple(R.drawable.guide, colors.accent, colors.tint)
    }
    val compact = LocalConfiguration.current.screenHeightDp < 800
    GlassRoot(
        Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(horizontal = 10.dp, vertical = 6.dp)
            .widthIn(max = 375.dp).clip(RoundedCornerShape(22.dp))
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        GlassPane(overlay = true) {
            Row(
                Modifier.padding(start = 14.dp, end = 18.dp).padding(vertical = if (compact) 7.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(32.dp).background(background, CircleShape), contentAlignment = Alignment.Center) {
                    DeskIcon(icon, 20.dp, foreground)
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f, fill = false)) {
                    Text(message.title, color = colors.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (message.detail.isNotEmpty()) {
                        Spacer(Modifier.height(if (compact) 2.dp else 4.dp))
                        Text(message.detail, color = colors.sub, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
    }
}
