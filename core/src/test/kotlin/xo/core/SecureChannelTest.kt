package xo.core

import xo.core.crypto.Crypto
import xo.core.identity.FileIdentity
import xo.core.net.HandshakeException
import xo.core.net.SecureChannel
import xo.core.net.TlsIdentity
import javax.net.ssl.SSLSocket
import kotlin.test.assertTrue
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

    private fun tlsIdentity() = TlsIdentity(Files.createTempDirectory("xo-tls").toFile())

    @Test
    fun connectionsUseTls13AndKeepTheirCertificate() {
        val dir = Files.createTempDirectory("xo-tls").toFile()
        val bobTls = TlsIdentity(dir)
        // The certificate is stored and reused, not regenerated on each start.
        assertContentEquals(bobTls.fingerprint, TlsIdentity(dir).fingerprint)
        val alice = identity()
        val bob = identity()
        ServerSocket(0).use { ss ->
            val pool = Executors.newSingleThreadExecutor()
            val server = pool.submit<SecureChannel> { SecureChannel.establish(ss.accept(), bob, "Bob", "T", 1, false, bobTls) }
            val client = SecureChannel.establish(Socket("127.0.0.1", ss.localPort), alice, "Alice", "T", 2, true, tlsIdentity())
            val srv = server.get()
            assertTrue(client.security.startsWith("TLS 1.3"), client.security)
            assertTrue(srv.security.startsWith("TLS 1.3"), srv.security)
            assertTrue(client.socket is SSLSocket)
            assertEquals(client.pairingCode, srv.pairingCode)
            val payload = Crypto.random(300_000)
            // Read while sending: a 300 KB write blocks until the other side reads it.
            val received = pool.submit<ByteArray> { srv.receive() }
            client.send(payload)
            assertContentEquals(payload, received.get())
            client.close(); srv.close(); pool.shutdown()
        }
    }

    /**
     * A middleman with its own TLS certificates terminates TLS towards each device and relays
     * the decrypted bytes unchanged. The TLS certificates are bound into the signed handshake,
     * so both devices must refuse the connection.
     */
    @Test
    fun tlsMiddlemanIsDetected() {
        val alice = identity()
        val bob = identity()
        val mitmToAlice = tlsIdentity()
        val mitmToBob = tlsIdentity()
        val pool = Executors.newCachedThreadPool()
        ServerSocket(0).use { bobServer ->
            ServerSocket(0).use { mitmServer ->
                val bobResult = pool.submit<Result<SecureChannel>> {
                    runCatching { SecureChannel.establish(bobServer.accept(), bob, "Bob", "T", 1, false, tlsIdentity()) }
                }
                pool.submit {
                    runCatching {
                        val fromAlice = mitmToAlice.wrap(mitmServer.accept(), client = false)
                        val toBob = mitmToBob.wrap(Socket("127.0.0.1", bobServer.localPort), client = true)
                        fun pipe(a: Socket, b: Socket) = pool.submit {
                            runCatching {
                                val buf = ByteArray(16 * 1024)
                                val input = a.getInputStream()
                                val out = b.getOutputStream()
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    out.flush()
                                }
                            }
                            runCatching { b.close() }
                        }
                        pipe(fromAlice, toBob)
                        pipe(toBob, fromAlice)
                    }
                }
                val aliceResult = runCatching {
                    SecureChannel.establish(Socket("127.0.0.1", mitmServer.localPort), alice, "Alice", "T", 2, true, tlsIdentity())
                }
                assertTrue(aliceResult.exceptionOrNull() is HandshakeException, "Alice must refuse: ${aliceResult.exceptionOrNull()}")
                assertTrue(bobResult.get().isFailure, "Bob must refuse the relayed connection")
            }
        }
        pool.shutdownNow()
    }

    @Test
    fun plainClientCannotTalkToATlsDevice() {
        val bob = identity()
        ServerSocket(0).use { ss ->
            val pool = Executors.newSingleThreadExecutor()
            val server = pool.submit<Result<SecureChannel>> { runCatching { SecureChannel.establish(ss.accept(), bob, "Bob", "T", 1, false, tlsIdentity()) } }
            assertFailsWith<HandshakeException> {
                SecureChannel.establish(Socket("127.0.0.1", ss.localPort), identity(), "Old", "T", 2, true)
            }
            assertTrue(server.get().isFailure)
            pool.shutdown()
        }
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
