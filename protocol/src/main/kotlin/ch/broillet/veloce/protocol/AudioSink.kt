package ch.broillet.veloce.protocol

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

class AudioSink internal constructor(
    private val offer: AudioOffer,
    private val send: (Int, ByteArray, Int?) -> Unit,
    private val control: (Int, ByteArray) -> Unit,
    private val events: CarSessionEvents,
) : Closeable {
    private val window = AckWindow(2_000, "audio")
    private var configured = false
    private var closed = false
    private var playing = false
    private var requested = false
    private var epoch = 100
    private var underflows = 0
    private var selected: AudioMode? = null
    private var setupDeadline = 0L
    private var advertisedWindow = 1
    private var lastAckAt = 0L
    private var slowAckIntervalUs = 0L
    private var batchAcks = false
    private var startupRecovered = false
    private var temporaryLoss = false
    private var sourceLost = false
    @Volatile var pcmChunkMs = 20
        private set
    val mode: AudioMode get() = checkNotNull(selected)
    val readyForMedia: Boolean @Synchronized get() = streamId >= 0 && !closed
    @Volatile var streamId: Int = -1
        private set

    @Synchronized internal fun receive(id: Int, bytes: ByteArray) {
        if (closed) return
        try {
            val message = Proto(bytes)
            when (id) {
                8 -> {
                    if (message.number(1, -1) != 0L) throw IOException("The car refused the media audio channel")
                    send(0x8000, Proto.build { number(1, offer.codec.toLong()) }, null)
                    if (offer.canUseAdvertisedConfig) setupDeadline = System.nanoTime() + 1_500_000_000L
                }
                0x8003 -> {
                    if (message.number(1) == 1L) return
                    if (message.number(1) != 2L) throw IOException("The car's audio decoder is not ready")
                    val mode = offer.choose(message.integers(3).ifEmpty { listOf(0) })
                    advertisedWindow = message.number(2, 1).coerceIn(1, 4096).toInt()
                    if (configured && selected != mode) throw IOException("The car changed its active audio configuration")
                    ready(mode)
                }
                0x8004 -> acknowledge(message)
                0x800B -> {
                    underflows++
                    if (underflows == 1 || underflows % 50 == 0) events.diagnostic("Car audio underflows: $underflows")
                }
                255 -> if (bytes.isEmpty() && setupDeadline != 0L) useAdvertisedConfig()
                    else throw IOException("The car rejected media audio setup ($id)")
                65535 -> throw IOException("The car rejected media audio setup ($id)")
            }
        } catch (error: IOException) {
            close()
            events.audioError(error.message ?: "Media audio negotiation failed")
        }
    }

    @Synchronized internal fun checkSetup() {
        if (!closed && setupDeadline != 0L && System.nanoTime() >= setupDeadline) useAdvertisedConfig()
    }

    private fun useAdvertisedConfig() {
        events.diagnostic("No usable audio setup reply; trying the one advertised PCM configuration")
        ready(offer.choose(listOf(0)))
    }

    private fun ready(mode: AudioMode) {
        updateWindow(mode)
        setupDeadline = 0L
        if (configured) return
        selected = mode
        configured = true
        events.diagnostic("Media audio channel ${offer.channel}: ${mode.description}, window=$advertisedWindow")
        events.audio(this)
    }

    private fun updateWindow(mode: AudioMode = this.mode) {
        window.limit = if (mode.codec != 1 || batchAcks || startupRecovered) advertisedWindow
            else minOf(advertisedWindow, (500 / pcmChunkMs).coerceAtLeast(1))
    }

    private fun acknowledge(message: Proto) {
        if (streamId < 0 || message.number(1, -1) != streamId.toLong()) return
        val count = message.number(2, 1).coerceIn(0, advertisedWindow.toLong()).toInt()
        if (count == 0) return
        val now = System.nanoTime()
        val wasFull = window.full(streamId)
        if (mode.codec == 1 && count > 1 && advertisedWindow > window.limit) {
            batchAcks = true
            updateWindow()
        } else if (mode.codec == 1 && count == 1 && wasFull && lastAckAt != 0L && !batchAcks) {
            val intervalUs = (now - lastAckAt) / 1_000
            slowAckIntervalUs = if (slowAckIntervalUs == 0L) intervalUs else (slowAckIntervalUs * 3 + intervalUs) / 4
            if (slowAckIntervalUs > pcmChunkMs * 1_500L) {
                pcmChunkMs = ((slowAckIntervalUs + 9_999) / 10_000 * 10).coerceAtMost(160).toInt()
                updateWindow()
            }
        }
        lastAckAt = now
        window.acknowledge(streamId, count)
    }

    @Synchronized fun playing(value: Boolean) {
        if (closed || !configured || temporaryLoss || playing == value || value && sourceLost) return
        playing = value
        if (value) {
            requested = true
            control(18, Proto.build { number(1, 1) })
            events.diagnostic("Requesting car media audio focus")
        } else stop()
    }

    @Synchronized fun resumeAfterSourceLoss() {
        if (!sourceLost) return
        sourceLost = false
        playing(true)
    }

    @Synchronized fun stopPlayback() {
        if (!closed) {
            playing = false
            sourceLost = false
            stop()
        }
    }

    @Synchronized internal fun focus(state: Int) {
        if (closed || !requested) return
        events.diagnostic("Car audio focus: $state")
        when (state) {
            1, 2, 6 -> if (playing && streamId < 0) {
                temporaryLoss = false
                startStream()
            }
            3 -> { playing = false; stop(); sourceLost = true }
            5 -> { temporaryLoss = true; suspendStream() }
            4 -> Unit // The head unit ducks its media sink.
        }
        events.audioFocus(state)
    }

    private fun startStream() {
        val id = ++epoch
        window.reset(id)
        lastAckAt = 0L
        slowAckIntervalUs = 0L
        send(0x8001, Proto.build { number(1, id.toLong()); number(2, mode.index.toLong()) }, null)
        streamId = id
    }

    fun config(bytes: ByteArray, stream: Int): Boolean = packet(1, bytes, stream)

    fun write(bytes: ByteArray, timestampUs: Long, stream: Int): Boolean =
        packet(0, ByteBuffer.allocate(8 + bytes.size).putLong(timestampUs).put(bytes).array(), stream)

    private fun packet(id: Int, body: ByteArray, stream: Int): Boolean {
        if (!accepts(stream)) return false
        if (!window.acquire(stream, 650, failOnTimeout = false)) {
            synchronized(this) {
                if (!accepts(stream)) return false
                if (mode.codec == 1 && !startupRecovered && window.full(stream)) {
                    startupRecovered = true
                    if (window.limit < advertisedWindow) {
                        updateWindow()
                    } else if (lastAckAt == 0L) {
                        pcmChunkMs = maxOf(pcmChunkMs, (600 + advertisedWindow - 1) / advertisedWindow)
                        suspendStream()
                        startStream()
                        events.diagnostic("Car waited for audio before acknowledging; retrying with ${pcmChunkMs} ms PCM chunks")
                        return false
                    }
                }
            }
            if (!window.acquire(stream)) return false
        }
        return synchronized(this) {
            if (!accepts(stream)) false else {
                send(id, body, stream)
                true
            }
        }
    }

    internal fun accepts(stream: Int): Boolean = stream >= 0 && streamId == stream

    private fun suspendStream() {
        if (streamId >= 0) send(0x8002, ByteArray(0), null)
        streamId = -1
        window.reset(++epoch)
    }

    private fun stop() {
        suspendStream()
        if (requested) control(18, Proto.build { number(1, 4) })
        requested = false
        temporaryLoss = false
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        try { stop() } finally { window.close() }
    }
}
