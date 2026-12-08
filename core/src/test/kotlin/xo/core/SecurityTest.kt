package xo.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import xo.core.identity.FileIdentity
import xo.core.security.ConnectionPassword
import xo.core.security.EventKind
import xo.core.security.SecurityLog
import xo.core.service.Access
import xo.core.service.Feature
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.io.File
import java.net.DatagramSocket
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The security layer on real nodes and sockets: connection password, lockout, three-state
 * permissions, session pause, revoke, the connection history and USB tunnel discovery.
 */
class SecurityTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()
    private val scopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun cleanup() {
        scopes.forEach { it.cancel() }
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    private fun newDir(): File = Files.createTempDirectory("xo-sec").toFile().also { dirs += it }

    private fun node(name: String, dir: File = newDir(), tunnelPorts: List<Int> = emptyList(), tcpPort: Int = 0): OmnicronNode {
        val udp = DatagramSocket(0).use { it.localPort }
        val n = OmnicronNode(
            FileIdentity(dir), dir, name, "TestOS",
            NodeConfig(
                tcpPort = tcpPort, discoveryPort = udp, beaconPorts = listOf(udp), useBroadcast = false,
                beaconIntervalMs = 250, tickMs = 200, beaconExpiryMs = 3_000, pingIntervalMs = 300,
                tunnelPorts = tunnelPorts, tunnelProbeMs = 300,
                details = { DeviceDetails(model = "Model of $name", screen = "1920 × 1080") },
            ),
            logger = { println(it) },
        )
        n.start()
        nodes += n
        return n
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(50)
        }
        fail("Timed out waiting for: $what")
    }

    private fun OmnicronNode.viewOf(other: OmnicronNode): DeviceView? = devices.value.firstOrNull { it.id == other.id }

    private fun collect(n: OmnicronNode): CopyOnWriteArrayList<NodeEvent> {
        val list = CopyOnWriteArrayList<NodeEvent>()
        val scope = CoroutineScope(Dispatchers.Default).also { scopes += it }
        scope.launch { n.events.collect { list += it } }
        Thread.sleep(100)
        return list
    }

    private fun kinds(n: OmnicronNode) = n.securityLog.events.value.map { it.kind }

    private fun pairPlain(a: OmnicronNode, b: OmnicronNode) {
        a.connectToAddress("127.0.0.1:${b.local.value.port}")
        waitFor("pairing") { a.viewOf(b)?.status == DeviceStatus.PAIRING && b.viewOf(a)?.status == DeviceStatus.PAIRING }
        a.acceptPairing(b.id)
        b.acceptPairing(a.id)
        waitFor("connected") { a.viewOf(b)?.status == DeviceStatus.CONNECTED && b.viewOf(a)?.status == DeviceStatus.CONNECTED }
    }

    @Test
    fun passwordIsCheckedWithoutBeingSentAndLocksOutAfterFailures() {
        val pc = node("PC")
        val phone = node("Phone")
        val phoneEvents = collect(phone)
        assertTrue(pc.setPassword("correct horse".toCharArray()))
        assertTrue(pc.local.value.passwordEnabled)
        // Stored only as a salted PBKDF2 verifier.
        val stored = File(dirs[0], "connection-password.json").readText()
        assertFalse("correct horse" in stored)
        assertTrue("\"iterations\": 600000" in stored)

        phone.connectToAddress("127.0.0.1:${pc.local.value.port}")
        waitFor("phone asked for the password") { phone.viewOf(pc)?.passwordNeeded == true }
        assertTrue(phoneEvents.any { it is NodeEvent.PasswordRequired })
        // Both users confirming the code is not enough while the password is missing.
        pc.acceptPairing(phone.id)
        phone.acceptPairing(pc.id)
        Thread.sleep(500)
        assertEquals(DeviceStatus.PAIRING, pc.viewOf(phone)!!.status)

        // Wrong passwords: refused, recorded, and after 5 pairing pauses.
        repeat(4) { i ->
            phone.submitPassword(pc.id, "wrong$i!".toCharArray())
            waitFor("failure ${i + 1} recorded") { kinds(pc).count { it == EventKind.PASSWORD_FAILED.name } == i + 1 }
            assertEquals(DeviceStatus.PAIRING, pc.viewOf(phone)!!.status)
        }
        phone.submitPassword(pc.id, "wrong again".toCharArray())
        waitFor("locked out") { EventKind.LOCKED_OUT.name in kinds(pc) }
        waitFor("session closed") { pc.viewOf(phone)?.status != DeviceStatus.PAIRING }
        assertTrue(pc.password.lockRemainingMs() > 0)
        assertFalse(pc.viewOf(phone)?.trusted == true)

        // While locked, a new attempt is turned away before any password is asked.
        phone.connectToAddress("127.0.0.1:${pc.local.value.port}")
        waitFor("blocked while locked") { kinds(pc).count { it == EventKind.PAIRING_BLOCKED.name } >= 1 }

        // The log never contains the password.
        val log = File(dirs[0], "security-log.jsonl").readText()
        assertFalse(listOf("wrong0!", "wrong3!", "wrong again", "correct horse").any { it in log })
    }

    @Test
    fun rightPasswordPairsAndTrustedDevicesReconnectWithoutIt() {
        val pc = node("PC")
        val phone = node("Phone")
        pc.setPassword("open sesame".toCharArray())
        phone.connectToAddress("127.0.0.1:${pc.local.value.port}")
        waitFor("password asked") { phone.viewOf(pc)?.passwordNeeded == true }
        phone.submitPassword(pc.id, "open sesame".toCharArray())
        waitFor("password accepted") { phone.viewOf(pc)?.passwordVerified == true }
        pc.acceptPairing(phone.id)
        phone.acceptPairing(pc.id)
        waitFor("paired") { pc.viewOf(phone)?.status == DeviceStatus.CONNECTED && phone.viewOf(pc)?.status == DeviceStatus.CONNECTED }
        assertTrue(EventKind.PASSWORD_OK.name in kinds(pc))

        // Device details arrive and are kept.
        waitFor("details shared") { pc.viewOf(phone)?.details?.model == "Model of Phone" }
        assertEquals(APP_VERSION, pc.viewOf(phone)!!.details!!.appVersion)

        // A trusted device reconnects without the password.
        phone.disconnect(pc.id)
        waitFor("disconnected") { pc.viewOf(phone)?.status == DeviceStatus.DISCONNECTED }
        // (Loopback addresses aren't remembered for reconnecting, so dial it directly here.)
        phone.connectToAddress("127.0.0.1:${pc.local.value.port}")
        waitFor("reconnected") { pc.viewOf(phone)?.status == DeviceStatus.CONNECTED }

        // Two sessions recorded, each with its own start and end.
        waitFor("history") { pc.securityLog.sessions(pc.liveSessionIds()).size == 2 }
        val sessions = pc.securityLog.sessions(pc.liveSessionIds())
        assertEquals(1, sessions.count { it.end != null })
        assertEquals(1, sessions.count { it.end == null && it.endReason == null }, "The open session is live, not lost")
        assertTrue(sessions.all { it.deviceId == phone.id && it.method == "USB cable" })
        assertTrue(pc.securityLog.verify().ok)

        // Turning the password off needs the current one (or the reset path).
        assertFalse(pc.removePassword("nope".toCharArray()))
        assertTrue(pc.password.enabled)
        assertTrue(pc.removePassword("open sesame".toCharArray()))
        assertFalse(pc.local.value.passwordEnabled)
    }

    /** Records what a service sees, and uses a feature at "point of use". */
    private class Probe : PeerService {
        override val channel = 77
        override val controlPrefix = "pr_"
        val changes = CopyOnWriteArrayList<Pair<String, Boolean>>()
        @Volatile var link: PeerLink? = null
        override fun onConnected(link: PeerLink) { this.link = link }
        override fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) { changes += feature to allowed }
        override fun onControl(link: PeerLink, type: String, message: JsonObject) {}
    }

    @Test
    fun permissionsAreIndependentAskEveryTimeAndPause() {
        val pc = node("PC")
        val phone = node("Phone")
        val probe = Probe()
        pc.register(probe)
        val pcEvents = collect(pc)
        pairPlain(phone, pc)
        waitFor("probe linked") { probe.link != null }
        val link = probe.link!!

        // After pairing: files ask, everything else blocked.
        assertEquals(Access.ASK, link.access(Feature.FILES))
        assertEquals(Access.BLOCKED, link.access(Feature.SCREEN))
        assertFalse(link.request(Feature.REMOTE_CONTROL))

        // Allowing the screen allows nothing else.
        pc.setAccess(phone.id, Feature.SCREEN, Access.ALLOWED)
        assertTrue(link.request(Feature.SCREEN))
        assertFalse(link.isAllowed(Feature.REMOTE_CONTROL))
        assertFalse(link.isAllowed(Feature.KEYBOARD))
        assertFalse(link.isAllowed(Feature.CLIPBOARD))

        // Ask every time: the first use asks the user here, once.
        pc.setAccess(phone.id, Feature.REMOTE_CONTROL, Access.ASK)
        assertFalse(link.request(Feature.REMOTE_CONTROL))
        assertFalse(link.request(Feature.REMOTE_CONTROL))
        waitFor("asked") { pcEvents.count { it is NodeEvent.AccessRequest } == 1 }
        assertEquals(setOf(Feature.REMOTE_CONTROL), pc.viewOf(phone)!!.pendingAccess)
        pc.answerAccess(phone.id, Feature.REMOTE_CONTROL, allow = true)
        waitFor("granted for this session") { link.isAllowed(Feature.REMOTE_CONTROL) }
        // The service hears about it on the node's own thread, a moment later.
        waitFor("service told") { Feature.REMOTE_CONTROL to true in probe.changes }
        assertEquals(Access.ASK, link.access(Feature.REMOTE_CONTROL), "Still ask next time")

        // Pausing the session refuses everything until resumed.
        pc.suspendSession(phone.id, true)
        waitFor("paused") { pc.viewOf(phone)?.suspended == true }
        assertFalse(link.request(Feature.SCREEN))
        pc.suspendSession(phone.id, false)
        waitFor("resumed") { link.isAllowed(Feature.SCREEN) }

        // Changes are recorded; revoke ends access and a returning device raises an alert.
        assertTrue(pc.securityLog.events.value.any { it.kind == EventKind.PERMISSION_CHANGED.name && it.detail == "Screen: Blocked → Allowed" })
        pc.revoke(phone.id)
        waitFor("gone") { pc.viewOf(phone)?.trusted != true && pc.viewOf(phone)?.status != DeviceStatus.CONNECTED }
        assertFalse(link.isAllowed(Feature.SCREEN))
        phone.connectToAddress("127.0.0.1:${pc.local.value.port}")
        waitFor("returning device noticed") { EventKind.REVOKED_RETURNED.name in kinds(pc) }
        assertTrue(pcEvents.any { it is NodeEvent.SecurityAlert })
        assertTrue(pc.securityLog.verify().ok)
    }

    @Test
    fun disconnectAllEndsEverySession() {
        val pc = node("PC")
        val a = node("Phone A")
        val b = node("Phone B")
        pairPlain(a, pc)
        pairPlain(b, pc)
        pc.disconnectAll()
        waitFor("all ended") { pc.devices.value.none { it.status == DeviceStatus.CONNECTED } }
        Thread.sleep(1_500)
        assertTrue(pc.devices.value.none { it.status == DeviceStatus.CONNECTED }, "No automatic reconnect afterwards")
        assertTrue(EventKind.DISCONNECT_ALL.name in kinds(pc))
    }

    @Test
    fun usbTunnelIsFoundAutomaticallyAndPreferred() {
        // The "computer" listens on a port the "phone" knows as its USB tunnel (as adb reverse sets up).
        val port = ServerSocket(0).use { it.localPort }
        val pc = node("PC", tcpPort = port)
        val phone = node("Phone", tunnelPorts = listOf(port))
        waitFor("found through USB") { phone.viewOf(pc)?.usb == true }
        val v = phone.viewOf(pc)!!
        assertEquals(DeviceStatus.AVAILABLE, v.status)
        assertEquals("127.0.0.1", v.host)
        // The probe didn't start a pairing on the computer.
        Thread.sleep(500)
        assertTrue(pc.viewOf(phone) == null || pc.viewOf(phone)!!.status != DeviceStatus.PAIRING)

        phone.connectToDevice(pc.id)
        waitFor("pairing") { pc.viewOf(phone)?.status == DeviceStatus.PAIRING }
        pc.acceptPairing(phone.id)
        phone.acceptPairing(pc.id)
        waitFor("connected over USB") { phone.viewOf(pc)?.status == DeviceStatus.CONNECTED }
        assertEquals("USB cable", phone.viewOf(pc)!!.connectionMethod)
        assertNotNull(phone.viewOf(pc)!!.connectedSince)
    }

    @Test
    fun historyChainShowsTampering() {
        val dir = newDir()
        val file = File(dir, "log.jsonl")
        val log = SecurityLog(file)
        log.append(EventKind.PAIRED, "dev1", "Phone")
        log.append(EventKind.SESSION_START, "dev1", "Phone", sessionId = "s1", method = "Wi-Fi")
        log.append(EventKind.SESSION_END, "dev1", "Phone", sessionId = "s1", detail = "Disconnected by you", features = listOf("screen"))
        assertTrue(SecurityLog(file).verify().ok)
        val s = SecurityLog(file).sessions().single()
        assertEquals(listOf("screen"), s.features)
        assertNotNull(s.durationMs)

        // Editing a record in the middle is detected.
        file.writeText(file.readText().replace("Wi-Fi", "USB cable"))
        val v = SecurityLog(file).verify()
        assertFalse(v.ok)
        assertEquals(2L, v.firstBad)

        // Retention keeps a valid chain.
        val fresh = SecurityLog(File(dir, "b.jsonl"))
        fresh.append(EventKind.PAIRED, "d", "Old", ts = 1_000)
        fresh.append(EventKind.PAIRED, "d", "New")
        fresh.prune(keepMs = 86_400_000L)
        assertEquals(listOf(EventKind.HISTORY_PRUNED.name, EventKind.PAIRED.name), fresh.events.value.map { it.kind })
        assertTrue(SecurityLog(File(dir, "b.jsonl")).verify().ok)
    }

    @Test
    fun passwordProofIsBoundToTheConnection() {
        val dir = newDir()
        val pw = ConnectionPassword(File(dir, "p.json"))
        pw.set("hunter22".toCharArray())
        val c = pw.challenge()!!
        val key = ConnectionPassword.derive("hunter22".toCharArray(), c.salt, c.iterations)
        val bindingA = ByteArray(32) { 1 }
        val bindingB = ByteArray(32) { 2 }
        val proof = ConnectionPassword.proof(key, c.nonce, bindingA)
        assertEquals(ConnectionPassword.Result.Ok, pw.check(c.nonce, bindingA, proof))
        // The same proof on another connection fails.
        assertTrue(pw.check(c.nonce, bindingB, proof) is ConnectionPassword.Result.Wrong)
        assertTrue(pw.matches("hunter22".toCharArray()))
        assertFalse(pw.matches("hunter23".toCharArray()))
    }
}
