package org.deskbaton.irprobe

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun DevicePage(page: Page, computers: Connections, home: HomeState) {
    when (page) {
        is Page.Devices -> Devices(page, computers, home)
        is Page.Detail -> Detail(page, computers)
        is Page.About -> About(page, computers)
        is Page.Pairing -> Pairing(page, computers)
        Page.Address -> AddressForm(computers)
        is Page.Sleep -> {
            Header(R.drawable.sleep, "让 ${page.pc.label()} 睡眠？", page.pc.name)
            Message("只让这台电脑睡眠，画面可能消失。\n不会主动切屏或切换音箱。")
            if (!page.canWake) Message("未保存唤醒地址，之后可能需要手动唤醒。", warning = true)
            Actions(computers::dismiss, "睡眠") {
                if (computers.page === page) {
                    computers.dismiss()
                    page.confirm()
                }
            }
        }
        is Page.Forget -> {
            Header(R.drawable.unlink, "解除配对？", page.pc.name, danger = true)
            if (page.connected) {
                Message("手机和电脑都会删除配对记录。\n再次连接需要重新配对。")
            } else {
                Message("电脑离线，只能删除手机上的配对记录。请在这台电脑的设备管理中解除原有授权。", warning = true)
            }
            Actions(computers::dismiss, "解除配对", danger = true) { computers.forget(page) }
        }
    }
}

private val Computer.icon get() = if (platform == "macos") R.drawable.mac else R.drawable.win

@Composable
private fun Devices(page: Page.Devices, computers: Connections, home: HomeState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("设备与联动", Modifier.semantics { heading() }, color = palette.ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text(home.badge, color = palette.tone(home.badgeTone), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
        Close(computers::dismiss)
    }
    if (page.known.isNotEmpty()) {
        Group("已配对") {
            for ((pc, status) in page.known) Entry(pc.icon, pc.name, status) { computers.detail(pc) }
        }
    }
    if (page.nearby.isNotEmpty()) {
        Group("附近的电脑") {
            for (pc in page.nearby) Entry(R.drawable.plus, pc.name, "配对 · ${pc.address}") { computers.pair(pc) }
        }
    }
    Group("工具") {
        Entry(R.drawable.plus, "按地址添加电脑", click = computers::manual)
        Entry(R.drawable.sync, "刷新画面归属", click = computers::refresh)
        Entry(R.drawable.guide, "接线与独立控制", click = computers::about)
    }
}

@Composable
private fun Detail(page: Page.Detail, computers: Connections) {
    val pc = page.pc
    Header(pc.icon, pc.name, "${pc.label()} · ${pc.address}")
    val stacked = LocalConfiguration.current.run { fontScale > if (screenWidthDp < 360) 1.15f else 1.4f }
    Group {
        for ((title, value) in page.fields) {
            val modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp)
            if (stacked) {
                Column(modifier) {
                    Text(title, color = palette.sub, fontSize = 12.sp)
                    Text(value, color = palette.ink, fontSize = 14.sp)
                }
            } else {
                Row(modifier) {
                    Text(title, color = palette.sub, fontSize = 13.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(value, Modifier.weight(1f), color = palette.ink, fontSize = 14.sp, textAlign = TextAlign.End)
                }
            }
        }
    }
    Fingerprint(pc.id)
    Actions(computers::devices, "重新连接", back = "返回") { computers.restart(pc) }
    Action("解除配对", Modifier.fillMaxWidth().padding(top = 8.dp), Color.Transparent, palette.red) {
        computers.unpair(pc)
    }
}

@Composable
private fun About(page: Page.About, computers: Connections) {
    Header(R.drawable.guide, "接线与独立控制", close = computers::dismiss)
    Group {
        Entry(R.drawable.mac, "Mac", "USB-C  ·  蓝牙")
        Entry(R.drawable.win, "Windows", "DP  ·  光纤转 LINE\u00A01")
        Entry(R.drawable.switch_logo, "Switch", "HDMI\u00A01  ·  3.5\u00A0mm 转 LINE\u00A02")
    }
    Message("点电脑联动画面和音箱，音源和音量可单独控制。")
    Message("先用手柄唤醒 Switch，再点「Switch」。返回时先点电脑，再让 Switch 休眠。若未自动返回，用显示器按键选源。")
    for (pc in page.wakeable) {
        Action("只唤醒 ${pc.label()}", Modifier.fillMaxWidth().padding(top = 10.dp), palette.tint.copy(alpha = .6f), palette.accent) {
            computers.wakeOnly(pc)
        }
    }
    if (page.wakeable.isEmpty()) Message("在电脑上开启「允许手机唤醒本机」并连接一次，即可单独唤醒电脑。", warning = true)
}

@Composable
private fun Pairing(page: Page.Pairing, computers: Connections) {
    val compare = page.fingerprint.isNotEmpty()
    val title = when {
        compare -> "核对配对码"
        page.code.isEmpty() -> "正在核对电脑身份"
        else -> "等待电脑确认"
    }
    Header(if (compare) R.drawable.devices else 0, title, page.name)
    if (page.code.isNotEmpty()) {
        Text(page.code,
            Modifier.fillMaxWidth().padding(top = 18.dp).glassKey(15.dp, palette.tint.copy(alpha = .65f))
                .padding(vertical = 14.dp).clearAndSetSemantics { contentDescription = "配对码 " + page.code.toList().joinToString(" ") },
            color = palette.accent, textAlign = TextAlign.Center, fontSize = 29.sp, lineHeight = 38.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 2.sp, fontFamily = FontFamily.Monospace)
    }
    if (compare) {
        Message("请核对电脑上的六位数字。\n两边一致后，在电脑和手机上分别确认。")
        Fingerprint(page.fingerprint)
        Actions(computers::cancelPair, "一致，配对") { computers.acceptPair(page) }
    } else {
        Action("取消", Modifier.padding(top = 20.dp).fillMaxWidth(), Color.Transparent, palette.ink, computers::cancelPair)
    }
}

@Composable
private fun AddressField(
    value: String,
    change: (String) -> Unit,
    modifier: Modifier,
    label: String,
    hint: String,
    invalid: Boolean,
    options: KeyboardOptions,
    actions: KeyboardActions,
) {
    val colors = palette
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ring = when {
        invalid -> colors.red
        focused -> if (colors.dark) colors.ORANGE else Color(0xFFC04D08)
        else -> Color.Transparent
    }
    val shape = RoundedCornerShape(15.dp)
    TextField(
        value, change, modifier.border(1.5.dp, ring, shape).glassKey(15.dp),
        label = { Text(label, fontSize = 12.sp) }, placeholder = { Text(hint) },
        isError = invalid, singleLine = true, shape = shape, interactionSource = interaction,
        keyboardOptions = options, keyboardActions = actions,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            errorContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
            focusedTextColor = colors.ink, unfocusedTextColor = colors.ink, errorTextColor = colors.ink,
            unfocusedLabelColor = colors.sub, focusedLabelColor = colors.accent, errorLabelColor = colors.red,
            focusedPlaceholderColor = colors.sub, errorPlaceholderColor = colors.sub,
        ),
    )
}

