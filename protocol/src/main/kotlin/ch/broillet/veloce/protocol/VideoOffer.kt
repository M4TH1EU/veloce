package ch.broillet.veloce.protocol

import java.io.IOException
import kotlin.math.abs

enum class VideoPreference(internal val targetPixels: Int, internal val lowLoad: Boolean = false) {
    AUTO(1280 * 720), LOW_LOAD(800 * 480, true), SMALL(800 * 480), HD(1280 * 720), FULL_HD(1920 * 1080)
}

data class VideoInsets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        fun centered(horizontal: Int, vertical: Int) =
            VideoInsets(horizontal / 2, vertical / 2, horizontal - horizontal / 2, vertical - vertical / 2)
    }
}

internal fun displayInsets(uiConfig: Proto, width: Int, height: Int): VideoInsets? {
    val margins = uiConfig.bytes(1)?.let(::Proto) ?: return null
    val top = margins.number(1)
    val bottom = margins.number(2)
    val left = margins.number(3)
    val right = margins.number(4)
    if (left !in 0L until width || right !in 0L until width || left + right >= width ||
        top !in 0L until height || bottom !in 0L until height || top + bottom >= height ||
        left + right + top + bottom == 0L) return null
    return VideoInsets(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
}

data class VideoMode(
    val index: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
    val density: Int,
    val cropX: Int,
    val cropY: Int,
    val touchWidth: Int = width - cropX,
    val touchHeight: Int = height - cropY,
    val insets: VideoInsets = VideoInsets.centered(cropX, cropY),
    val pixelAspectE4: Int = 10_000,
)

class VideoOffer(discovery: Proto) {
    private val services = discovery.messages(1)
    private val video = services.firstOrNull { service ->
        val sink = service.bytes(3)?.let(::Proto)
        sink != null && sink.number(1) == 3L && sink.messages(4).isNotEmpty() && sink.number(6) == 0L && sink.number(7) == 0L
    } ?: throw IOException("The car did not offer a main H.264 display")
    val channel = video.number(1).toInt().also { if (it !in 1..255) throw IOException("Invalid video channel") }
    private val input = services.firstOrNull { it.bytes(4)?.let(::Proto)?.number(5) == 0L }
    val inputChannel = input?.number(1)?.toInt()?.takeIf { it in 1..255 }
        .also { if (it == channel) throw IOException("Video and input share a channel ID") }
    private val inputService = input?.bytes(4)?.let(::Proto)
    val keys = inputService?.integers(1).orEmpty().filter { it in SUPPORTED_KEYS }.distinct()
    private val touchscreen = inputService?.messages(2)?.firstOrNull { it.number(4) == 0L }
    private val touchWidth = touchscreen?.number(1)?.takeIf { it in 1..65535 }?.toInt()
    private val touchHeight = touchscreen?.number(2)?.takeIf { it in 1..65535 }?.toInt()
    val modes = readVideoModes(Proto(checkNotNull(video.bytes(3))), touchWidth, touchHeight)

    fun choose(indices: List<Int>, preference: VideoPreference = VideoPreference.AUTO): VideoMode = modes.filter { it.index in indices }
        .minWithOrNull(compareBy({ abs(it.width * it.height - preference.targetPixels) }, { if (preference.lowLoad) it.fps else 0 }))
        ?: throw IOException("The car offered no supported H.264 video configuration")

    internal fun updateUi(mode: VideoMode, ui: Proto): VideoMode {
        if (ui.bytes(1) == null) return mode
        val margins = displayInsets(ui, mode.width, mode.height) ?: VideoInsets.centered(mode.cropX, mode.cropY)
        return mode.copy(insets = margins, touchWidth = touchWidth ?: (mode.width - margins.left - margins.right),
            touchHeight = touchHeight ?: (mode.height - margins.top - margins.bottom))
    }

    companion object {
        val SUPPORTED_KEYS = setOf(3, 4, 5, 6, 19, 20, 21, 22, 23, 66, 79, 84, 85, 87, 88, 126, 127, 219, 231, 65536, 65541)
    }
}

internal fun readVideoModes(sink: Proto, touchWidth: Int? = null, touchHeight: Int? = null): List<VideoMode> =
    sink.messages(4).mapIndexedNotNull { index, config ->
        val dimensions = when (config.number(1).toInt()) {
            1 -> 800 to 480
            2 -> 1280 to 720
            3 -> 1920 to 1080
            6 -> 720 to 1280
            7 -> 1080 to 1920
            else -> return@mapIndexedNotNull null
        }
        if (config.number(10, 3) != 3L) return@mapIndexedNotNull null
        val cropX = config.number(3)
        val cropY = config.number(4)
        if (cropX !in 0L until dimensions.first || cropY !in 0L until dimensions.second) return@mapIndexedNotNull null
        val margins = config.bytes(11)?.let(::Proto)?.let { displayInsets(it, dimensions.first, dimensions.second) }
            ?: VideoInsets.centered(cropX.toInt(), cropY.toInt())
        VideoMode(index, dimensions.first, dimensions.second, if (config.number(2) == 1L) 60 else 30,
            config.number(5, 160).toInt().let { if (it == 0) 160 else it.coerceIn(80, 640) },
            cropX.toInt(), cropY.toInt(),
            touchWidth ?: (dimensions.first - margins.left - margins.right),
            touchHeight ?: (dimensions.second - margins.top - margins.bottom),
            margins, config.number(8).takeIf { it in 5_000..20_000 }?.toInt() ?: 10_000)
    }
