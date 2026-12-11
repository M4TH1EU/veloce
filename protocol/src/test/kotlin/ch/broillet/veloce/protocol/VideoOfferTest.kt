package ch.broillet.veloce.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoOfferTest {
    @Test fun asymmetricMarginsAndPixelShapeSurviveNegotiation() {
        val ui = Proto.build { bytes(1, Proto.build { number(1, 16); number(2, 24); number(3, 80) }) }
        val config = Proto.build {
            number(1, 2); number(3, 16); number(4, 12); number(8, 12_000)
            bytes(11, ui)
        }
        val discovery = Proto.build {
            bytes(1, Proto.build {
                number(1, 7)
                bytes(3, Proto.build { number(1, 3); bytes(4, config) })
            })
        }
        val offer = VideoOffer(Proto(discovery))
        val mode = offer.choose(listOf(0))
        assertEquals(VideoInsets(80, 16, 0, 24), mode.insets)
        assertEquals(1_200, mode.touchWidth)
        assertEquals(680, mode.touchHeight)
        assertEquals(12_000, mode.pixelAspectE4)

        val reset = offer.updateUi(mode, Proto(Proto.build { bytes(1, ByteArray(0)) }))
        assertEquals(VideoInsets(8, 6, 8, 6), reset.insets)
        assertEquals(1_264, reset.touchWidth)
        assertEquals(708, reset.touchHeight)
    }
}
