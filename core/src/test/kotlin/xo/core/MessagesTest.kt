package xo.core

import xo.core.identity.FileIdentity
import xo.core.messages.MessageService
import xo.core.messages.NotificationService
import xo.core.messages.TextMessage
import xo.core.service.Access
import xo.core.service.Feature
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Text messages and notification mirroring between real paired nodes. */
class MessagesTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    private fun node(name: String): OmnicronNode {
        val dir = Files.createTempDirectory("xo-msg").toFile().also { dirs += it }
        val udp = DatagramSocket(0).use { it.localPort }
        return OmnicronNode(
            FileIdentity(dir), dir, name, "TestOS",
            NodeConfig(tcpPort = 0, discoveryPort = udp, beaconPorts = listOf(udp), useBroadcast = false, beaconIntervalMs = 250, tickMs = 200, pingIntervalMs = 300),
            logger = { println(it) },
        ).also { nodes += it }
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        fail("Timed out waiting for: $what")
    }

    private fun pair(a: OmnicronNode, b: OmnicronNode) {
        a.connectToAddress("127.0.0.1:${b.local.value.port}")
        waitFor("pairing") { a.devices.value.any { it.id == b.id && it.status == DeviceStatus.PAIRING } && b.devices.value.any { it.id == a.id && it.status == DeviceStatus.PAIRING } }
        a.acceptPairing(b.id); b.acceptPairing(a.id)
        waitFor("connected") { a.devices.value.any { it.id == b.id && it.status == DeviceStatus.CONNECTED } && b.devices.value.any { it.id == a.id && it.status == DeviceStatus.CONNECTED } }
    }

    @Test
    fun messagesAreDeliveredUnlessBlockedAndLinksAreFound() {
        val phone = node("Phone"); val pc = node("PC")
        val phoneMsg = MessageService(); val pcMsg = MessageService()
        phone.register(phoneMsg); pc.register(pcMsg)
        phone.start(); pc.start()
        pair(phone, pc)
        waitFor("can send") { phoneMsg.canSend(pc.id) }

        assertTrue(phoneMsg.send(pc.id, "  Look at https://example.org/page, please.  "))
        waitFor("received") { pcMsg.messages.value.size == 1 }
        val got = pcMsg.messages.value.single()
        assertEquals("Look at https://example.org/page, please.", got.text, "Trimmed, otherwise unchanged")
        assertEquals("https://example.org/page", got.link)
        assertTrue(got.incoming)
        waitFor("delivered") { phoneMsg.messages.value.single().state == TextMessage.State.DELIVERED }

        // Blocked on the computer: refused, and the sender learns it.
        pc.setAccess(phone.id, Feature.MESSAGES, Access.BLOCKED)
        assertTrue(phoneMsg.send(pc.id, "second"))
        waitFor("refused") { phoneMsg.messages.value.last().state == TextMessage.State.REFUSED }
        assertEquals(1, pcMsg.messages.value.size, "Nothing shown when blocked")

        assertTrue(!phoneMsg.send(pc.id, "   "), "Empty text isn't sent")

        // "Ask every time": the message waits for the answer, then arrives.
        pc.setAccess(phone.id, Feature.MESSAGES, Access.ASK)
        assertTrue(phoneMsg.send(pc.id, "third"))
        Thread.sleep(400)
        assertEquals(1, pcMsg.messages.value.size, "Not shown before the user answers")
        assertEquals(TextMessage.State.WAITING, phoneMsg.messages.value.last().state, "The sender knows it waits for an answer")
        pc.answerAccess(phone.id, Feature.MESSAGES, allow = true)
        waitFor("delivered after allowing") { pcMsg.messages.value.lastOrNull()?.text == "third" && phoneMsg.messages.value.last().state == TextMessage.State.DELIVERED }
    }

    @Test
    fun aDeviceWithoutMessagesIsShownAsNotAnswering() {
        // The PC runs a version without messages: it ignores msg_text.
        val phone = node("Phone"); val pc = node("PC")
        val phoneMsg = MessageService(replyTimeoutMs = 600)
        phone.register(phoneMsg)
        phone.start(); pc.start()
        pair(phone, pc)
        waitFor("can send") { phoneMsg.canSend(pc.id) }
        assertTrue(phoneMsg.send(pc.id, "hello?"))
        waitFor("no reply") { phoneMsg.messages.value.single().state == TextMessage.State.NO_REPLY }
    }

    @Test
    fun askingTheUserIsNotMistakenForNoReply() {
        val phone = node("Phone"); val pc = node("PC")
        val phoneMsg = MessageService(replyTimeoutMs = 600); val pcMsg = MessageService()
        phone.register(phoneMsg); pc.register(pcMsg)
        phone.start(); pc.start()
        pair(phone, pc)
        pc.setAccess(phone.id, Feature.MESSAGES, Access.ASK)
        waitFor("can send") { phoneMsg.canSend(pc.id) }
        assertTrue(phoneMsg.send(pc.id, "may I?"))
        waitFor("waiting") { phoneMsg.messages.value.single().state == TextMessage.State.WAITING }
        Thread.sleep(900)
        assertEquals(TextMessage.State.WAITING, phoneMsg.messages.value.single().state)
        pc.answerAccess(phone.id, Feature.MESSAGES, allow = false)
        waitFor("refused") { phoneMsg.messages.value.single().state == TextMessage.State.REFUSED }
    }

    @Test
    fun notificationsAreForwardedOnlyWhenAllowedOnThePhone() {
        val dismissed = CopyOnWriteArrayList<String>()
        val source = object : NotificationService.NotificationSource {
            override val available = true
            override fun current() = listOf(NotificationService.Posted("k1", "Messages", "Asha", "See you at 6", 1000, true))
            override fun dismiss(key: String) { dismissed += key }
        }
        val phone = node("Phone"); val pc = node("PC")
        val phoneNt = NotificationService(source); val pcNt = NotificationService()
        phone.register(phoneNt); pc.register(pcNt)
        phone.start(); pc.start()
        pair(phone, pc)

        // Not allowed on the phone yet: the computer is told, and sees nothing.
        waitFor("state known") { pcNt.peers.value[phone.id]?.sharingThere == false }
        phoneNt.posted(NotificationService.Posted("k2", "Mail", "Hello", "body", 2000, true))
        Thread.sleep(300)
        assertTrue(pcNt.received.value[phone.id].isNullOrEmpty())

        // Allowed: what's showing arrives, then new ones and removals.
        phone.setAccess(pc.id, Feature.NOTIFICATIONS, Access.ALLOWED)
        waitFor("current sent") { pcNt.received.value[phone.id]?.any { it.key == "k1" && it.title == "Asha" } == true }
        phoneNt.posted(NotificationService.Posted("k3", "Calendar", "Meeting", "10:00", 3000, true))
        waitFor("new one") { pcNt.received.value[phone.id]?.firstOrNull()?.key == "k3" }
        phoneNt.removed("k3")
        waitFor("removed") { pcNt.received.value[phone.id]?.none { it.key == "k3" } == true }

        // Dismissing on the computer dismisses on the phone.
        pcNt.dismiss(phone.id, "k1")
        waitFor("dismissed on the phone") { "k1" in dismissed }

        // Withdrawn: the computer drops the list.
        phone.setAccess(pc.id, Feature.NOTIFICATIONS, Access.BLOCKED)
        waitFor("cleared") { pcNt.peers.value[phone.id]?.sharingThere == false && pcNt.received.value[phone.id].isNullOrEmpty() }
    }
}
