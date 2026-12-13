package ch.broillet.veloce.media

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MediaArtwork(val uri: Uri? = null, val data: ByteArray? = null, val bitmap: Bitmap? = null, val cacheKey: String? = null)
data class MediaAction(val id: String, val label: String, val iconResource: Int = 0,
    val iconPackage: String? = null, val iconUri: Uri? = null, val enabled: Boolean = true)
data class QueueTrack(val id: Long, val title: String, val subtitle: String?, val mediaId: String? = null,
    val artwork: MediaArtwork? = null)

data class NowPlaying(
    val packageName: String,
    val title: String?,
    val artist: String?,
    val playing: Boolean,
    val actions: Long,
    val artwork: MediaArtwork? = null,
    val customActions: List<MediaAction> = emptyList(),
    val speed: Float = 1f,
    val positionMs: Long = -1,
    val durationMs: Long = 0,
    val updatedAtMs: Long = 0,
    val advancing: Boolean = playing,
    val mediaId: String? = null,
    val album: String? = null,
    val queue: List<QueueTrack> = emptyList(),
    val currentQueueId: Long? = null,
    val chapter: Int? = null,
) {
    val toggleAction: Long get() {
        val action = if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        return if (supports(action)) action else PlaybackState.ACTION_PLAY_PAUSE
    }

    fun supports(action: Long): Boolean = actions and action != 0L

    fun positionAt(elapsedRealtime: Long): Long {
        if (positionMs < 0) return positionMs
        val elapsed = if (advancing && updatedAtMs > 0) (elapsedRealtime - updatedAtMs).coerceAtLeast(0) else 0
        return (positionMs + (elapsed * speed).toLong()).coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

class ActiveMedia(context: Context) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    val listener = ComponentName(context, MediaAccessService::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val controllers = mutableListOf<MediaController>()
    private val current = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying = current.asStateFlow()
    private val allTracks = MutableStateFlow<List<NowPlaying>>(emptyList())
    val tracks = allTracks.asStateFlow()
    private val connected = MutableStateFlow(false)
    val isConnected = connected.asStateFlow()
    private var selected: MediaController? = null

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = publish()
        override fun onSessionDestroyed() = refresh()
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { replace(it.orEmpty()) }

    fun hasAccess(): Boolean = notifications.isNotificationListenerAccessGranted(listener)

    fun connect() {
        if (connected.value) return
        try {
            manager.addOnActiveSessionsChangedListener(sessions, listener, main)
            connected.value = true
            refresh()
        } catch (_: SecurityException) {
            disconnect()
        }
    }

    fun disconnect() {
        manager.removeOnActiveSessionsChangedListener(sessions)
        connected.value = false
        replace(emptyList())
    }

    private fun refresh() {
        try {
            replace(manager.getActiveSessions(listener))
        } catch (_: SecurityException) {
            disconnect()
        }
    }

    private fun replace(sessions: List<MediaController>) {
        controllers.forEach { it.unregisterCallback(callback) }
        controllers.clear()
        controllers.addAll(sessions)
        controllers.forEach { it.registerCallback(callback, main) }
        publish()
    }

    private fun publish() {
        val active = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull { it.sessionToken == selected?.sessionToken }
            ?: controllers.firstOrNull()
        selected = active
        val snapshots = controllers.map(::platformNowPlaying)
        allTracks.value = snapshots
        current.value = snapshots.getOrNull(controllers.indexOf(active))
    }

    internal fun refreshMetadata() = publish()

    private fun controller(packageName: String?): MediaController? = if (packageName == null) selected else
            controllers.firstOrNull { it.packageName == packageName && it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: controllers.firstOrNull { it.packageName == packageName }

    internal fun pauseForCar(): MediaSession.Token? {
        val active = selected ?: return null
        val state = active.playbackState?.takeIf { it.state == PlaybackState.STATE_PLAYING } ?: return null
        if (state.actions and PlaybackState.ACTION_PAUSE != 0L) active.transportControls.pause()
        else {
            active.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            active.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        }
        return active.sessionToken
    }

    internal fun pauseIfPlaybackReturns(token: MediaSession.Token, stillDisconnected: () -> Boolean) {
        main.postDelayed({
            if (stillDisconnected() && selected?.sessionToken == token) runCatching { pauseForCar() }
        }, 600)
    }

    internal fun resumeAfterCarInterruption(token: MediaSession.Token) {
        val active = controllers.firstOrNull { it.sessionToken == token } ?: return
        if (selected?.sessionToken != token || controllers.any { it.playbackState?.state == PlaybackState.STATE_PLAYING } ||
            active.playbackState?.state != PlaybackState.STATE_PAUSED) return
        runCatching { active.transportControls.play() }
    }

    private inline fun dispatch(packageName: String?, command: (MediaController) -> Unit): Boolean {
        val controller = controller(packageName) ?: return false
        return try { command(controller); true }
        catch (_: SecurityException) { refresh(); false }
    }

    fun customAction(id: String, packageName: String?): Boolean = dispatch(packageName) { controller ->
        val action = controller.playbackState?.customActions?.firstOrNull { it.action == id } ?: return false
        controller.transportControls.sendCustomAction(action.action, action.extras ?: Bundle.EMPTY)
    }

    fun jumpTo(item: QueueTrack, packageName: String?): Boolean = dispatch(packageName) {
        if (!skipToQueueItem(it, item)) return false
    }

    fun setSpeed(speed: Float, packageName: String?): Boolean = dispatch(packageName) { controller ->
        if (!speed.isFinite() || speed !in .25f..3f || (controller.playbackState?.actions ?: 0) and PlaybackState.ACTION_SET_PLAYBACK_SPEED == 0L) return false
        controller.transportControls.setPlaybackSpeed(speed)
    }

    fun seekTo(positionMs: Long, packageName: String? = null): Boolean = dispatch(packageName) { controller ->
        if (positionMs < 0 || (controller.playbackState?.actions ?: 0) and PlaybackState.ACTION_SEEK_TO == 0L) return false
        val duration = controller.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }
        controller.transportControls.seekTo(positionMs.coerceAtMost(duration ?: Long.MAX_VALUE))
    }

    fun control(action: Long, packageName: String? = null): Boolean = dispatch(packageName) { controller ->
        val actions = controller.playbackState?.actions ?: 0
        val command = if (action == PlaybackState.ACTION_PLAY_PAUSE) {
            val next = if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
            if (actions and next != 0L) next else action
        } else action
        if (actions and command == 0L) return false
        when (command) {
            PlaybackState.ACTION_PLAY -> controller.transportControls.play()
            PlaybackState.ACTION_PAUSE -> controller.transportControls.pause()
            PlaybackState.ACTION_PLAY_PAUSE -> {
                val down = controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                val up = controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                return down && up
            }
            PlaybackState.ACTION_SKIP_TO_PREVIOUS -> controller.transportControls.skipToPrevious()
            PlaybackState.ACTION_SKIP_TO_NEXT -> controller.transportControls.skipToNext()
            PlaybackState.ACTION_REWIND -> controller.transportControls.rewind()
            PlaybackState.ACTION_FAST_FORWARD -> controller.transportControls.fastForward()
            else -> return false
        }
    }

    fun key(code: Int, library: MediaLibrary? = null): Boolean {
        val action = when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> PlaybackState.ACTION_PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE -> PlaybackState.ACTION_PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> PlaybackState.ACTION_PLAY_PAUSE
            KeyEvent.KEYCODE_MEDIA_NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
            KeyEvent.KEYCODE_MEDIA_REWIND -> PlaybackState.ACTION_REWIND
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> PlaybackState.ACTION_FAST_FORWARD
            else -> return false
        }
        val active = nowPlaying.value
        val browser = library?.nowPlaying
        val track = active?.takeIf { it.playing } ?: browser?.takeIf { it.playing } ?: active ?: browser
        if (track != null) return if (track === browser) library.control(action) else control(action, track.packageName)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return true
    }

    fun resumeLast() {
        if (audio.isMusicActive || controllers.any { it.playbackState?.state in listOf(
                PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING) }) return
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
    }
}
