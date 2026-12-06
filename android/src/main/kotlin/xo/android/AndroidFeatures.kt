package xo.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.OmnicronNode
import xo.core.clipboard.ClipboardAccess
import xo.core.clipboard.ClipboardPeer
import xo.core.remote.ControlTarget
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.screen.DisplayInfo
import xo.core.screen.ScreenTarget
import xo.core.service.Feature
import kotlin.math.abs
import kotlin.math.roundToInt

private val Accent = Color(0xFF7C9CFF)
private val Ok = Color(0xFF4ADE80)
private val Warn = Color(0xFFFBBF24)
private val Muted = Color(0xFF8B93A7)

/**
 * The phone's clipboard. Android only lets the app read it while the app is on screen, so it
 * is checked when X Omnicron gains focus; writing received text works at any time.
 */
class AndroidClipboard(private val context: Context) : ClipboardAccess {
    private val cm = context.getSystemService(ClipboardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var seenStamp = -1L

    /** True if the clipboard changed since the last check (reads only the description: no "pasted" notice). */
    fun changedSinceLastCheck(): Boolean {
        val stamp = cm?.primaryClipDescription?.timestamp ?: return false
        if (stamp == seenStamp) return false
        seenStamp = stamp
        return true
    }

    override fun read(): String? = runCatching { cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull()

    override fun write(text: String) {
        main.post {
            cm?.setPrimaryClip(ClipData.newPlainText("X Omnicron", text))
            seenStamp = cm?.primaryClipDescription?.timestamp ?: seenStamp
        }
    }
}

/** Switches that stay clearly visible when off on the dark cards. */
@Composable
fun xoSwitchColors() = androidx.compose.material3.SwitchDefaults.colors(
    checkedThumbColor = Color(0xFF0B1020),
    checkedTrackColor = Accent,
    uncheckedThumbColor = Color(0xFFB3BACB),
    uncheckedTrackColor = Color(0xFF2A3147),
    uncheckedBorderColor = Muted,
)

/** Clipboard and remote-control controls on a trusted device's card. */
@Composable
fun PhoneFeatureSection(
    d: DeviceView,
    node: OmnicronNode,
    clip: ClipboardPeer?,
    target: ControlTarget?,
    screen: ScreenTarget?,
    onSendClipboard: () -> Unit,
    onControl: () -> Unit,
    onShowScreen: (DisplayInfo) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val clipOn = Feature.CLIPBOARD in d.permissions
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Share clipboard", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    when {
                        !clipOn -> "Off"
                        d.status != DeviceStatus.CONNECTED -> "On · works when connected"
                        clip?.enabledThere == false -> "On here · turn it on for this phone on ${d.name} too"
                        clip?.active == true -> "Active · copy here, then open this app (Android only shares the clipboard while the app is open)"
                        else -> "On"
                    },
                    fontSize = 11.sp, color = if (clip?.active == true && clipOn) Ok else Muted,
                )
            }
            Switch(clipOn, onCheckedChange = { node.setPermission(d.id, Feature.CLIPBOARD, it) }, colors = xoSwitchColors())
        }
        if (d.status == DeviceStatus.CONNECTED) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (clipOn && clip?.active == true) OutlinedButton(onClick = onSendClipboard) { Text("Send clipboard") }
                when {
                    target?.usable == true -> Button(onClick = onControl) { Text("Control ${d.name}") }
                    target != null && target.unavailableReason == null ->
                        Text("To control ${d.name} from this phone, turn on \"Allow this phone to control this computer\" on ${d.name}.", fontSize = 11.sp, color = Muted)
                    else -> Unit
                }
            }
            // Second monitor: one button per display of the computer (a virtual display = extended mode).
            when {
                screen?.usable == true -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (disp in screen.displays) {
                        Button(onClick = { onShowScreen(disp) }) {
                            Text(if (disp.virtual) "Extend: ${disp.name}" else if (screen.displays.size == 1) "Show ${d.name}'s screen" else "Show ${disp.name}")
                        }
                    }
                }
                screen != null && screen.unavailableReason == null ->
                    Text("To use this phone as a screen for ${d.name}, turn on \"Let … see this screen\" for this phone on ${d.name}.", fontSize = 11.sp, color = Muted)
                else -> Unit
            }
        }
    }
}

