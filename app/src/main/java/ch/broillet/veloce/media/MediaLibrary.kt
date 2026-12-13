package ch.broillet.veloce.media

import android.content.Context
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.LibraryResult
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionCommands
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ch.broillet.veloce.apps.CarApp
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.guava.await
import java.io.Closeable

enum class MediaPresentation { LIST, COVER, CATEGORY }

data class MediaEntry(val id: String, val title: String, val subtitle: String, val browsable: Boolean, val playable: Boolean,
    val item: MediaItem,
    val artwork: MediaArtwork? = null, val presentation: MediaPresentation = if (browsable) MediaPresentation.COVER else MediaPresentation.LIST,
    val childBrowsableStyle: Int = 0, val childPlayableStyle: Int = 0, val groupTitle: String? = null)
data class MediaFolder(val id: String, val title: String, val page: Int = 0, val query: String? = null,
    val browsableStyle: Int = 0, val playableStyle: Int = 0)
data class LibraryPage(
    val folder: MediaFolder? = null,
    val entries: List<MediaEntry> = emptyList(),
    val loading: Boolean = true,
    val more: Boolean = false,
    val error: String? = null,
)

internal data class MediaSections(val entries: List<MediaEntry>, val selectedId: String)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaLibrary(context: Context, val app: CarApp, private val log: (String) -> Unit) : Closeable {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var future: ListenableFuture<MediaBrowser>? = null
    private var browser: MediaBrowser? = null
    private var legacy: LegacyPlayback? = null
    private var load: Job? = null
    private var path by mutableStateOf(emptyList<MediaFolder>())
    private val sectionMenus = mutableStateMapOf<String, MediaSections>()
    private var subscribed: String? = null
    private var closed = false
    private var searchReady: Pair<String, CompletableDeferred<Int>>? = null
    private data class CachedPage(val entries: List<MediaEntry>, val more: Boolean? = null)
    private val pages = LinkedHashMap<MediaFolder, CachedPage>()
    private val fullFolders = LinkedHashMap<MediaFolder, List<MediaEntry>>()
    var supportsSearch by mutableStateOf(false)
        private set
    var page by mutableStateOf(LibraryPage())
        private set
    var nowPlaying by mutableStateOf<NowPlaying?>(null)
        private set
    var playbackError by mutableStateOf<String?>(null)
        private set

    internal val sections: List<MediaSections> get() {
        if (closed || path.any { it.query != null } || path.size > 3) return emptyList()
        return path.zipWithNext { parent, child ->
            sectionMenus[parent.id]?.takeIf { menu -> menu.entries.any { it.id == child.id } }?.copy(selectedId = child.id)
        }.filterNotNull().takeIf { it.size == path.size - 1 }.orEmpty()
    }
    internal val location: List<String> get() = path.map { it.id }
    internal val canRefresh: Boolean get() = !closed && page.folder != null

