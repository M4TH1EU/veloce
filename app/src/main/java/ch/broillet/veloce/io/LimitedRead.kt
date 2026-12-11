package ch.broillet.veloce.io

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal fun InputStream.readAtMost(maxBytes: Int): ByteArray {
    val output = ByteArrayOutputStream(minOf(8_192, maxBytes))
    val buffer = ByteArray(minOf(8_192, maxBytes))
    while (output.size() < maxBytes) {
        val count = read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
        if (count < 0) break
        if (count > 0) output.write(buffer, 0, count) else {
            val byte = read()
            if (byte < 0) break
            output.write(byte)
        }
    }
    return output.toByteArray()
}
