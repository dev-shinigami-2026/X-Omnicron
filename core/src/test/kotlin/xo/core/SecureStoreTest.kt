package xo.core

import xo.core.identity.FileIdentity
import xo.core.identity.deviceId
import xo.core.security.DataProtector
import xo.core.security.SecureStore
import xo.core.transfer.Direction
import xo.core.transfer.HistoryEntry
import xo.core.transfer.TransferState
import xo.core.transfer.openedWith
import xo.core.transfer.sealedWith
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Encryption of everything kept on disk. */
class SecureStoreTest {
    private val dirs = mutableListOf<File>()
    private val nodes = mutableListOf<OmnicronNode>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { SecureStore.forget(it); it.deleteRecursively() }
    }

    private fun dir() = Files.createTempDirectory("xo-store").toFile().also { dirs += it }

    /** Stands in for DPAPI / the Android Keystore: a reversible transform with its own label. */
    private object FakeKeyStore : DataProtector {
        override val label = "Test key store"
        override fun protect(data: ByteArray) = data.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun unprotect(data: ByteArray) = protect(data)
    }

    private fun File.contains(text: String) = readBytes().toString(Charsets.ISO_8859_1).contains(text)

    @Test
    fun filesAreEncryptedAuthenticatedAndSurviveARestart() {
        val d = dir()
        val store = SecureStore.open(d, FakeKeyStore)
        assertEquals("Test key store", store.protection)
        assertTrue(store.platformProtected)
        val f = File(d, "secret.json")
        store.writeText(f, """{"name":"Asha's laptop"}""")
        assertFalse(f.contains("Asha"), "Nothing readable on disk")
        assertTrue(SecureStore.isEncrypted(f.readBytes()))
        val first = f.readBytes()
        store.writeText(f, """{"name":"Asha's laptop"}""")
        assertNotEquals(first.toList(), f.readBytes().toList(), "A fresh nonce each write")

        // The data key is stored sealed by the key store, not as is.
        val keyFile = File(d, "storage.key")
        assertEquals(1, keyFile.readBytes()[0].toInt())

        // A restart opens the same key.
        SecureStore.forget(d)
        assertEquals("""{"name":"Asha's laptop"}""", SecureStore.open(d, FakeKeyStore).readText(f))

        // A file moved into another's place fails: its name is authenticated.
        val other = File(d, "other.json")
        f.copyTo(other)
        assertNull(SecureStore.open(d, FakeKeyStore).readText(other))
        assertTrue(d.listFiles()!!.any { it.name.startsWith("other.json.unreadable-") }, "Kept aside, not deleted")

        // One changed byte is detected.
        val bytes = f.readBytes().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }
        f.writeBytes(bytes)
        assertNull(SecureStore.open(d, FakeKeyStore).readText(f))
    }

    @Test
    fun plainFilesFromEarlierVersionsAreEncryptedOnFirstRead() {
        val d = dir()
        val f = File(d, "settings.json").apply { writeText("""{"name":"Old PC"}""") }
        val store = SecureStore.open(d, null)
        assertEquals("an owner-only key file", store.protection)
        assertEquals("""{"name":"Old PC"}""", store.readText(f))
        assertFalse(f.contains("Old PC"))
        assertEquals("""{"name":"Old PC"}""", store.readText(f))
    }

    @Test
    fun keyIsSealedOnceAKeyStoreBecomesAvailable() {
        val d = dir()
        val f = File(d, "a.txt")
        SecureStore.open(d, null).writeText(f, "hello")
        assertEquals(0, File(d, "storage.key").readBytes()[0].toInt())
        SecureStore.forget(d)
        assertEquals("hello", SecureStore.open(d, FakeKeyStore).readText(f))
        assertEquals(1, File(d, "storage.key").readBytes()[0].toInt())
    }

    @Test
    fun historyFieldsAreSealed() {
        val store = SecureStore.open(dir(), null)
        val e = HistoryEntry("id1", "peer", "Asha's phone", Direction.RECEIVE, "holiday.jpg", 1, 10, TransferState.COMPLETED, 1, 2, "Downloads/holiday.jpg", null)
        val sealed = e.sealedWith(store)
        assertFalse(listOf(sealed.peerName, sealed.title, sealed.savedTo!!).any { "Asha" in it || "holiday" in it })
        assertEquals(e, sealed.openedWith(store))
        assertEquals(e, e.openedWith(store), "Plain entries from earlier versions read as they are")
    }

    @Test
    fun aPairedNodeKeepsNothingReadableOnDisk() {
        fun node(name: String, d: File): OmnicronNode {
            val udp = DatagramSocket(0).use { it.localPort }
            val store = SecureStore.open(d, FakeKeyStore)
            return OmnicronNode(
                FileIdentity(d, store), d, name, "TestOS",
                NodeConfig(tcpPort = 0, discoveryPort = udp, beaconPorts = listOf(udp), useBroadcast = false, beaconIntervalMs = 250, tickMs = 200, pingIntervalMs = 300, protector = FakeKeyStore),
                logger = { println(it) },
            ).also { nodes += it; it.start() }
        }
        val pcDir = dir()
        val pc = node("Workstation-Alpha", pcDir)
        val phone = node("Pocket-Beta", dir())
        phone.connectToAddress("127.0.0.1:${pc.local.value.port}")
        waitFor { pc.devices.value.any { it.status == DeviceStatus.PAIRING } && phone.devices.value.any { it.status == DeviceStatus.PAIRING } }
        pc.acceptPairing(phone.id); phone.acceptPairing(pc.id)
        waitFor { pc.devices.value.any { it.id == phone.id && it.status == DeviceStatus.CONNECTED } }
        pc.setAlias(phone.id, "My phone")
        pc.stop()

        val written = pcDir.walkTopDown().filter { it.isFile && it.name != "identity.pub" && it.name != "tls-cert.der" }.toList()
        assertTrue(written.any { it.name == "trusted-devices.json" } && written.any { it.name == "security-log.jsonl" } && written.any { it.name == "tls-key.der" })
        for (f in written) {
            for (secret in listOf("Pocket-Beta", "My phone", phone.id, "Workstation-Alpha", "SESSION_START")) {
                if (f.contains(secret)) fail("${f.name} contains \"$secret\" in the clear")
            }
        }
        // Private keys are encrypted too.
        assertTrue(SecureStore.isEncrypted(File(pcDir, "identity.key").readBytes()))
        assertTrue(SecureStore.isEncrypted(File(pcDir, "tls-key.der").readBytes()))

        // And everything reads back after a restart: same identity, still trusted, history intact.
        SecureStore.forget(pcDir)
        val again = node("Workstation-Alpha", pcDir)
        assertEquals(pc.id, again.id)
        assertTrue(again.devices.value.any { it.id == phone.id && it.trusted && it.name == "My phone" })
        assertTrue(again.securityLog.events.value.isNotEmpty())
        assertTrue(again.securityLog.verify().ok)
    }

    @Test
    fun existingPlainDataFolderIsMigrated() {
        val d = dir()
        // An identity and TLS key written the old way.
        val oldId = FileIdentity(d).deviceId
        File(d, "settings.json").writeText("""{"name":"Legacy-Name"}""")
        val store = SecureStore.open(d, FakeKeyStore)
        val identity = FileIdentity(d, store)
        assertEquals(oldId, identity.deviceId, "Same identity after migration")
        assertTrue(SecureStore.isEncrypted(File(d, "identity.key").readBytes()))
        assertEquals("""{"name":"Legacy-Name"}""", store.readText(File(d, "settings.json")))
        assertFalse(File(d, "settings.json").contains("Legacy-Name"))
        assertContentEquals(identity.publicKey, File(d, "identity.pub").readBytes())
    }

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        fail("Timed out")
    }
}