    private val listener = object : MediaBrowser.Listener {
        override fun onError(controller: MediaController, sessionError: SessionError) {
            if (!closed) playbackError = sessionError.message
        }
        override fun onDisconnected(controller: MediaController) {
            if (!closed) {
                page = page.copy(loading = false, error = "The media app disconnected. Reopen it to reconnect.")
                close()
            }
        }
        override fun onChildrenChanged(browser: MediaBrowser, parentId: String, itemCount: Int, params: LibraryParams?) {
            if (!closed && path.lastOrNull()?.query == null && parentId == path.lastOrNull()?.id) refresh()
        }
        override fun onSearchResultChanged(browser: MediaBrowser, query: String, itemCount: Int, params: LibraryParams?) {
            if (!closed && searchReady?.first == query) searchReady?.second?.complete(itemCount)
        }
        override fun onCustomLayoutChanged(controller: MediaController, layout: List<CommandButton>) { publish() }
        override fun onMediaButtonPreferencesChanged(controller: MediaController, mediaButtonPreferences: List<CommandButton>) { publish() }
        override fun onAvailableSessionCommandsChanged(controller: MediaController, commands: SessionCommands) { publish() }
    }
    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { publish() }
        override fun onPlayerError(error: PlaybackException) { if (!closed) playbackError = error.message ?: "Playback failed" }
    }

    fun connect() {
        check(future == null && !closed)
        scope.launch {
            try {
                val token = SessionToken(context, app.component)
                if (token.sessionVersion == SessionToken.PLATFORM_SESSION_VERSION) {
                    legacy = LegacyPlayback(context, app.component, ::publish).also { it.connect() }
                }
                val pending = MediaBrowser.Builder(context, token)
                    .setListener(listener).buildAsync().also { future = it }
                val connected = withTimeout(10_000) { pending.await() }
                browser = connected
                legacy?.let { withTimeoutOrNull(3_000) { it.ready.await() } }
                connected.addListener(playerListener)
                publish()
                log("Media library connected: ${app.component.flattenToShortString()}")
                val rootResult = withTimeout(8_000) { connected.getLibraryRoot(null).await() }
                val root = rootResult.valueOrThrow()
                check(root.mediaId.isNotEmpty()) { "The media app returned an empty library root" }
                path = listOf(MediaFolder(root.mediaId, app.label,
                    browsableStyle = root.mediaMetadata.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE)
                        .takeIf { it != 0 } ?: rootResult.params?.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE),
                    playableStyle = root.mediaMetadata.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE)
                        .takeIf { it != 0 } ?: rootResult.params?.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE)))
                loadPage()
            } catch (timeout: TimeoutCancellationException) {
                log("Media library ${app.label}: connection/root request timed out")
                page = page.copy(loading = false, error = "The media app did not respond. Reopen it to retry.")
                close()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                libraryFailure(failure)
                if (browser == null) close()
            }
        }
    }

    fun open(entry: MediaEntry) {
        val parent = path.lastOrNull() ?: return
        if (closed || !entry.browsable || path.size >= 32 || path.any { it.id == entry.id }) return
        navigate(path + entry.folder(parent))
    }

    internal fun selectSection(level: Int, entry: MediaEntry) {
        val parent = path.getOrNull(level) ?: return
        val menu = sectionMenus[parent.id] ?: return
        if (closed || path.getOrNull(level + 1)?.id == entry.id || entry !in menu.entries) return
        sectionMenus[parent.id] = menu.copy(selectedId = entry.id)
        navigate(path.take(level + 1) + entry.folder(parent))
    }

    private fun MediaEntry.folder(parent: MediaFolder) = MediaFolder(id, title,
        browsableStyle = childBrowsableStyle.takeIf { it != 0 } ?: parent.browsableStyle,
        playableStyle = childPlayableStyle.takeIf { it != 0 } ?: parent.playableStyle)

    fun back(): Boolean {
        if (path.size <= 1 || closed || sections.isNotEmpty()) return false
        navigate(path.dropLast(1))
        return true
    }

    fun search(query: String) {
        val text = query.trim().take(200)
        if (closed || !supportsSearch || text.isEmpty()) return
        val current = path.lastOrNull() ?: return
        if (current.query == text && page.error == null) return
        val base = if (current.query == null) path else path.dropLast(1)
        if (base.size >= 32) return
        val folder = MediaFolder("search:$text", text, query = text)
        invalidate(folder)
        navigate(base + folder)
    }

    private fun navigate(destination: List<MediaFolder>) {
        path = destination
        playbackError = null
        loadPage(reload = destination.last().query == null)
    }

    fun changePage(delta: Int) {
        val folder = path.lastOrNull() ?: return
        if (closed || page.loading || (delta > 0 && !page.more) || folder.page + delta < 0) return
        path = path.dropLast(1) + folder.copy(page = folder.page + delta)
        loadPage()
    }

    fun refresh() = loadPage(reload = true)

    internal fun recoverArtwork() {
        if (closed) return
        publish()
        if (!page.loading && (page.error != null ||
                page.entries.any { it.artwork == null && (it.playable || it.presentation == MediaPresentation.COVER) })) {
            refresh()
        }
    }

    internal fun cachedArtwork(mediaId: String?): MediaArtwork? {
        if (mediaId.isNullOrBlank()) return null
        return sequenceOf(page.entries.asSequence(), pages.values.asSequence().flatMap { it.entries.asSequence() },
            fullFolders.values.asSequence().flatMap { it.asSequence() })
            .flatten().firstNotNullOfOrNull { if (it.id == mediaId) it.artwork else null }
    }

    private fun invalidate(folder: MediaFolder) {
        val base = folder.copy(page = 0)
        pages.keys.removeAll { it.copy(page = 0) == base }
        fullFolders.remove(base)
    }

    private fun cache(folder: MediaFolder, page: CachedPage) {
        pages[folder] = page
        while (pages.size > 12) pages.remove(pages.keys.first())
    }

    private fun localPage(folder: MediaFolder): LibraryPage? = fullFolders[folder.copy(page = 0)]?.let { entries ->
        val start = folder.page.toLong() * PAGE_SIZE
        LibraryPage(folder, entries.drop(start.coerceAtMost(entries.size.toLong()).toInt()).take(PAGE_SIZE),
            loading = false, more = start + PAGE_SIZE < entries.size)
    }

    private fun publishPage(result: LibraryPage) {
        val folder = checkNotNull(result.folder)
        if (folder.page == 0 && folder.query == null && !result.more &&
            (path.size == 1 || path.size == 2 && sections.isNotEmpty())) {
            val entries = result.entries
            // Only small directories of browse shortcuts become tabs. Leave actual content in the catalog.
            if (entries.size in 1..4 && entries.map { it.id }.toSet().size == entries.size &&
                entries.all { it.browsable && !it.playable && it.groupTitle == null && it.id.isNotBlank() &&
                    path.none { parent -> parent.id == it.id } &&
                    (it.presentation == MediaPresentation.CATEGORY || it.artwork == null) &&
                    it.item.mediaMetadata.mediaType !in collectionTypes }) {
                val previous = sectionMenus[folder.id]?.selectedId
                val selected = entries.firstOrNull { it.id == previous } ?: entries.first()
                sectionMenus[folder.id] = MediaSections(entries, selected.id)
                navigate(path + selected.folder(folder))
                return
            }
            sectionMenus.remove(folder.id)
        }
        page = result
    }

    private fun loadPage(reload: Boolean = false) {
        val client = browser ?: return
        val folder = path.lastOrNull() ?: return
        if (closed) return
        load?.cancel()
        val local = localPage(folder)
        val saved = pages[folder]
        val cached = saved.takeUnless { reload }
        val displayed = if (reload && folder.id in sectionMenus) emptyList()
            else local?.entries ?: saved?.entries ?: page.entries.takeIf { page.folder == folder }.orEmpty()
        val more = local?.more ?: saved?.more ?: (page.folder == folder && page.more)
        page = LibraryPage(folder, displayed, loading = true, more = more)
        val subscription = folder.id.takeIf { folder.query == null }
        if (subscribed != subscription) {
            if (client.isSessionCommandAvailable(SessionCommand.COMMAND_CODE_LIBRARY_UNSUBSCRIBE)) subscribed?.let { client.unsubscribe(it) }
            subscribed = subscription
            if (subscription != null && client.isSessionCommandAvailable(SessionCommand.COMMAND_CODE_LIBRARY_SUBSCRIBE)) {
                val params = LibraryParams.Builder().setExtras(Bundle().apply {
                    putInt("android.media.browse.extra.PAGE", folder.page)
                    putInt("android.media.browse.extra.PAGE_SIZE", PAGE_SIZE)
                }).build()
                client.subscribe(folder.id, params)
            }
        }
        if (!reload && local != null) { publishPage(local); return }
        if (cached?.more != null) { publishPage(LibraryPage(folder, displayed, false, cached.more)); return }
        val request = scope.launch(start = CoroutineStart.LAZY) {
            val ready = folder.query?.takeIf { cached == null && (folder.page == 0 || reload) }?.let { it to CompletableDeferred<Int>() }
            try {
                val count = if (ready != null) withTimeout(8_000) {
                    searchReady = ready
                    val result = client.search(ready.first, null).await()
                    check(result.resultCode == LibraryResult.RESULT_SUCCESS) { "Search refused (code ${result.resultCode})" }
                    ready.second.await()
                } else null
                suspend fun fetch(index: Int): List<MediaEntry> = withTimeout(8_000) {
                    if (count != null && index.toLong() * PAGE_SIZE >= count) return@withTimeout emptyList()
                    val result = if (folder.query == null) client.getChildren(folder.id, index, PAGE_SIZE, null).await()
                        else client.getSearchResult(folder.query, index, PAGE_SIZE, null).await()
                    result.valueOrThrow().take(MAX_LOCAL_ITEMS).map { entry(it, folder) }
                }
                fun installFull(entries: List<MediaEntry>) {
                    log("Media library ${app.label}: locally paging ${entries.size} returned items")
                    fullFolders[folder.copy(page = 0)] = entries
                    while (fullFolders.size > 2) fullFolders.remove(fullFolders.keys.first())
                    publishPage(checkNotNull(localPage(folder)))
                }
                val entries = cached?.entries ?: fetch(folder.page)
                if (reload) invalidate(folder)
                if (entries.size > PAGE_SIZE) { installFull(entries); return@launch }
                if (entries.size < PAGE_SIZE) {
                    cache(folder, CachedPage(entries, false))
                    publishPage(LibraryPage(folder, entries, loading = false))
                    return@launch
                }
                cache(folder, CachedPage(entries))
                page = LibraryPage(folder, entries, loading = true)
                val nextFolder = folder.copy(page = folder.page + 1)
                val next = try { pages[nextFolder]?.entries ?: fetch(nextFolder.page) }
                    catch (_: TimeoutCancellationException) { emptyList() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                if (next.size > PAGE_SIZE) { installFull(next); return@launch }
                val more = next.isNotEmpty() && next.map { it.id } != entries.map { it.id }
                if (next.isNotEmpty() && !more) log("Media library ${app.label}: service repeated its previous page")
                cache(folder, CachedPage(entries, more))
                if (more) cache(nextFolder, CachedPage(next, if (next.size < PAGE_SIZE) false else null))
                publishPage(LibraryPage(folder, entries, loading = false, more = more))
            } catch (timeout: TimeoutCancellationException) { libraryFailure(IllegalStateException("Library request timed out")) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { libraryFailure(failure) }
            finally { if (searchReady === ready) searchReady = null }
        }
        load = request
        request.start()
    }

    private fun Bundle?.style(key: String): Int = this?.getInt(key, 0) ?: 0

    private fun entry(item: MediaItem, folder: MediaFolder): MediaEntry {
        val metadata = item.mediaMetadata
        val browsable = metadata.isBrowsable == true
        val style = metadata.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM).takeIf { it != 0 }
            ?: if (browsable) folder.browsableStyle else folder.playableStyle
        val collection = metadata.mediaType in collectionTypes ||
            (browsable && (metadata.artworkUri != null || metadata.artworkData != null))
        val presentation = when {
            browsable && (style == MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_GRID_ITEM ||
                style == MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM) -> MediaPresentation.CATEGORY
            !browsable && !collection || style == MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM -> MediaPresentation.LIST
            else -> MediaPresentation.COVER
        }
        return MediaEntry(item.mediaId, (metadata.displayTitle ?: metadata.title)?.toString() ?: item.mediaId,
            (metadata.subtitle ?: metadata.artist)?.toString().orEmpty(), browsable, metadata.isPlayable == true, item,
            metadata.artwork(),
            presentation, metadata.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE),
            metadata.extras.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE),
            metadata.extras?.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE)?.takeIf(String::isNotBlank))
    }

    fun play(entry: MediaEntry): Boolean {
        val client = browser ?: return false
        if (!entry.playable || closed) return false
        if (!client.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM) || !client.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
            playbackError = "This app does not allow playback from its library"
            return false
        }
        return try {
            playbackError = null
            val original = entry.item
            legacy?.let {
                val extras = Bundle(original.mediaMetadata.extras ?: Bundle.EMPTY).apply { original.requestMetadata.extras?.let(::putAll) }
                check(it.play(entry.id, extras.takeUnless { it.isEmpty })) { "Playback session is not ready. Reopen the app." }
                return true
            }
            client.setMediaItem(original)
            if (client.isCommandAvailable(Player.COMMAND_PREPARE)) client.prepare()
            client.play()
            true
        } catch (failure: Exception) { playbackError = failure.message; false }
    }

    fun control(action: Long): Boolean {
        val command = when (action) {
            PlaybackState.ACTION_PLAY, PlaybackState.ACTION_PAUSE, PlaybackState.ACTION_PLAY_PAUSE -> Player.COMMAND_PLAY_PAUSE
            PlaybackState.ACTION_SKIP_TO_PREVIOUS -> Player.COMMAND_SEEK_TO_PREVIOUS
            PlaybackState.ACTION_SKIP_TO_NEXT -> Player.COMMAND_SEEK_TO_NEXT
            PlaybackState.ACTION_REWIND -> Player.COMMAND_SEEK_BACK
            PlaybackState.ACTION_FAST_FORWARD -> Player.COMMAND_SEEK_FORWARD
            else -> return false
        }
        return dispatch(command) { client ->
            when (action) {
                PlaybackState.ACTION_PLAY -> client.play()
                PlaybackState.ACTION_PAUSE -> client.pause()
                PlaybackState.ACTION_PLAY_PAUSE -> if (client.playWhenReady) client.pause() else client.play()
                PlaybackState.ACTION_SKIP_TO_PREVIOUS -> client.seekToPrevious()
                PlaybackState.ACTION_SKIP_TO_NEXT -> client.seekToNext()
                PlaybackState.ACTION_REWIND -> client.seekBack()
                PlaybackState.ACTION_FAST_FORWARD -> client.seekForward()
            }
        }
    }

    fun customAction(id: String): Boolean {
        val client = browser ?: return false
        if (closed) return false
        try { legacy?.customAction(id)?.let { return it } }
        catch (failure: Exception) { playbackError = failure.message; return false }
        val command = buttons(client).firstOrNull { it.sessionCommand?.customAction == id }?.sessionCommand ?: return false
        if (!client.isSessionCommandAvailable(command)) return false
        playbackError = null
        scope.launch {
            try {
                val result = withTimeout(8_000) { client.sendCustomCommand(command, command.customExtras).await() }
                if (result.resultCode != 0) playbackError = "Media action refused (code ${result.resultCode})"
            } catch (timeout: TimeoutCancellationException) { playbackError = "Media action timed out" }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { playbackError = failure.message }
        }
        return true
    }

    fun setSpeed(speed: Float): Boolean {
        if (!speed.isFinite() || speed !in .25f..3f) return false
        return dispatch(Player.COMMAND_SET_SPEED_AND_PITCH) { it.setPlaybackSpeed(speed) }
    }

    val canPlayNext: Boolean get() = browser?.let {
        legacy == null && it.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS) && it.isCommandAvailable(Player.COMMAND_GET_TIMELINE)
    } == true

    fun playNext(entry: MediaEntry): Boolean {
        if (!entry.playable || !canPlayNext) return false
        return dispatch(Player.COMMAND_CHANGE_MEDIA_ITEMS) { client ->
            client.addMediaItem((client.currentMediaItemIndex + 1).coerceIn(0, client.mediaItemCount), entry.item)
        }
    }

    fun jumpTo(item: QueueTrack): Boolean {
        val client = browser ?: return false
        val legacyTrack = legacy?.snapshot()
        if (!legacyTrack?.title.isNullOrBlank()) return runCatching { legacy?.jumpTo(item) == true }.getOrDefault(false)
        if (!client.isCommandAvailable(Player.COMMAND_GET_TIMELINE) || item.id !in 0 until client.mediaItemCount.toLong() ||
            client.getMediaItemAt(item.id.toInt()).mediaId != item.mediaId) return false
        return dispatch(Player.COMMAND_SEEK_TO_MEDIA_ITEM) { it.seekToDefaultPosition(item.id.toInt()) }
    }

    fun seekTo(positionMs: Long): Boolean {
        if (positionMs < 0) return false
        return dispatch(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) { client ->
            client.seekTo(positionMs.coerceAtMost(client.duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
            publish()
        }
    }

    private inline fun dispatch(command: Int, action: (MediaBrowser) -> Unit): Boolean {
        val client = browser ?: return false
        if (closed || !client.isCommandAvailable(command)) return false
        return try { playbackError = null; action(client); true }
        catch (failure: Exception) { playbackError = failure.message; false }
    }

    private fun buttons(client: MediaBrowser): List<CommandButton> = (client.mediaButtonPreferences + client.customLayout)
        .filter { it.sessionCommand?.commandCode == SessionCommand.COMMAND_CODE_CUSTOM }
        .distinctBy { it.sessionCommand!!.customAction }.take(12)

    private fun publish() {
        val client = browser ?: return
        var actions = 0L
        if (client.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) actions = actions or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE
        if (client.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (client.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (client.isCommandAvailable(Player.COMMAND_SEEK_BACK)) actions = actions or PlaybackState.ACTION_REWIND
        if (client.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)) actions = actions or PlaybackState.ACTION_FAST_FORWARD
        if (client.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) actions = actions or PlaybackState.ACTION_SET_PLAYBACK_SPEED
        if (client.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) actions = actions or PlaybackState.ACTION_SEEK_TO
        supportsSearch = client.isSessionCommandAvailable(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH) &&
            client.isSessionCommandAvailable(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT)
        val metadata = client.mediaMetadata
        legacy?.snapshot()?.takeIf { it.title != null }?.let { nowPlaying = it; return }
        val queue = if (client.isCommandAvailable(Player.COMMAND_GET_TIMELINE)) {
            val window = Timeline.Window()
            val timeline = client.currentTimeline
            buildList {
                val shuffle = client.shuffleModeEnabled
                var index = timeline.getFirstWindowIndex(shuffle)
                repeat(minOf(timeline.windowCount, 500)) {
                    if (index !in 0 until timeline.windowCount) return@buildList
                    val item = timeline.getWindow(index, window).mediaItem
                    val details = item.mediaMetadata
                    val title = (details.displayTitle ?: details.title)?.toString()?.takeIf(String::isNotBlank)
                    if (title != null) add(QueueTrack(index.toLong(), title,
                        (details.subtitle ?: details.artist ?: details.albumTitle)?.toString(), item.mediaId, details.artwork()))
                    index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
                }
            }
        } else emptyList()
        if (queue.isNotEmpty() && client.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) actions = actions or PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
        val current = client.currentMediaItem
        nowPlaying = NowPlaying(app.component.packageName, (metadata.displayTitle ?: metadata.title)?.toString(),
            metadata.artist?.toString(), client.isPlaying || (client.playWhenReady && client.playbackState == Player.STATE_BUFFERING), actions,
            metadata.artwork() ?: current?.mediaMetadata?.artwork(),
            buttons(client).map { button ->
                val localIcon = CommandButton.getIconResIdForIconConstant(button.icon)
                MediaAction(button.sessionCommand!!.customAction, button.displayName.toString(),
                    if (localIcon != 0) localIcon else button.iconResId,
                    if (localIcon != 0) context.packageName else app.component.packageName, button.iconUri, button.isEnabled)
            }, client.playbackParameters.speed,
            positionMs = client.currentPosition, durationMs = client.duration.takeIf { it > 0 } ?: 0,
            updatedAtMs = SystemClock.elapsedRealtime(), advancing = client.isPlaying, mediaId = current?.mediaId,
            album = metadata.albumTitle?.toString(), queue = queue, currentQueueId = client.currentMediaItemIndex.toLong(),
            chapter = metadata.trackNumber?.takeIf { metadata.mediaType == MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER && it > 0 })
    }

    private fun MediaMetadata.artwork(): MediaArtwork? =
        if (artworkUri == null && artworkData == null) null else MediaArtwork(artworkUri, artworkData)

    private fun libraryFailure(failure: Exception) {
        if (closed) return
        log("Media library ${app.label}: ${failure.message ?: failure.javaClass.simpleName}")
        page = page.copy(loading = false, error = failure.message ?: "Library browsing unavailable")
    }

    private fun <T> LibraryResult<T>.valueOrThrow(): T {
        check(resultCode == LibraryResult.RESULT_SUCCESS) { "Library access refused (code $resultCode). Check sign-in and the app’s access policy." }
        return checkNotNull(value) { "The media app returned no library content" }
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        browser?.removeListener(playerListener)
        legacy?.close()
        legacy = null
        future?.let(MediaController::releaseFuture)
        browser = null
        supportsSearch = false
        searchReady = null
        nowPlaying = null
        pages.clear()
        fullFolders.clear()
    }

    companion object {
        const val PAGE_SIZE = 40
        private const val MAX_LOCAL_ITEMS = 2_000
        private val collectionTypes = setOf(MediaMetadata.MEDIA_TYPE_ALBUM, MediaMetadata.MEDIA_TYPE_PLAYLIST,
            MediaMetadata.MEDIA_TYPE_ARTIST, MediaMetadata.MEDIA_TYPE_PODCAST, MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
    }
}