@Composable
private fun AddressForm(computers: Connections) {
    Header(R.drawable.plus, "添加电脑", "请输入同一局域网内的电脑地址")
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    var ip by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val submit = {
        val target = Wire.manualAddress(ip.trim() + if (port.isBlank()) "" else ":${port.trim()}")
        if (target == null) invalid = true else computers.connectAddress(target)
    }
    val addressField: @Composable (Modifier) -> Unit = { modifier ->
        AddressField(
            ip, { ip = it; invalid = false }, modifier.focusRequester(focus),
            "局域网 IPv4", "192.168.1.10", invalid,
            KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            KeyboardActions(onNext = { manager.moveFocus(FocusDirection.Next) }),
        )
    }
    val portField: @Composable (Modifier) -> Unit = { modifier ->
        AddressField(
            port, { port = it; invalid = false }, modifier,
            "端口（可选）", "47800", invalid,
            KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
            KeyboardActions(onGo = { submit() }),
        )
    }
    Spacer(Modifier.height(16.dp))
    if (LocalConfiguration.current.fontScale > 1.15f || LocalConfiguration.current.screenWidthDp < 360) {
        addressField(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        portField(Modifier.fillMaxWidth())
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            addressField(Modifier.weight(1.7f))
            portField(Modifier.weight(1f))
        }
    }
    if (invalid) {
        Text("请检查局域网 IPv4 和端口（1–65535）", Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.red, fontSize = 13.sp)
    }
    Actions(computers::dismiss, "连接", accept = submit)
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun Header(icon: Int, title: String, subtitle: String = "", danger: Boolean = false, close: (() -> Unit)? = null) {
    val colors = palette
    Row(verticalAlignment = Alignment.CenterVertically) {
        val fill = if (danger) colors.red else colors.ORANGE
        Box(Modifier.size(44.dp).glassKey(15.dp, fill), contentAlignment = Alignment.Center) {
            if (icon == 0) CircularProgressIndicator(Modifier.size(23.dp), color = colors.ON, strokeWidth = 2.dp)
            else DeskIcon(icon, 24.dp, if (danger && !colors.dark) Color.White else colors.ON)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val compact = close != null && LocalConfiguration.current.screenWidthDp < 360
            Text(title, Modifier.semantics { heading() }, color = colors.ink, fontWeight = FontWeight.Bold,
                fontSize = if (compact) 18.sp else 20.sp, style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading))
            if (subtitle.isNotEmpty()) Text(subtitle, color = colors.sub, fontSize = 13.sp)
        }
        if (close != null) Close(close)
    }
}

