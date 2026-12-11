package ch.broillet.veloce.hosting

import android.content.Context
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import ch.broillet.veloce.io.readAtMost

internal data class MapTile(val zoom: Int, val x: Int, val y: Int)

internal class PlaceMapTiles(context: Context) {
    private val directory = context.cacheDir.resolve("place-map")
    private val memory = LruCache<MapTile, ImageBitmap>(40)

    suspend fun tile(tile: MapTile): ImageBitmap? = withContext(Dispatchers.IO) {
        memory.get(tile)?.let { return@withContext it }
        val target = directory.resolve("${tile.zoom}-${tile.x}-${tile.y}.png")
        val cached = target.takeIf { it.isFile && System.currentTimeMillis() - it.lastModified() < CACHE_MS }
            ?.let { BitmapFactory.decodeFile(it.path) }
        val bitmap = cached ?: runCatching {
            val bytes = download(tile) ?: return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth != 256 || bounds.outHeight != 256) return@runCatching null
            val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (image?.width != 256 || image.height != 256) return@runCatching null
            store(target, bytes)
            image
        }.getOrNull()
        bitmap?.asImageBitmap()?.also { memory.put(tile, it) }
    }

    private fun download(tile: MapTile): ByteArray? {
        val connection = (URL("https://tile.openstreetmap.org/${tile.zoom}/${tile.x}/${tile.y}.png").openConnection() as HttpsURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("User-Agent", "Veloce projection (https://git.broillet.ch/mathieub/veloce)")
            instanceFollowRedirects = false
        }
        return try {
            if (connection.responseCode != 200) null else
                connection.inputStream.use { it.readAtMost(512_001).takeIf { bytes -> bytes.size <= 512_000 } }
        } finally { connection.disconnect() }
    }

    @Synchronized private fun store(path: File, bytes: ByteArray) {
        if (!directory.isDirectory && !directory.mkdirs()) return
        val file = AtomicFile(path)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
            path.setLastModified(System.currentTimeMillis())
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        val existing = directory.listFiles().orEmpty().filter { it.extension == "png" }
        if (existing.size > 384) existing.sortedBy(File::lastModified).take(existing.size - 384).forEach(File::delete)
    }

    private companion object { const val CACHE_MS = 7 * 24 * 60 * 60 * 1_000L }
}