/** Full-screen touchpad, keyboard and shortcuts for controlling a computer. */
@Composable
fun TouchpadScreen(target: ControlTarget?, peerId: String, peerName: String, remote: RemoteControlService, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    DisposableEffect(peerId) {
        remote.setOpen(peerId, true)
        onDispose { remote.setOpen(peerId, false) }
    }
    var sensitivity by remember { mutableFloatStateOf(1.6f) }
    var typed by remember { mutableStateOf(TextFieldValue("")) }
    val haptic = LocalHapticFeedback.current
    val usable = target?.usable == true

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("← Back") }
            Column(Modifier.weight(1f)) {
                Text("Controlling $peerName", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    if (usable) "Move: 1 finger · Click: tap · Right-click: 2-finger tap · Scroll: 2 fingers · Drag: hold, then move" else
                        "$peerName is not accepting control right now (disconnected, or permission turned off there).",
                    fontSize = 11.sp, color = if (usable) Muted else Warn,
                )
            }
        }

        // The pad.
        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF151B2C)).border(1.dp, if (usable) Accent.copy(alpha = 0.5f) else Muted, RoundedCornerShape(18.dp))
                .pointerInput(peerId, usable) {
                    if (!usable) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startedAt = down.uptimeMillis
                        var maxPointers = 1
                        var travel = 0f
                        var dragging = false
                        var remX = 0f
                        var remY = 0f
                        var scrollAcc = 0f
                        var scrollAccX = 0f
                        val slop = viewConfiguration.touchSlop
                        while (true) {
                            val event = withTimeoutOrNull(40) { awaitPointerEvent() }
                            if (event == null) {
                                // Holding still: after a moment, start a drag (left button held).
                                if (!dragging && maxPointers == 1 && travel < slop && android.os.SystemClock.uptimeMillis() - startedAt > 450) {
                                    dragging = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    remote.buttonDown(peerId, MouseButton.LEFT, true)
                                }
                                continue
                            }
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            maxPointers = maxOf(maxPointers, pressed.size)
                            if (pressed.size >= 2 && !dragging) {
                                val dy = pressed.map { it.positionChange().y }.average().toFloat()
                                val dx = pressed.map { it.positionChange().x }.average().toFloat()
                                travel += abs(dx) + abs(dy)
                                scrollAcc += dy
                                scrollAccX += dx
                                val notches = (scrollAcc / 36f).toInt()
                                if (notches != 0) {
                                    remote.scroll(peerId, notches) // Natural scrolling, like the phone itself.
                                    scrollAcc -= notches * 36f
                                }
                                val notchesX = (scrollAccX / 48f).toInt()
                                if (notchesX != 0) {
                                    remote.scroll(peerId, 0, -notchesX)
                                    scrollAccX -= notchesX * 48f
                                }
                            } else if (pressed.size == 1 && maxPointers == 1 || dragging) {
                                val d = pressed.first().positionChange()
                                val dist = abs(d.x) + abs(d.y)
                                travel += dist
                                if (travel > slop || dragging) {
                                    // Pointer acceleration: slow moves are precise, fast moves cross the screen.
                                    val gain = sensitivity * (1f + (dist / 14f).coerceAtMost(2.5f))
                                    remX += d.x * gain
                                    remY += d.y * gain
                                    val mx = remX.roundToInt()
                                    val my = remY.roundToInt()
                                    if (mx != 0 || my != 0) {
                                        remote.move(peerId, mx, my)
                                        remX -= mx
                                        remY -= my
                                    }
                                }
                            }
                            event.changes.forEach { it.consume() }
                        }
                        val duration = android.os.SystemClock.uptimeMillis() - startedAt
                        when {
                            dragging -> remote.buttonDown(peerId, MouseButton.LEFT, false)
                            travel < slop * 1.5f && duration < 350 -> remote.click(peerId, if (maxPointers >= 2) MouseButton.RIGHT else MouseButton.LEFT)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(if (usable) "Touchpad" else "Not available", color = Muted.copy(alpha = 0.5f), fontSize = 14.sp)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { remote.click(peerId, MouseButton.LEFT) }, enabled = usable, modifier = Modifier.weight(1f)) { Text("Left click") }
            OutlinedButton(onClick = { remote.click(peerId, MouseButton.RIGHT) }, enabled = usable, modifier = Modifier.weight(1f)) { Text("Right click") }
        }

        OutlinedTextField(
            value = typed,
            onValueChange = { v ->
                // Live typing: send what was added, backspace what was removed.
                val old = typed.text
                val new = v.text
                when {
                    new.startsWith(old) -> remote.type(peerId, new.substring(old.length))
                    old.startsWith(new) -> repeat(old.length - new.length) { remote.press(peerId, "backspace") }
                    else -> {
                        repeat(old.length) { remote.press(peerId, "backspace") }
                        remote.type(peerId, new)
                    }
                }
                typed = if (v.text.length > 200) TextFieldValue("", TextRange(0)) else v
            },
            enabled = usable,
            singleLine = true,
            label = { Text("Type on $peerName") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { remote.press(peerId, "enter"); typed = TextFieldValue("") }),
            modifier = Modifier.fillMaxWidth(),
        )

        Column(Modifier.height(150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val shortcuts = listOf(
                "Esc" to listOf("esc"), "Tab" to listOf("tab"), "Enter" to listOf("enter"), "⌫" to listOf("backspace"), "Del" to listOf("delete"),
                "←" to listOf("left"), "↑" to listOf("up"), "↓" to listOf("down"), "→" to listOf("right"),
                "Copy" to listOf("ctrl", "c"), "Paste" to listOf("ctrl", "v"), "Cut" to listOf("ctrl", "x"), "Undo" to listOf("ctrl", "z"),
                "Select all" to listOf("ctrl", "a"), "Alt+Tab" to listOf("alt", "tab"), "Start" to listOf("win"), "Desktop" to listOf("win", "d"),
                "Task view" to listOf("win", "tab"), "Close window" to listOf("alt", "f4"), "Lock PC" to listOf("win", "l"),
                "Vol −" to listOf("volumedown"), "Vol +" to listOf("volumeup"), "Mute" to listOf("mute"), "Play/Pause" to listOf("playpause"),
                "Prev" to listOf("prevtrack"), "Next" to listOf("nexttrack"), "F5" to listOf("f5"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                shortcuts.forEach { (label, keys) ->
                    OutlinedButton(onClick = { remote.press(peerId, *keys.toTypedArray()) }, enabled = usable) { Text(label, fontSize = 12.sp) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Pointer speed", fontSize = 12.sp, color = Muted)
                Spacer(Modifier.width(10.dp))
                Slider(sensitivity, { sensitivity = it }, valueRange = 0.6f..3.5f, modifier = Modifier.weight(1f))
            }
        }
    }
}