@Composable
private fun Close(close: () -> Unit) {
    Box(Modifier.size(48.dp).glassKey(24.dp)
        .clickable(role = Role.Button, onClick = close).semantics { contentDescription = "关闭" },
        contentAlignment = Alignment.Center) {
        DeskIcon(R.drawable.close, 20.dp, palette.sub)
    }
}

@Composable
private fun Group(title: String = "", content: @Composable ColumnScope.() -> Unit) {
    val colors = palette
    Spacer(Modifier.height(16.dp))
    if (title.isNotEmpty()) Text(title, Modifier.padding(bottom = 6.dp), color = colors.sub, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    Column(Modifier.fillMaxWidth().glassKey(18.dp), content = content)
}

@Composable
private fun Entry(icon: Int, title: String, detail: String = "", click: (() -> Unit)? = null) {
    val colors = palette
    val tint = when (icon) {
        R.drawable.win -> colors.blue
        R.drawable.switch_logo -> colors.red
        else -> colors.ink
    }
    val touch = if (click == null) Modifier else Modifier.clickable(role = Role.Button, onClick = click)
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).then(touch).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DeskIcon(icon, 21.dp, tint)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 21.sp)
            if (detail.isNotEmpty()) Text(detail, color = colors.sub, fontSize = 13.sp, lineHeight = 18.sp,
                style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading))
        }
        if (click != null) DeskIcon(R.drawable.arrow, 15.dp, colors.sub)
    }
}

@Composable
private fun Fingerprint(value: String) {
    Text(if (value.length == 64) "电脑指纹" else "电脑指纹前 12 位", Modifier.padding(top = 18.dp), color = palette.sub, fontSize = 12.sp)
    Text(value.chunked(4).joinToString(" "), Modifier.padding(top = 5.dp), color = palette.sub,
        fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun Message(value: String, warning: Boolean = false) {
    val style = if (warning) Modifier.glassKey(14.dp, palette.tint.copy(alpha = .65f)).padding(12.dp) else Modifier
    Text(value, Modifier.fillMaxWidth().padding(top = 14.dp).then(style),
        color = if (warning) palette.accent else palette.ink, fontSize = 15.sp, lineHeight = 22.sp,
        style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading))
}

@Composable
private fun Action(text: String, modifier: Modifier, fill: Color, ink: Color, click: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).glassKey(16.dp, fill)
        .clickable(role = Role.Button, onClick = click).padding(8.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 15.sp, color = ink, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Actions(cancel: () -> Unit, ok: String, back: String = "取消", danger: Boolean = false, accept: () -> Unit) {
    val colors = palette
    val primary = if (danger) colors.red else colors.ORANGE
    val primaryInk = if (danger && !colors.dark) Color.White else colors.ON
    Spacer(Modifier.height(20.dp))
    if (LocalConfiguration.current.fontScale > 1.3f) {
        Action(ok, Modifier.fillMaxWidth(), primary, primaryInk, accept)
        Spacer(Modifier.height(8.dp))
        Action(back, Modifier.fillMaxWidth(), Color.Transparent, colors.ink, cancel)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Action(back, Modifier.weight(1f), Color.Transparent, colors.ink, cancel)
            Action(ok, Modifier.weight(1f), primary, primaryInk, accept)
        }
    }
}
