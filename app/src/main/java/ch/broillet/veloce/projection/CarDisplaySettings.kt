package ch.broillet.veloce.projection

import ch.broillet.veloce.protocol.VideoInsets
import ch.broillet.veloce.protocol.VideoMode
import ch.broillet.veloce.protocol.VideoPreference

enum class ScreenFit { AUTO, CROP, SQUASH }

data class CarDisplaySettings(
    val quality: VideoPreference = VideoPreference.AUTO,
    val density: Int = 0,
    val mapDensity: Int = 0,
    val fit: ScreenFit = ScreenFit.AUTO,
    val visibleWidth: Int = 0,
    val visibleHeight: Int = 0,
    val touchWidth: Int = 0,
    val touchHeight: Int = 0,
) {
    fun screen(mode: VideoMode): ScreenSpec {
        val width = visibleWidth.takeIf { it in 64..mode.width } ?: (mode.width - mode.insets.left - mode.insets.right)
        val height = visibleHeight.takeIf { it in 64..mode.height } ?: (mode.height - mode.insets.top - mode.insets.bottom)
        val insets = when (fit) {
            ScreenFit.AUTO -> mode.insets
            ScreenFit.CROP -> VideoInsets.centered(mode.width - width, mode.height - height)
            ScreenFit.SQUASH -> VideoInsets.centered(0, 0)
        }
        return ScreenSpec(mode.width, mode.height, density.takeIf { it in 60..480 } ?: mode.density,
            mode.cropX, mode.cropY, touchWidth.takeIf { it in 64..65535 } ?: mode.touchWidth,
            touchHeight.takeIf { it in 64..65535 } ?: mode.touchHeight, insets, mode.pixelAspectE4, mode.fps,
            logicalWidthScale = if (fit == ScreenFit.SQUASH) width.toFloat() / mode.width else 1f,
            logicalHeightScale = if (fit == ScreenFit.SQUASH) height.toFloat() / mode.height else 1f)
    }
}
