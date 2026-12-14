package xo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import xo.core.APP_VERSION
import xo.core.AccentChoice
import xo.core.DeviceStatus
import xo.core.LocalState
import xo.core.ThemeChoice
import xo.core.UiScale
import xo.core.transfer.TransferState
import xo.core.transfer.TransferView
import xo.core.transfer.formatBytes
import java.io.File
import kotlin.math.roundToInt

// ---------------------------------------------------------------- transfers page

@Composable
internal fun TransfersPage(ctx: AppCtx, transfers: List<TransferView>) {
    var tab by remember { mutableStateOf(0) }
    var version by remember { mutableStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    val finished = transfers.count { it.state.finished }
    val entries = remember(version, finished, tab) { runCatching { ctx.engine.history() }.getOrDefault(emptyList()) }
    val active = transfers.filter { !it.state.finished }
    Column(Modifier.fillMaxSize()) {
        PageHeader(Page.TRANSFERS) {
            PillTabs(listOf(if (active.isEmpty()) "Current" else "Current · ${active.size}", "History"), tab, { tab = it }, icons = listOf(XoIcons.Transfers, XoIcons.History))
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { ReceiveFolderCard(ctx) }
            if (tab == 0) {
                if (transfers.isEmpty()) {
                    item {
                        EmptyState(
                            XoIcons.Transfers, "No transfers right now",
                            "To send, open a connected device and choose Send files, or drag files onto it. Files sent to you show here first, for you to accept.",
                        ) { OutlinedButton(onClick = { ctx.go(Page.DEVICES) }, icon = XoIcons.Laptop) { Text("Choose a device") } }
                    }
                } else if (finished > 0) {
                    item { TextButton(onClick = { ctx.engine.clearFinished() }, icon = XoIcons.Check) { Text("Clear $finished finished") } }
                }
                items(transfers, key = { it.id }) { TransferCard(it, ctx.engine) }
            } else {
                if (entries.isEmpty()) {
                    item { EmptyState(XoIcons.History, "No finished transfers", "Completed, failed and cancelled transfers are listed here, newest first.") }
                } else {
                    item {
                        OutlinedButton(onClick = { confirm = true }, icon = XoIcons.Trash) { Text("Clear history", color = Xo.Bad) }
                    }
                }
                items(entries, key = { it.id }) { HistoryRow(it) }
            }
            item { Spacer(Modifier.heightIn(min = 24.dp)) }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = Xo.Surface,
            title = { Text("Clear transfer history?", style = Xo.Heading) },
            text = { Text("Removes the list of ${entries.size} finished transfers. Received files stay where they were saved.") },
            confirmButton = { Button(onClick = { ctx.engine.clearHistory(); confirm = false; version++ }, colors = dangerButtonColors()) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReceiveFolderCard(ctx: AppCtx) {
    var folder by remember { mutableStateOf(ctx.receiveFolder.current) }
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(Xo.Card).background(Xo.Surface).border(1.dp, Xo.Border, Xo.Card).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(XoIcons.Folder, null, tint = Xo.Subtle, modifier = Modifier.size(Xo.IconSize))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Received files are saved in", style = Xo.Caption, color = Xo.Subtle)
            Text(folder.absolutePath, style = Xo.Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = { openFolder(folder) }) { Text("Open") }
        OutlinedButton(onClick = { pickFolder("Save received files in", folder)?.let { ctx.receiveFolder.set(it); folder = it } }) { Text("Change") }
    }
}

// ---------------------------------------------------------------- settings page

private enum class Cat(val label: String, val icon: ImageVector) {
    GENERAL("General", XoIcons.Laptop),
    APPEARANCE("Appearance", XoIcons.Palette),
    CONNECTIONS("Devices and connections", XoIcons.Wifi),
    FILES("File transfers", XoIcons.Folder),
    DISPLAY("Display and performance", XoIcons.Monitor),
    REMOTE("Remote control", XoIcons.Mouse),
    NOTIFICATIONS("Notifications", XoIcons.Info),
    PRIVACY("Privacy and security", XoIcons.Shield),
    ADVANCED("Advanced", XoIcons.Chip),
    ABOUT("About and downloads", XoIcons.Download),
}

@Composable
internal fun SettingsPage(ctx: AppCtx, local: LocalState) {
    var cat by remember { mutableStateOf(Cat.GENERAL) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(Page.SETTINGS)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val side = maxWidth >= 780.dp
            Row(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp)) {
                if (side) {
                    Column(Modifier.width(230.dp).fillMaxHeight().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Cat.entries.forEach { c -> CatItem(c, c == cat) { cat = c } }
                    }
                    Spacer(Modifier.width(24.dp))
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (!side) {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                            ChoiceChips(Cat.entries, cat, { it.label }, { cat = it })
                        }
                    }
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(cat.label, style = Xo.Heading)
                        when (cat) {
                            Cat.GENERAL -> General(ctx, local)
                            Cat.APPEARANCE -> Appearance(ctx.settings)
                            Cat.CONNECTIONS -> Connections(ctx, local)
                            Cat.FILES -> Files(ctx)
                            Cat.DISPLAY -> Display(ctx)
                            Cat.REMOTE -> Remote(ctx)
                            Cat.NOTIFICATIONS -> Notifications()
                            Cat.PRIVACY -> Privacy(ctx, local)
                            Cat.ADVANCED -> Advanced(ctx, local)
                            Cat.ABOUT -> About(ctx)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatItem(c: Cat, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(Xo.Field).focusRing(source, Xo.Field)
            .background(if (selected) Xo.ActionSoft else if (hovered) Xo.Elevated else Color.Transparent)
            .selectable(selected, interactionSource = source, indication = androidx.compose.material3.ripple(), role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(c.icon, null, tint = if (selected) Xo.ActionText else Xo.Subtle, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(c.label, style = Xo.Emphasis, color = if (selected) Xo.ActionText else Xo.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun General(ctx: AppCtx, local: LocalState) {
    var draft by remember(local.name) { mutableStateOf(local.name) }
    DetailSection("This computer's name", XoIcons.Laptop) {
        Text("Other devices see this name when they find this computer.", style = Xo.Caption, color = Xo.Subtle)
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            XoField(draft, { draft = it.take(64) }, Modifier.weight(1f).widthIn(max = 420.dp), label = "Name")
            Spacer(Modifier.width(10.dp))
            Button(onClick = { ctx.node.setDeviceName(draft); ctx.toast("Name saved") }, enabled = draft.isNotBlank() && draft != local.name) { Text("Save") }
        }
    }
    DetailSection("How X Omnicron works", XoIcons.Info) {
        Text(
            "Everything happens directly between your devices, over Wi-Fi, a hotspot or a USB cable. There is no account, no cloud and no internet connection involved. " +
                "Open the app on two devices, pair them once by confirming a code, then send files, share the clipboard, use the phone as a second monitor or control this computer.",
            style = Xo.Caption, color = Xo.Subtle,
        )
    }
}

@Composable
private fun Appearance(settings: DesktopSettings) {
    DetailSection("Theme", XoIcons.Palette) {
        ChoiceChips(ThemeChoice.entries, settings.theme, { it.label }, settings::changeTheme)
        Text("System follows Windows' light or dark app mode.", style = Xo.Caption, color = Xo.Subtle)
    }
    DetailSection("Accent colour", XoIcons.Palette) {
        ChoiceChips(AccentChoice.entries, settings.accent, { it.label }, settings::changeAccent, swatch = { Color(it.fill) })
        Text("Used for main buttons and selections. Status colours (green, amber, red) never change, so they keep their meaning.", style = Xo.Caption, color = Xo.Subtle)
    }
    DetailSection("Interface scaling", XoIcons.Search) {
        Text(
            "Makes X Omnicron's text, icons, buttons, cards, inputs and spacing larger or smaller together. Windows' own display scaling is not changed.",
            style = Xo.Caption, color = Xo.Subtle,
        )
        ChoiceChips(
            UiScale.entries, settings.scalePreset,
            { if (it == UiScale.CUSTOM) "Custom" else "${it.label} · ${(it.scale * 100).roundToInt()}%" },
            settings::choosePreset,
        )
        var draft by remember { mutableStateOf(settings.customScale) }
        if (settings.scalePreset == UiScale.CUSTOM) {
            // Applied when released: scaling while dragging would move the slider under the pointer.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(
                    draft, { draft = it }, Modifier.weight(1f),
                    valueRange = UiScale.MIN..UiScale.MAX,
                    steps = ((UiScale.MAX - UiScale.MIN) / 0.05f).roundToInt() - 1,
                    onValueChangeFinished = { settings.changeCustomScale(draft) },
                    colors = xoSliderColors(),
                )
                Spacer(Modifier.width(16.dp))
                Text("${(draft * 100).roundToInt()}%", style = Xo.Title, modifier = Modifier.widthIn(min = 64.dp))
            }
        }
    }
    DetailSection("Preview", XoIcons.Monitor) {
        val d = LocalDensity.current
        val k = if (settings.scalePreset == UiScale.CUSTOM) settings.customScale / settings.scale else 1f
        CompositionLocalProvider(LocalDensity provides Density(d.density * k, d.fontScale)) { AppearancePreview() }
    }
}

/** A device card and the main controls in miniature, in the current theme, accent and size. */
@Composable
private fun AppearancePreview() {
    Column(
        Modifier.fillMaxWidth().clip(Xo.Field).background(Xo.Canvas).border(1.dp, Xo.Border, Xo.Field).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeviceIcon(XoIcons.Phone, Xo.Ok)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Pixel phone", style = Xo.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Connected · Wi-Fi · Excellent", style = Xo.Caption, color = Xo.Subtle, maxLines = 1)
            }
            Badge("Identity verified", Xo.Ok, icon = XoIcons.ShieldCheck)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {}, icon = XoIcons.Send) { Text("Primary") }
            OutlinedButton(onClick = {}) { Text("Secondary") }
            TextButton(onClick = {}) { Text("Tertiary") }
        }
        Text("This is a preview; its buttons do nothing.", style = Xo.Small, color = Xo.Faint)
    }
}

@Composable
private fun Connections(ctx: AppCtx, local: LocalState) {
    val usb by ctx.usb.state.collectAsState()
    DetailSection("New devices", XoIcons.Plus) {
        SettingSwitch(
            "Allow new pairing requests",
            "Off: only devices you already trust can connect. On: new devices can ask, and you approve each one.",
            local.acceptNewPairings, { ctx.node.setAcceptNewPairings(it) },
        )
    }
    DetailSection("Running in the background", XoIcons.Power) {
        if (androidx.compose.ui.window.isTraySupported) {
            SettingSwitch(
                "Keep running when the window is closed",
                "Closing the window leaves X Omnicron in the system tray, so your phone can still send files and messages here. Quit from the tray icon.",
                ctx.settings.keepInTray, ctx.settings::changeKeepInTray,
            )
        } else {
            Text("This desktop has no system tray, so closing the window quits X Omnicron.", style = Xo.Caption, color = Xo.Subtle)
        }
        if (Autostart.supported) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var autostart by remember { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(Unit) { autostart = withContext(Dispatchers.IO) { Autostart.isEnabled() } }
            SettingSwitch(
                "Start when I sign in to Windows",
                "Starts in the tray, without opening the window. Only for your Windows account; no administrator rights needed.",
                autostart == true,
                { on ->
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Autostart.setEnabled(on) }
                        autostart = withContext(Dispatchers.IO) { Autostart.isEnabled() }
                        if (!ok) ctx.toast("Couldn't change the startup setting")
                    }
                },
                enabled = autostart != null,
            )
        }
    }
    DetailSection("USB cable", XoIcons.Usb) {
        SettingSwitch(
            "Connect phones over USB automatically",
            "The fastest and steadiest link, best for the second monitor. A phone on the cable is found by itself and preferred over Wi-Fi.",
            ctx.settings.usbBridge, { ctx.settings.changeUsbBridge(it); ctx.usb.setEnabled(it) },
        )
        when {
            !ctx.settings.usbBridge -> Unit
            usb.adb == null -> Notice(
                "USB needs Android's platform tools (adb) on this computer, and USB debugging turned on in the phone's developer options. " +
                    "Install the platform tools from developer.android.com when you have internet; afterwards everything works offline.",
                Xo.Info, XoIcons.Info, "Android platform tools not found",
            )
            usb.phones.isEmpty() -> StatusDot(Xo.Faint, "No phone on a USB cable", Xo.Caption, Xo.Subtle)
            else -> usb.phones.forEach { p ->
                when {
                    p.serial in usb.tunnels -> StatusDot(Xo.Ok, "${p.label}: ready. Open X Omnicron on the phone.", Xo.Caption)
                    p.state == "unauthorized" -> StatusDot(Xo.Warn, "${p.label}: on the phone, allow USB debugging for this computer.", Xo.Caption)
                    else -> StatusDot(Xo.Warn, "${p.label}: ${p.state}", Xo.Caption)
                }
            }
        }
    }
    DetailSection("Networks", XoIcons.Wifi) {
        StatusDot(if (local.discoveryActive) Xo.Ok else Xo.Warn, if (local.discoveryActive) "Finding devices on the local network" else "Can't search the local network", Xo.Caption)
        local.discoveryError?.let { Text(it, style = Xo.Caption, color = Xo.Warn) }
        local.mdnsActive?.let { on -> StatusDot(if (on) Xo.Ok else Xo.Warn, if (on) "Also announced by mDNS (Bonjour)" else "mDNS unavailable", Xo.Caption) }
        if (local.interfaces.isEmpty()) Text("Not connected to any local network.", style = Xo.Caption, color = Xo.Warn)
        local.interfaces.forEach { ni -> InfoRow(ni.kind, ni.addresses.joinToString(), mono = true) }
        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Xo.Border)
        Text(
            "Not seeing a device? Both must be on the same Wi-Fi or hotspot. On Windows, allow X Omnicron through the firewall and set the Wi-Fi network to Private. " +
                "Bluetooth and Wi-Fi Direct aren't used yet; a hotspot from either device works without any router.",
            style = Xo.Caption, color = Xo.Subtle,
        )
        OutlinedButton(onClick = { ctx.node.scan(); ctx.toast("Searching…") }, icon = XoIcons.Refresh) { Text("Search again") }
    }
}

@Composable
private fun Files(ctx: AppCtx) {
    ReceiveFolderCard(ctx)
    DetailSection("Who can send you files", XoIcons.Download) {
        Text(
            "Each trusted device asks before sending by default. You can let a device send without asking, or block it, under Devices, its permissions. " +
                "Files are checked (SHA-256) after transfer, never overwrite existing files, and interrupted transfers continue where they stopped.",
            style = Xo.Caption, color = Xo.Subtle,
        )
    }
}

@Composable
private fun Display(ctx: AppCtx) {
    DetailSection("Screen capture", XoIcons.Monitor) {
        val source = ctx.source
        if (source == null || !ctx.screen.canShare) {
            Text(ctx.screen.unavailableReason ?: "This computer can't share its screen.", style = Xo.Caption, color = Xo.Warn)
        } else {
            val win = source as? WindowsScreen
            var gpu by remember { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(win) { gpu = withContext(Dispatchers.IO) { win?.gpuAvailable ?: false } }
            when {
                win != null && gpu == true -> SettingSwitch(
                    "Hardware acceleration",
                    "Reads the screen through the graphics card: only the parts that changed are copied, up to 120 frames per second. Turn it off if the shared screen shows glitches.",
                    ctx.settings.gpuCapture, ctx.settings::changeGpu,
                )
                gpu == false -> Text("The graphics card can't be used for capture here, so the screen is captured in software, up to 30 frames per second.", style = Xo.Caption, color = Xo.Subtle)
                else -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(); Spacer(Modifier.width(10.dp)); Text("Checking the graphics card…", style = Xo.Caption) }
            }
            if (gpu != null) StatusDot(Xo.Ok, "In use: ${source.method} · up to ${source.maxFps} frames per second", Xo.Caption)
        }
    }
    DetailSection("Mirroring and second monitor", XoIcons.Extend) {
        Text(
            "Mirroring shows one of this computer's screens on the phone. Extending uses the phone as an extra screen: Windows needs a virtual display for that, " +
                "which then appears in the list of screens the phone can show. Frame rate, resolution, quality and the performance overlay are chosen on the phone, " +
                "which only offers what this computer, the connection and its own screen can really do.",
            style = Xo.Caption, color = Xo.Subtle,
        )
    }
    WebViewerSection(ctx)
    DetailSection("Performance profiles", XoIcons.Gauge) {
        Text(
            "The profile follows the connection by itself. Wireless: the stream starts at a middle quality and raises it while the network keeps up. " +
                "USB cable: it starts at the highest quality of the chosen mode and may keep a few more frames on the way. " +
                "Both lower quality, then resolution, then frame rate as soon as frames start to queue.",
            style = Xo.Caption, color = Xo.Subtle,
        )
        val viewers by ctx.screen.viewers.collectAsState()
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Xo.Border)
        SectionLabel("Measured now")
        if (viewers.isEmpty()) {
            Text("No device is showing this computer's screen. Numbers appear here while one does, measured once a second.", style = Xo.Caption, color = Xo.Subtle)
        }
        viewers.values.forEach { v ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(v.peerName, style = Xo.Emphasis, modifier = Modifier.weight(1f))
                    Badge(if (v.usb) "USB profile" else "Wireless profile", Xo.Subtle, icon = if (v.usb) XoIcons.Usb else XoIcons.Wifi)
                }
                Text(
                    "${v.fps} frames/s · ${v.latencyMs} ms latency · " +
                        (if (v.bytesPerSecond * 8 >= 1_000_000) "%.1f Mb/s".format(v.bytesPerSecond * 8 / 1e6) else "${v.bytesPerSecond * 8 / 1000} kb/s") +
                        (if (v.width > 0) " · ${v.width}×${v.height} · quality ${v.qualityPercent}%" else ""),
                    style = Xo.Caption, color = Xo.Subtle,
                )
            }
        }
    }
}

