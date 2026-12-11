package ch.broillet.veloce.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

internal class CarWallpaper(private val context: Context) {
    private val file = AtomicFile(context.noBackupFilesDir.resolve("car-wallpaper.jpg"))
    private val current = MutableStateFlow(if (file.baseFile.exists()) 1L else 0L)
    val version = current.asStateFlow()

    @Synchronized fun set(uri: Uri) {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val size = info.size
            val factor = (1920.0 / maxOf(size.width, size.height)).coerceAtMost(1.0)
            decoder.setTargetSize((size.width * factor).roundToInt().coerceAtLeast(1), (size.height * factor).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val output = file.startWrite()
        try {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
            file.finishWrite(output)
            current.value = current.value + 1
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        } finally { bitmap.recycle() }
    }

    @Synchronized fun read(): Bitmap? = runCatching { file.openRead().use(BitmapFactory::decodeStream) }.getOrNull()

    @Synchronized fun clear() { file.delete(); current.value = 0 }
}
