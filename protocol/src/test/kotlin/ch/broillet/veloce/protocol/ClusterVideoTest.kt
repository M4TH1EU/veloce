package ch.broillet.veloce.protocol

import org.junit.Assert.*
import org.junit.Test

class ClusterVideoTest {
    @Test fun `cluster frames are gated on display focus and its own acknowledgements`() {
        val mode = VideoMode(0, 800, 480, 30, 160, 0, 0)
        val control = mutableListOf<Pair<Int, Proto>>()
        val packets = mutableListOf<Triple<Int, ByteArray, Int>>()
        val displays = mutableListOf<VideoMode?>()
        val video = ClusterVideo(23, listOf(mode), { id, data -> control += id to Proto(data) },
            { id, bytes, generation -> packets += Triple(id, bytes, generation); true }, { value, _ -> displays += value })
        video.want(true)
        assertTrue(control.isEmpty())
        video.receive(8, Proto.build { number(1, 0) })
        assertEquals(listOf(0x8000), control.map { it.first })
        video.receive(0x8003, Proto.build { number(1, 2); number(2, 1); number(3, 0) })
        assertEquals(0x8007, control.last().first)
        assertTrue(displays.isEmpty())
        val frame = byteArrayOf(0, 0, 1, 5)
        assertFalse(video.videoFrame(frame, 20, keyFrame = true))
        video.receive(0x8008, Proto.build { number(1, 4) })
        assertEquals(mode.copy(fps = 15), displays.single())
        assertEquals(0x8001, control.last().first)
        video.videoConfig(byteArrayOf(1, 2, 3))
        assertFalse(video.videoFrame(frame, 20, keyFrame = true)) // Configuration uses the single credit.
        assertEquals(listOf(1), packets.map { it.first })
        val generation = packets.first().third
        video.receive(0x8004, Proto.build { number(1, generation.toLong() - 1); number(2, 1) })
        assertFalse(video.videoFrame(frame, 20, keyFrame = true))
        video.receive(0x8004, Proto.build { number(1, generation.toLong()); number(2, 1) })
        assertTrue(video.videoFrame(frame, 30, keyFrame = true))
        video.want(false)
        assertNull(displays.last())
        assertFalse(video.accepts(generation))
        assertEquals(2L, control.last { it.first == 0x8007 }.second.number(2))
    }
}