/** iPad and other browsers: the switch, the QR code to open the setup page, and what to check. */
@Composable
private fun WebViewerSection(ctx: AppCtx) {
    val on = ctx.settings.webViewer
    var server by remember { mutableStateOf(ctx.web.server) }
    LaunchedEffect(on) {
        while (on && server == null) { kotlinx.coroutines.delay(100); server = ctx.web.server }
    }
    DetailSection("iPad and other tablets (web viewer)", XoIcons.Globe) {
        SettingSwitch(
            "Web viewer",
            "Lets a tablet without the X Omnicron app, such as an iPad, show this computer's screen in its browser and use touch as the mouse. " +
                "It pairs like any device, with the same code, and you allow each permission. Off: nothing is served.",
            on, ctx.web::setEnabled,
        )
        val s = server?.state?.collectAsState()?.value
        if (!on) return@DetailSection
        when {
            s == null -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(); Spacer(Modifier.width(10.dp)); Text("Starting…", style = Xo.Caption) }
            s.error != null -> Notice(s.error!!, Xo.Bad, XoIcons.Alert, "The web viewer couldn't start")
            !s.running -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(); Spacer(Modifier.width(10.dp)); Text("Starting…", style = Xo.Caption) }
            s.setupUrls.isEmpty() -> Text("Not connected to any local network. Join the tablet's Wi-Fi or a hotspot first.", style = Xo.Caption, color = Xo.Warn)
            else -> {
                LaunchedEffect(server) { while (true) { kotlinx.coroutines.delay(5_000); server?.refreshAddresses() } }
                var chosen by remember { mutableStateOf(0) }
                val url = s.setupUrls[chosen.coerceIn(0, s.setupUrls.lastIndex)]
                FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    QrCode(url, Modifier.size(180.dp))
                    Column(Modifier.widthIn(min = 240.dp, max = 460.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("On the iPad", style = Xo.Emphasis)
                        Text(
                            "1. Join the same Wi-Fi or hotspot as this computer.\n" +
                                "2. Open the Camera and point it at this code, then tap the link. (Or type the address below in Safari.)\n" +
                                "3. The page shows a one-time setup: install the small certificate profile and turn on trust for it.\n" +
                                "4. Open the web viewer and check that both screens show the same pairing code.",
                            style = Xo.Caption, color = Xo.Subtle,
                        )
                        if (s.setupUrls.size > 1) {
                            Text("This computer is on several networks; pick the tablet's:", style = Xo.Caption, color = Xo.Subtle)
                            ChoiceChips(s.setupUrls.indices.toList(), chosen.coerceIn(0, s.setupUrls.lastIndex), { s.setupUrls[it].removePrefix("http://").substringBefore(':') }, { chosen = it })
                        }
                        InfoRow("Setup address", url, mono = true)
                        InfoRow("Certificate fingerprint", s.fingerprint, mono = true)
                    }
                }
                Text(
                    "The fingerprint lets you check, on the iPad (Settings → General → VPN & Device Management → the profile → More Details), that the certificate really came from this computer. " +
                        "The certificate can only vouch for private network addresses and .local names. A browser can use the screen, the mouse and the keyboard; files, clipboard and messages stay in the apps. " +
                        "Windows may ask whether X Omnicron may use private networks: allow it.",
                    style = Xo.Caption, color = Xo.Subtle,
                )
                Notice(
                    "The web viewer is new and hasn't been tried on a real iPad yet. If a step looks different on yours, the Android app is the tested way to use a tablet.",
                    Xo.Info, XoIcons.Info,
                )
            }
        }
    }
}

