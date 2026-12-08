package xo.core.screen

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** How the stream trades picture quality for speed. Each mode bounds the JPEG quality the stream may use. */
enum class StreamMode(val id: String, val label: String, val minQ: Float, val maxQ: Float, val fixedQ: Float) {
    PERFORMANCE("performance", "Performance", 0.30f, 0.60f, 0.50f),
    BALANCED("balanced", "Balanced", 0.40f, 0.78f, 0.65f),
    QUALITY("quality", "Quality", 0.55f, 0.90f, 0.82f);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: BALANCED
    }
}

/** Picture size relative to the computer's display. */
enum class StreamResolution(val id: String, val label: String, val scale: Float) {
    AUTO("auto", "Automatic", 1f),
    LOW("low", "Low · 50%", 0.5f),
    MEDIUM("medium", "Medium · 75%", 0.75f),
    HIGH("high", "High · 100%", 1f),
    CUSTOM("custom", "Custom", 1f);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** What the viewer asks for. Sent with sd_start and, when changed during a stream, sd_cfg. */
data class StreamSettings(
    /** Frames per second the viewer wants; the computer never goes above what it can capture. */
    val fps: Int = 60,
    val mode: StreamMode = StreamMode.BALANCED,
    val resolution: StreamResolution = StreamResolution.AUTO,
    /** Scale used with [StreamResolution.CUSTOM], 0.25..1. */
    val customScale: Float = 0.85f,
    /** Lower quality, then resolution, when the network queues frames; raise them again when it clears. */
    val adaptToNetwork: Boolean = true,
    /** Lower the frame rate when the computer can't capture and encode in time, so frames stay evenly paced. */
    val autoFrameRate: Boolean = true,
    /** Keep at most a couple of frames on the way, and react to queuing early. */
    val lowLatency: Boolean = true,
) {
    /** The scale the user fixed, or null when the stream picks it. */
    val fixedScale: Float?
        get() = when (resolution) {
            StreamResolution.AUTO -> if (adaptToNetwork) null else 1f
            StreamResolution.CUSTOM -> customScale.coerceIn(MIN_CUSTOM_SCALE, 1f)
            else -> resolution.scale
        }

    fun write(b: JsonObjectBuilder) {
        b.put("fps", fps); b.put("mode", mode.id); b.put("res", resolution.id); b.put("cs", customScale)
        b.put("adapt", adaptToNetwork); b.put("autoFps", autoFrameRate); b.put("ll", lowLatency)
    }

    companion object {
        const val MIN_CUSTOM_SCALE = 0.25f
        /** Frame rates offered; only those the computer and phone can both show are made available. */
        val FRAME_RATES = listOf(30, 45, 60, 90, 120)

        fun read(o: JsonObject) = StreamSettings(
            fps = o["fps"]?.jsonPrimitive?.intOrNull?.coerceIn(FRAME_RATES.first(), FRAME_RATES.last()) ?: 60,
            mode = StreamMode.of(o["mode"]?.jsonPrimitive?.contentOrNull),
            resolution = StreamResolution.of(o["res"]?.jsonPrimitive?.contentOrNull),
            customScale = o["cs"]?.jsonPrimitive?.floatOrNull ?: 0.85f,
            adaptToNetwork = o["adapt"]?.jsonPrimitive?.booleanOrNull ?: true,
            autoFrameRate = o["autoFps"]?.jsonPrimitive?.booleanOrNull ?: true,
            lowLatency = o["ll"]?.jsonPrimitive?.booleanOrNull ?: true,
        )

        /** Frame rates both sides can really show: up to the computer's display refresh and capture limit and the phone's screen. */
        fun supportedFrameRates(sourceMax: Int, viewerMax: Int): List<Int> =
            FRAME_RATES.filter { it <= min(sourceMax, viewerMax) }.ifEmpty { listOf(FRAME_RATES.first()) }
    }
}

/**
 * Decides, from acknowledgements only, how hard the stream may push. No buffering is added
 * to hide trouble: when frames start queueing (round trip well above the best seen recently)
 * quality drops first, then resolution, then frame rate; they come back once the queue is gone.
 *
 * Times are milliseconds on the caller's clock, so tests can drive it deterministically.
 *
 * [wired] selects the USB profile: a cable has no radio contention, so the stream starts at the
 * mode's highest quality instead of working up to it, and may keep a few more frames in flight.
 * The same congestion rules still apply, so a busy cable or computer is still handled.
 */
internal class Adaptation(settings: StreamSettings, private val maxFps: Int, val wired: Boolean = false) {
    var settings = settings
        private set
    var quality = startQuality(settings)
        private set
    var scale = settings.fixedScale ?: 1f
        private set
    var fps = min(settings.fps, maxFps)
        private set
    /** Frames that may be unacknowledged at once. */
    var window = 2
        private set

    private var srtt = -1.0
    private var minNow = Double.MAX_VALUE
    private var minPrev = Double.MAX_VALUE
    private var minRotatedAt = 0L
    private var frameCost = 0.0
    private var lastChange = 0L
    private var lastScaleChange = 0L
    private var lastFpsChange = 0L
    private var goodSince = -1L
    private var stalledAt = -10_000L
    private var lastAckAt = 0L
    private var acks = 0
    private var costs = 0

