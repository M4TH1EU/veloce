package ch.broillet.veloce.protocol

import java.nio.ByteBuffer

interface VideoFrames {
    fun videoConfig(bytes: ByteArray)
    fun videoFrame(bytes: ByteArray, timestampUs: Long, keyFrame: Boolean, waitForCredit: Boolean = true): Boolean
    fun wantsVideoKeyFrame(): Boolean
}

internal class ClusterVideo(
    val channel: Int,
    private val modes: List<VideoMode>,
    private val sendControl: (Int, ByteArray) -> Unit,
    private val enqueue: (Int, ByteArray, Int) -> Boolean,
    private val display: (VideoMode?, VideoFrames) -> Unit,
) : VideoFrames {
    private val window = AckWindow(stream = "cluster video")
    private var mode: VideoMode? = null
    private var settingUp = false
    private var wanted = false
    private var active = false
    private var presented = false
    @Volatile private var visible = false
    @Volatile private var epoch = 0
    private var configuration: ByteArray? = null
    private var needKey = true
    private var needConfig = true
    private var lastCredit = 0L

    @Synchronized fun want(value: Boolean) {
        if (wanted == value) return
        wanted = value
        if (mode != null) requestFocus()
        if (!value) {
            stopStream()
            if (presented) display(null, this)
            presented = false
            configuration = null
        }
    }

    @Synchronized fun receive(id: Int, payload: ByteArray) {
        val body = Proto(payload)
        when (id) {
            7, 8 -> if (!settingUp && (id == 7 || body.number(1, -1) == 0L)) {
                settingUp = true
                sendControl(0x8000, Proto.build { number(1, 3) })
            }
            0x8003 -> if (body.number(1) == 2L) {
                val indices = body.integers(3).ifEmpty { modes.map(VideoMode::index) }.toSet()
                window.limit = body.number(2, 1).coerceIn(1, 4).toInt()
                val previous = mode
                mode = modes.filter { it.index in indices }.minByOrNull { it.width * it.height }
                    ?.let { selected -> selected.copy(fps = minOf(selected.fps, 15)) }
                if (wanted && previous == null && mode != null) requestFocus()
            }
            0x8008 -> {
                val projected = body.number(1) in setOf(1L, 4L)
                val selected = mode
                if (wanted && projected && selected != null && !visible) {
                    window.reset(++epoch)
                    needKey = true
                    needConfig = true
                    sendControl(0x8001, Proto.build { number(1, epoch.toLong()); number(2, selected.index.toLong()) })
                    lastCredit = System.nanoTime()
                    active = true
                    visible = true
                    if (!presented) { presented = true; display(selected, this) }
                } else if (!projected) stopStream()
            }
            0x8004 -> if (body.number(1, -1) == epoch.toLong()) {
                lastCredit = System.nanoTime()
                window.acknowledge(epoch, body.number(2, 1).coerceIn(0, 4).toInt())
            }
            0x800D -> mode?.let { current ->
                val insets = body.bytes(1)?.let(::Proto)?.let { displayInsets(it, current.width, current.height) } ?: return
                val changed = current.copy(insets = insets)
                mode = changed
                if (presented && changed != current) display(changed, this)
            }
        }
    }

    private fun requestFocus() = sendControl(0x8007, Proto.build {
        number(1, channel.toLong()); number(2, if (wanted) 1 else 2); number(3, if (wanted) 0 else 2)
    })

    private fun stopStream() {
        visible = false
        if (active) sendControl(0x8002, ByteArray(0))
        active = false
        window.reset(++epoch)
    }

    @Synchronized fun releaseIfStalled() {
        if (visible && window.full(epoch) && System.nanoTime() - lastCredit > 5_000_000_000L) want(false)
    }

    fun accepts(generation: Int) = visible && generation == epoch

    @Synchronized override fun videoConfig(bytes: ByteArray) {
        if (!bytes.contentEquals(configuration)) {
            configuration = bytes
            needConfig = true
            needKey = true
        }
    }

    @Synchronized override fun wantsVideoKeyFrame() = visible && needKey && !window.full(epoch)

    @Synchronized override fun videoFrame(bytes: ByteArray, timestampUs: Long, keyFrame: Boolean, waitForCredit: Boolean): Boolean {
        if (!visible || needKey && !keyFrame) return false
        if (needConfig) {
            val config = configuration ?: return false
            if (!packet(1, config)) return false
            needConfig = false
        }
        val frame = ByteBuffer.allocate(8 + bytes.size).putLong(timestampUs).put(bytes).array()
        val sent = packet(0, frame)
        needKey = !sent
        return sent
    }

    private fun packet(id: Int, bytes: ByteArray): Boolean {
        if (!window.acquire(epoch, 0, failOnTimeout = false)) return false
        if (enqueue(id, bytes, epoch)) return true
        window.acknowledge(epoch, 1)
        return false
    }
}
