package ch.broillet.veloce.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import ch.broillet.veloce.media.MediaArtwork
import ch.broillet.veloce.media.MediaAction
import ch.broillet.veloce.io.readAtMost
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI

private val artworkCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}
private val artworkIo = Dispatchers.IO.limitedParallelism(4)

private fun artworkCacheKey(artwork: MediaArtwork?): String? = artwork?.bitmap?.let { artwork.cacheKey ?: "bitmap:${it.generationId}" }
    ?: artwork?.data?.let { "data:${it.size}:${it.contentHashCode()}" }
    ?: artwork?.uri?.toString()

internal val LocalArtworkNetwork = staticCompositionLocalOf<State<Network?>> { mutableStateOf(null) }

@Composable
internal fun rememberArtworkNetwork(): State<Network?> {
    val context = LocalContext.current.applicationContext
    return produceState<Network?>(null, context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@produceState
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                value = network.takeIf { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
            }

            override fun onLost(network: Network) {
                if (value == network) value = null
            }
        }
        manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        awaitDispose { manager.unregisterNetworkCallback(callback) }
    }
}

@Composable
internal fun rememberArtwork(artwork: MediaArtwork?): Bitmap? {
    val context = LocalContext.current
    val network = LocalArtworkNetwork.current
    val cacheKey = remember(artwork) { artworkCacheKey(artwork) }
    var bitmap by remember(cacheKey) { mutableStateOf(cacheKey?.let(artworkCache::get) ?: artwork?.bitmap) }
    LaunchedEffect(cacheKey, network) {
        if (cacheKey == null || artwork == null || bitmap != null) return@LaunchedEffect
        snapshotFlow { network.value }.collectLatest { connected ->
            if (bitmap != null) return@collectLatest
            bitmap = loadArtwork(context, artwork, cacheKey)
            if (connected != null && artwork.uri != null) {
                // The media app's artwork provider may reconnect a few seconds after Android does.
                for (wait in listOf(1_500L, 5_000L)) {
                    if (bitmap != null) break
                    delay(wait)
                    bitmap = loadArtwork(context, artwork, cacheKey)
                }
            }
        }
    }
    return bitmap
}

private suspend fun loadArtwork(context: Context, artwork: MediaArtwork, cacheKey: String): Bitmap? = withContext(artworkIo) {
    artworkCache.get(cacheKey) ?: runCatching {
        val limit = 2 * 1024 * 1024
        val bytes = artwork.data ?: artwork.uri?.let { uri ->
            when (uri.scheme) {
                "content", "android.resource" -> context.contentResolver.openInputStream(uri)?.use { it.readAtMost(limit + 1) }
                "https", "http" -> (URI(uri.toString()).toURL().openConnection() as HttpURLConnection).run {
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    useCaches = false
                    try { inputStream.use { it.readAtMost(limit + 1) } } finally { disconnect() }
                }
                else -> null
            }
        } ?: return@runCatching null
        if (bytes.size > limit) return@runCatching null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return@runCatching null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 512) options.inSampleSize *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { artworkCache.put(cacheKey, it) }
    }.getOrNull()
}

@Composable
internal fun Artwork(artwork: MediaArtwork?, modifier: Modifier, fallback: CarSymbol = CarSymbol.Music) {
    ArtworkImage(rememberArtwork(artwork), modifier, fallback)
}

@Composable
internal fun ArtworkImage(bitmap: Bitmap?, modifier: Modifier, fallback: CarSymbol = CarSymbol.Music) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = .09f)), contentAlignment = Alignment.Center) {
            CarGlyph(fallback, Modifier.fillMaxSize(.45f), MaterialTheme.colorScheme.primary.copy(alpha = .65f))
        }
    }
}

@Composable
internal fun ArtworkTransition(bitmap: Bitmap?, modifier: Modifier, content: @Composable (Bitmap?, Modifier) -> Unit) {
    Crossfade(bitmap, modifier.background(MaterialTheme.colorScheme.surface), tween(450), label = "Artwork") { art ->
        content(art, Modifier.fillMaxSize())
    }
}

@Composable
internal fun AlbumBackdrop(bitmap: Bitmap?, modifier: Modifier = Modifier, radius: Dp = 48.dp, subdued: Boolean = false) {
    Box(modifier.clipToBounds()) {
        ArtworkTransition(bitmap, Modifier.fillMaxSize()) { art, layer ->
            if (art != null) {
                Image(art.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = layer.graphicsLayer { scaleX = 1.25f; scaleY = 1.25f }
                        .blur(radius, BlurredEdgeTreatment.Unbounded))
            } else Box(layer.cabinBackground())
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = LocalAlbumScrim.current)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .06f), Color.Black.copy(alpha = .42f)))))
        if (subdued) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .18f)))
    }
}

@Composable
internal fun MediaActionIcon(action: MediaAction, modifier: Modifier, fallback: @Composable () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, action.iconPackage, action.iconResource, action.iconUri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = action.iconUri?.let { runCatching { Icon.createWithContentUri(it).loadDrawable(context) }.getOrNull() }
                    ?: action.iconPackage?.takeIf { action.iconResource != 0 }?.let {
                        Icon.createWithResource(it, action.iconResource).loadDrawable(context)
                    }
                drawable?.toBitmap(80, 80)
            }.getOrNull()
        }
    }
    val art = bitmap
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = if (action.enabled) 1f else .3f)
    if (art != null) Image(art.asImageBitmap(), null, modifier, colorFilter = ColorFilter.tint(tint))
    else fallback()
}