    val latencyMs: Int get() = if (srtt < 0) 0 else srtt.toInt()
    val baseLatencyMs: Int get() = minRtt().let { if (it == Double.MAX_VALUE) 0 else it.toInt() }
    val queueMs: Double get() = if (srtt < 0 || minRtt() == Double.MAX_VALUE) 0.0 else srtt - minRtt()
    val frameCostMs: Int get() = frameCost.toInt()
    private val targetQueue get() = if (settings.lowLatency) 25.0 else 60.0
    val congested get() = queueMs > targetQueue * 1.6
    /** Quality to resend still parts of the picture at, so text sharpens once movement stops. */
    val refineQuality get() = if (settings.adaptToNetwork) settings.mode.maxQ else settings.mode.fixedQ

    fun apply(s: StreamSettings) {
        val modeChanged = s.mode != settings.mode || s.adaptToNetwork != settings.adaptToNetwork
        settings = s
        if (modeChanged || !s.adaptToNetwork) quality = startQuality(s)
        quality = quality.coerceIn(s.mode.minQ, s.mode.maxQ)
        scale = s.fixedScale ?: scale
        fps = min(s.fps, maxFps)
    }

    private fun startQuality(s: StreamSettings) = if (wired && s.adaptToNetwork) s.mode.maxQ else s.mode.fixedQ

    private fun minRtt() = min(minNow, minPrev)

    /** A frame sent [rttMs] ago (capture and encode included) was drawn by the viewer. */
    fun onAck(rttMs: Double, now: Long) {
        lastAckAt = now
        // The stream's first frame is a cold full picture (capture set-up, JIT, a fresh TCP window):
        // it says nothing about the link from then on, so it doesn't steer anything.
        if (acks++ == 0) return
        srtt = if (srtt < 0) rttMs else srtt * 0.8 + rttMs * 0.2
        if (now - minRotatedAt > 5_000) { minPrev = minNow; minNow = Double.MAX_VALUE; minRotatedAt = now }
        minNow = min(minNow, rttMs)
    }

    /** Capture plus encode time of one frame (the first, cold one is ignored like its round trip). */
    fun onFrameCost(ms: Double) {
        if (costs++ == 0) return
        frameCost = if (frameCost == 0.0) ms else frameCost * 0.85 + ms * 0.15
    }

    /** The viewer stopped acknowledging for a while. */
    fun onStall(now: Long) {
        stalledAt = now
        srtt = -1.0
    }

    /**
     * [idle]: no frame is waiting for an acknowledgement (e.g. the screen is still). A link with
     * nothing on it has no queue, so an old congested reading is dropped instead of steering the
     * stream down for as long as nothing moves.
     */
    fun tick(now: Long, idle: Boolean = false) {
        if (idle && srtt >= 0 && now - lastAckAt > IDLE_MS && minRtt() != Double.MAX_VALUE) srtt = minRtt()
        val stalled = now - stalledAt < 1_500
        val bad = congested || stalled
        val healthy = !bad && queueMs < targetQueue * 0.6
        val scaleAdaptive = settings.fixedScale == null
        if (settings.adaptToNetwork) {
            when {
                bad && now - lastChange > 400 -> {
                    if (quality > settings.mode.minQ + 0.01f) {
                        quality = max(settings.mode.minQ, quality - 0.1f)
                    } else if (scaleAdaptive && scale > SCALES.last() + 0.01f) {
                        scale = SCALES.first { it < scale - 0.01f }
                        lastScaleChange = now
                    }
                    lastChange = now
                    goodSince = -1
                }
                healthy -> {
                    if (goodSince < 0) goodSince = now
                    if (now - goodSince > 2_000 && now - lastChange > 1_000) {
                        if (scaleAdaptive && scale < 1f && now - lastScaleChange > 4_000) {
                            scale = SCALES.last { it > scale + 0.01f }
                            lastScaleChange = now
                        } else if (quality < settings.mode.maxQ - 0.01f) {
                            quality = min(settings.mode.maxQ, quality + 0.05f)
                        }
                        lastChange = now
                    }
                }
                else -> goodSince = -1
            }
        }
        val wanted = min(settings.fps, maxFps)
        if (settings.autoFrameRate) {
            val budget = 1000.0 / fps
            val floor = quality <= settings.mode.minQ + 0.01f && (!scaleAdaptive || scale <= SCALES.last() + 0.01f)
            if ((frameCost > budget * 0.95 || (bad && floor)) && fps > RATES.first() && now - lastFpsChange > 1_500) {
                fps = RATES.last { it < fps }
                lastFpsChange = now
            } else if (healthy && fps < wanted && frameCost < 1000.0 / RATES.first { it > fps } * 0.7 && now - lastFpsChange > 4_000) {
                fps = min(wanted, RATES.first { it > fps })
                lastFpsChange = now
            }
        } else {
            fps = wanted
        }
        val base = minRtt()
        val pipe = if (base == Double.MAX_VALUE) 1 else ceil(base / (1000.0 / fps)).toInt()
        window = if (bad) 2 else (pipe + 1).coerceIn(2, if (settings.lowLatency) (if (wired) 6 else 4) else 8)
    }

    companion object {
        val SCALES = listOf(1f, 0.85f, 0.75f, 0.65f, 0.5f)
        val RATES = listOf(30, 45, 60, 90, 120)
        const val IDLE_MS = 300L
    }
}
