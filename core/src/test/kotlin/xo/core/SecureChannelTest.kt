package xo.core

import xo.core.crypto.Crypto
import xo.core.identity.FileIdentity
import xo.core.net.HandshakeException
import xo.core.net.SecureChannel
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class SecureChannelTest {
    private fun identity() = FileIdentity(Files.createTempDirectory("xo-id").toFile())

    @Test
    fun handshakeAuthenticatesAndEncrypts() {
        val alice = identity()
        val bob = identity()
        ServerSocket(0).use { ss ->
            val pool = Executors.newSingleThreadExecutor()
            val server = pool.submit<SecureChannel> {
                SecureChannel.establish(ss.accept(), bob, "Bob", "TestOS", 1, initiator = false)
            }
            val client = SecureChannel.establish(Socket("127.0.0.1", ss.localPort), alice, "Alice", "TestOS", 2, initiator = true)
            val srv = server.get()

            assertEquals(Crypto.deviceId(bob.publicKey), client.peerId)
            assertEquals(Crypto.deviceId(alice.publicKey), srv.peerId)
            assertEquals(client.pairingCode, srv.pairingCode)
            assertEquals("Bob", client.peerName)

            val payload = Crypto.random(100_000)
            client.send(payload)
            assertContentEquals(payload, srv.receive())
            srv.send("hi".toByteArray())
            assertEquals("hi", client.receive().decodeToString())
            client.close(); srv.close()
            pool.shutdown()
        }
    }

    @Test
    fun pairingCodesDifferPerConnection() {
        val alice = identity()
        val bob = identity()
        val codes = (1..3).map {
            ServerSocket(0).use { ss ->
                val pool = Executors.newSingleThreadExecutor()
                val f = pool.submit<SecureChannel> { SecureChannel.establish(ss.accept(), bob, "B", "T", 1, false) }
                val c = SecureChannel.establish(Socket("127.0.0.1", ss.localPort), alice, "A", "T", 2, true)
                f.get().close(); c.close(); pool.shutdown()
                c.pairingCode
            }
        }
        // Fresh ephemeral keys per connection => fresh codes (all three equal has probability 1e-12).
        assertNotEquals(1, codes.toSet().size)
    }

    @Test
    fun connectingToSelfIsRejected() {
        val me = identity()
        ServerSocket(0).use { ss ->
            val pool = Executors.newSingleThreadExecutor()
            pool.submit { runCatching { SecureChannel.establish(ss.accept(), me, "Me", "T", 1, false) } }
            assertFailsWith<HandshakeException> {
                SecureChannel.establish(Socket("127.0.0.1", ss.localPort), me, "Me", "T", 1, true)
            }
            pool.shutdown()
        }
    }
}