/** Black modules on white with a quiet zone, which every camera reads in light and dark themes. */
@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val matrix = remember(text) { DesktopWebViewer.qr(text) }
    androidx.compose.foundation.Canvas(modifier.clip(Xo.Field).background(Color.White).padding(12.dp)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, androidx.compose.ui.geometry.Offset(x * cell, y * cell), androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
private fun Remote(ctx: AppCtx) {
    DetailSection("Being controlled", XoIcons.Mouse) {
        if (ctx.remote.canBeControlled) {
            StatusDot(Xo.Ok, "This computer can be controlled by devices you allow", Xo.Caption)
        } else {
            Text(ctx.remote.unavailableReason ?: "This computer can't be controlled remotely.", style = Xo.Caption, color = Xo.Warn)
        }
        Text(
            "Mouse and keyboard are separate permissions per device (Devices, permissions). While a device controls this computer, a banner at the top of this window shows it, with a button that stops it at once.",
            style = Xo.Caption, color = Xo.Subtle,
        )
    }
}

@Composable
private fun Notifications() {
    DetailSection("Messages in this window", XoIcons.Info) {
        Text(
            "X Omnicron tells you here when a device asks to pair, sends files, needs a permission, connects or disconnects, and when something security-related happens. " +
                "Questions that need an answer open as a dialog; everything else shows briefly at the bottom.",
            style = Xo.Caption, color = Xo.Subtle,
        )
        Text("Showing a phone's notifications on this computer isn't available yet.", style = Xo.Caption, color = Xo.Subtle)
    }
}

@Composable
private fun Privacy(ctx: AppCtx, local: LocalState) {
    DetailSection("What this computer shares", XoIcons.Eye) {
        SettingSwitch(
            "Share device details with trusted devices",
            "Model, Windows version, processor, memory and screen size, so they can show them. Never shared with devices you haven't paired.",
            local.shareDetails, { ctx.node.setShareDetails(it) },
        )
    }
    PasswordSettings(ctx, local)
    RecordsSettings(ctx, local)
}

@Composable
private fun Advanced(ctx: AppCtx, local: LocalState) {
    DetailSection("Technical details", XoIcons.Chip) {
        InfoRow("Device ID", local.id, mono = true)
        InfoRow("Listening port", if (local.listening) "${local.port} (TCP)" else "Not listening", mono = true)
        InfoRow("Discovery port", "${local.discoveryPort} (UDP)", mono = true)
        InfoRow("Protocol", "xomnicron/2 · TLS 1.3 · ECDH P-256 · AES-256-GCM", mono = true)
        local.listenError?.let { Text(it, style = Xo.Caption, color = Xo.Warn) }
    }
}

// ---------------------------------------------------------------- about and downloads

@Serializable
internal data class ReleaseFile(val name: String, val arch: String, val kind: String, val size: Long = 0, val sha256: String? = null)

@Serializable
internal data class ReleasePlatform(val os: String, val folder: String, val status: String, val note: String, val install: String, val files: List<ReleaseFile> = emptyList())

@Serializable
internal data class ReleaseManifest(val version: String, val date: String, val platforms: List<ReleasePlatform>)

/** The list in the chosen installers folder (written with the files), else the one built into the app. */
private fun loadManifest(folder: File?): ReleaseManifest? = runCatching {
    val text = folder?.let { File(it, "release-manifest.json") }?.takeIf { it.isFile }?.readText()
        ?: Thread.currentThread().contextClassLoader?.getResourceAsStream("release-manifest.json")?.bufferedReader()?.readText() ?: return null
    Json { ignoreUnknownKeys = true }.decodeFromString<ReleaseManifest>(text)
}.getOrNull()

@Composable
private fun About(ctx: AppCtx) {
    var folder by remember { mutableStateOf(defaultInstallerFolder()) }
    val manifest = remember(folder) { loadManifest(folder) }
    val devices by ctx.node.devices.collectAsState()
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED }
    DetailSection("X Omnicron", XoIcons.Mark) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(44.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("X Omnicron $APP_VERSION", style = Xo.Title)
                Text("One ecosystem. All your devices. Zero internet dependency.", style = Xo.Caption, color = Xo.Subtle)
            }
        }
    }
    DetailSection("Downloads", XoIcons.Download) {
        Text(
            "Install X Omnicron on your other devices. Installers can be copied from the installers folder, or sent straight to a connected device with this app, no internet needed.",
            style = Xo.Caption, color = Xo.Subtle,
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Installers folder", style = Xo.Caption, color = Xo.Subtle)
                Text(folder?.absolutePath ?: "Not chosen", style = Xo.Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = { pickFolder("Folder with X Omnicron installers", folder)?.let { folder = it } }, icon = XoIcons.Folder) { Text("Choose") }
        }
        if (manifest == null) {
            Text("This copy has no release list. Choose the X-Omnicron-Distribution folder to see the files in it.", style = Xo.Caption, color = Xo.Warn)
        }
        manifest?.platforms?.forEach { p ->
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Xo.Border)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.os, style = Xo.Title, modifier = Modifier.weight(1f))
                Badge(
                    p.status,
                    when (p.status) { "Ready" -> Xo.Ok; "Not available", "Not built" -> Xo.Subtle; else -> Xo.Info },
                )
            }
            Text(p.note, style = Xo.Caption, color = Xo.Subtle)
            p.files.forEach { f ->
                val local = folder?.let { File(File(it, p.folder), f.name) }?.takeIf { it.isFile }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(XoIcons.Box, null, tint = Xo.Subtle, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = Xo.Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(f.kind, f.arch, formatBytes(local?.length() ?: f.size), if (local != null) "in the folder" else "not in the chosen folder").joinToString(" · "),
                            style = Xo.Small, color = if (local != null) Xo.Subtle else Xo.Faint,
                        )
                    }
                    if (local != null) {
                        TextButton(onClick = { showInFolder(local.absolutePath) }) { Text("Show") }
                        connected.firstOrNull { p.os == "Android" && it.os.contains("Android", true) || p.os != "Android" && !it.os.contains("Android", true) }?.let { d ->
                            OutlinedButton(onClick = { ctx.sendFiles(d, listOf(local)) }, icon = XoIcons.Send) { Text("Send to ${d.name}") }
                        }
                    }
                }
            }
            Text(p.install, style = Xo.Small, color = Xo.Subtle, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

private fun defaultInstallerFolder(): File? = listOfNotNull(
    System.getProperty("xo.installers")?.let(::File),
    File(System.getProperty("user.dir"), "X-Omnicron-Distribution"),
    File(System.getProperty("user.dir"), "../X-Omnicron-Distribution"),
    File(File(System.getProperty("user.home"), "Downloads"), "X-Omnicron-Distribution"),
    // Run from inside the distribution folder.
    generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }.take(4)
        .firstOrNull { File(it, "release-manifest.json").isFile && File(it, "Documentation").isDirectory },
).firstOrNull { it.isDirectory }?.canonicalFile
