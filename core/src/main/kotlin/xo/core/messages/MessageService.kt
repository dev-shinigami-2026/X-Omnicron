package xo.core.messages

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import xo.core.service.Access
import xo.core.service.Feature
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** One text message, sent or received. */
data class TextMessage(
    val id: String,
    val peerId: String,
    val peerName: String,
    val text: String,
    val at: Long,
    val incoming: Boolean,
    val state: State,
) {
    /** WAITING: the other device asks its user first. NO_REPLY: connected, but no answer in time (an older X Omnicron there ignores messages). */
    enum class State { SENDING, WAITING, DELIVERED, REFUSED, FAILED, NO_REPLY, RECEIVED }

    /** The first web link in the text, if any: the UI offers to open it. */
    val link: String? get() = LINK.find(text)?.value?.trimEnd('.', ',', ')', ']', '!', '?', ';', ':')

    companion object {
        private val LINK = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    }
}

sealed class MessageEvent {
    data class Received(val message: TextMessage) : MessageEvent()
    data class Refused(val peerName: String) : MessageEvent()
}

/**
 * Text and links between trusted devices, like a short note to yourself: copy a link on the
 * phone, read it on the computer. Received text is only shown; a link opens only when the user
 * chooses to. Receiving needs [Feature.MESSAGES] here.
 *
 * Messages: msg_text {id, text, at}, answered with msg_ok {id} or msg_no {id} (not allowed).
 * The conversation is kept in memory only (the last [KEEP] messages), never written to disk.
 */
class MessageService(
    private val logger: (String) -> Unit = {},
    /** How long a sent message may wait for "delivered" before it shows as unanswered. */
    private val replyTimeoutMs: Long = 15_000,
) : PeerService {
    override val channel = 5
    override val controlPrefix = "msg_"

    private val links = ConcurrentHashMap<String, PeerLink>()
    /** Messages waiting for the user's answer ("ask every time"), per device. */
    private val pending = ConcurrentHashMap<String, List<Pair<String, String>>>()
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "xo-messages").apply { isDaemon = true } }

    private val _messages = MutableStateFlow<List<TextMessage>>(emptyList())
    /** Oldest first. */
    val messages: StateFlow<List<TextMessage>> = _messages.asStateFlow()
    private val _events = MutableSharedFlow<MessageEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<MessageEvent> = _events.asSharedFlow()

    /** Devices a message can be sent to right now. */
    fun canSend(peerId: String) = links[peerId]?.isOpen == true

    /** Sends [text] to [peerId]. False if the text is empty, too long, or the device isn't connected. Safe on a UI thread. */
    fun send(peerId: String, text: String): Boolean {
        val body = text.trim()
        if (body.isEmpty() || body.length > MAX_CHARS) return false
        val link = links[peerId]?.takeIf { it.isOpen } ?: return false
        val m = TextMessage(UUID.randomUUID().toString(), peerId, link.peerName, body, System.currentTimeMillis(), incoming = false, state = TextMessage.State.SENDING)
        add(m)
        worker.execute {
            val ok = link.sendControl("msg_text") { put("id", m.id); put("text", m.text); put("at", m.at) }
            if (!ok) setState(m.id, TextMessage.State.FAILED)
        }
        // A device on the "ask" setting answers once its user decides, which can take longer: only
        // a message still waiting with no answer at all is marked. A late answer still updates it.
        worker.schedule({
            _messages.update { list -> list.map { if (it.id == m.id && it.state == TextMessage.State.SENDING) it.copy(state = TextMessage.State.NO_REPLY) else it } }
        }, replyTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return true
    }

    fun clear(peerId: String? = null) = _messages.update { list -> if (peerId == null) emptyList() else list.filter { it.peerId != peerId } }

    override fun onConnected(link: PeerLink) { links[link.peerId] = link }

    override fun onDisconnected(link: PeerLink) {
        if (links[link.peerId] === link) {
            links.remove(link.peerId)
            pending.remove(link.peerId)
        }
        _messages.update { list -> list.map { if (it.peerId == link.peerId && it.state == TextMessage.State.SENDING) it.copy(state = TextMessage.State.FAILED) else it } }
    }

    override fun onControl(link: PeerLink, type: String, message: JsonObject) {
        val id = message["id"]?.jsonPrimitive?.contentOrNull ?: return
        when (type) {
            "msg_text" -> {
                val text = message["text"]?.jsonPrimitive?.contentOrNull?.take(MAX_CHARS) ?: return
                when {
                    link.request(Feature.MESSAGES) -> deliver(link, id, text)
                    // "Ask every time": the user here is being asked; hold the message for the answer.
                    link.access(Feature.MESSAGES) == Access.ASK && !link.isAllowed(Feature.MESSAGES) && pending[link.peerId].orEmpty().size < MAX_PENDING ->
                    {
                        pending.compute(link.peerId) { _, l -> l.orEmpty() + (id to text) }
                        holding(link, id)
                    }
                    else -> refuse(link, id)
                }
            }
            "msg_ok" -> setState(id, TextMessage.State.DELIVERED)
            "msg_wait" -> setState(id, TextMessage.State.WAITING)
            "msg_no" -> {
                setState(id, TextMessage.State.REFUSED)
                _events.tryEmit(MessageEvent.Refused(link.peerName))
            }
        }
    }

    override fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {
        if (feature != Feature.MESSAGES) return
        val held = pending.remove(link.peerId).orEmpty()
        held.forEach { (id, text) -> if (allowed) deliver(link, id, text) else refuse(link, id) }
    }

    private fun deliver(link: PeerLink, id: String, text: String) {
        val m = TextMessage(id, link.peerId, link.peerName, text, System.currentTimeMillis(), incoming = true, state = TextMessage.State.RECEIVED)
        add(m)
        _events.tryEmit(MessageEvent.Received(m))
        worker.execute { link.sendControl("msg_ok") { put("id", id) } }
        logger("[messages] Message from ${link.peerName} (${text.length} characters)")
    }

    private fun refuse(link: PeerLink, id: String) {
        logger("[messages] Refused a message from ${link.peerName}: not allowed here")
        worker.execute { link.sendControl("msg_no") { put("id", id) } }
    }

    private fun add(m: TextMessage) = _messages.update { (it + m).takeLast(KEEP) }

    private fun setState(id: String, s: TextMessage.State) =
        _messages.update { list -> list.map { if (it.id == id && !it.incoming) it.copy(state = s) else it } }

    /** Tells the sender its message is waiting for this user's answer, so it isn't marked unanswered. */
    private fun holding(link: PeerLink, id: String) = worker.execute { link.sendControl("msg_wait") { put("id", id) } }

    companion object {
        const val MAX_CHARS = 20_000
        const val KEEP = 200
        const val MAX_PENDING = 20
    }
}
