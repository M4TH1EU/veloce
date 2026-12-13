package ch.broillet.veloce.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.broillet.veloce.R
import ch.broillet.veloce.media.LibraryPage
import ch.broillet.veloce.media.MediaEntry
import ch.broillet.veloce.media.MediaLibrary
import ch.broillet.veloce.media.MediaPresentation
import ch.broillet.veloce.media.MediaSections
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private val shuffleActionTitles = setOf("shuffle", "shuffle play", "play shuffled", "lecture aléatoire", "lecture aleatoire", "lire en aléatoire")

@Composable
internal fun MediaSectionTabs(sections: MediaSections, compact: Boolean, select: (MediaEntry) -> Unit) {
    if (sections.entries.size <= 1) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fits = maxWidth >= 110.dp * sections.entries.size
        Row(Modifier.fillMaxWidth().selectableGroup().then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState())),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            sections.entries.forEach { entry ->
                key(entry.id) {
                    val active = entry.id == sections.selectedId
                    GlassSurface((if (fits) Modifier.weight(1f) else Modifier.widthIn(min = 108.dp, max = 180.dp))
                        .height(if (compact) 48.dp else 52.dp).semantics { role = Role.Tab; selected = active },
                        CarItemShape, selected = active, onClick = { select(entry) },
                        opacity = if (compact) .3f else .6f) {
                        Text(entry.title, Modifier.align(Alignment.Center).padding(horizontal = 8.dp),
                            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MediaLibraryContent(library: MediaLibrary, showPlayer: () -> Unit, retry: () -> Unit, modifier: Modifier) {
    val page = library.page
    val query = page.folder?.query
    val play: (MediaEntry) -> Unit = { if (library.play(it)) showPlayer() }
    var queued by remember(page.folder) { mutableStateOf<String?>(null) }
    BoxWithConstraints(modifier) {
        val roomy = maxHeight >= 180.dp
        when {
            page.entries.isNotEmpty() -> MediaCatalog(page, library.nowPlaying?.mediaId, library.canPlayNext,
                open = { if (it.browsable) library.open(it) else play(it) }, play = play,
                queue = { if (library.playNext(it)) queued = it.title }, changePage = library::changePage)
            page.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> Column(Modifier.align(Alignment.Center).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (roomy) CarGlyph(if (page.error != null) CarSymbol.Warning else if (query != null) CarSymbol.Search else CarSymbol.Library,
                    Modifier.size(32.dp), MaterialTheme.colorScheme.primary)
                Text(when {
                    page.error != null -> stringResource(R.string.media_load_failed)
                    query != null -> stringResource(R.string.media_no_results, query)
                    else -> stringResource(R.string.media_empty)
                }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (page.error != null) {
                    if (roomy) Text(page.error, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CarTextButton(stringResource(R.string.media_retry), retry, symbol = CarSymbol.Refresh, size = 52.dp)
                        CarTextButton(stringResource(R.string.now_playing), showPlayer, symbol = CarSymbol.Music, size = 52.dp)
                    }
                }
            }
        }

        if (page.loading && page.entries.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp).align(Alignment.TopCenter))
        val message = library.playbackError ?: queued?.let { stringResource(R.string.queued_next, it) }
        if (message != null) {
            LaunchedEffect(queued) { if (queued != null) { delay(2_500); queued = null } }
            Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp), CarItemShape, MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(message, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        } else if (page.error != null && page.entries.isNotEmpty()) {
            AssistChip(onClick = retry, label = { Text(stringResource(R.string.media_retry)) }, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun MediaCatalog(page: LibraryPage, currentId: String?, canPlayNext: Boolean, open: (MediaEntry) -> Unit,
    play: (MediaEntry) -> Unit, queue: (MediaEntry) -> Unit, changePage: (Int) -> Unit) {
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val overlap = with(LocalDensity.current) { 72.dp.roundToPx() }
    val index = page.folder?.page ?: 0
    fun move(forward: Boolean) {
        if (if (forward) grid.canScrollForward else grid.canScrollBackward) {
            scope.launch {
                val distance = (grid.layoutInfo.viewportSize.height - overlap).coerceAtLeast(overlap)
                grid.animateScrollBy((if (forward) distance else -distance).toFloat(), tween(220))
            }
        } else if (!page.loading) changePage(if (forward) 1 else -1)
    }
    val shuffle = page.entries.firstOrNull()?.takeIf {
        index == 0 && page.folder?.query == null && !it.browsable && it.playable && it.title.trim().lowercase(Locale.ROOT) in shuffleActionTitles
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val columns = if (maxWidth >= 496.dp) 2 else 1
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), state = grid,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 6.dp)) {
                page.entries.forEachIndexed { index, entry ->
                    val group = entry.groupTitle
                    if (group != null && group != page.entries.getOrNull(index - 1)?.groupTitle) {
                        item("group:$index", span = { GridItemSpan(maxLineSpan) }) {
                            Text(group, Modifier.padding(start = 8.dp, top = 6.dp).semantics { heading() },
                                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    val isShuffle = index == 0 && shuffle != null
                    val full = isShuffle || entry.presentation == MediaPresentation.LIST
                    item("media:$index:${entry.id}", span = { GridItemSpan(if (full) maxLineSpan else 1) }) {
                        if (isShuffle) CarTextButton(entry.title, { play(entry) }, Modifier.fillMaxWidth(), CarSymbol.Shuffle,
                            selected = true, size = 52.dp)
                        else MediaCatalogCard(entry, currentId == entry.id, { open(entry) }, { play(entry) },
                            if (entry.playable && canPlayNext && full) ({ queue(entry) }) else null)
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.width(54.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (grid.canScrollBackward || grid.canScrollForward || index > 0 || page.more) {
                val compact = maxHeight < 130.dp
                val buttonSize = if (compact) 48.dp else 52.dp
                val atStart = !grid.canScrollBackward && index > 0
                val atEnd = !grid.canScrollForward && page.more
                Column(verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    GlassIconButton(CarSymbol.ScrollUp, stringResource(if (atStart) R.string.previous_page else R.string.scroll_up), { move(false) },
                        enabled = !grid.isScrollInProgress && (grid.canScrollBackward || atStart && !page.loading), size = buttonSize)
                    if (!compact && (index > 0 || page.more)) Text(stringResource(R.string.media_page_number, index + 1),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    GlassIconButton(CarSymbol.ScrollDown, stringResource(if (atEnd) R.string.next_page else R.string.scroll_down), { move(true) },
                        enabled = !grid.isScrollInProgress && (grid.canScrollForward || atEnd && !page.loading), size = buttonSize)
                }
            }
        }
    }
}

@Composable
private fun MediaCatalogCard(entry: MediaEntry, current: Boolean, open: () -> Unit, play: () -> Unit, queue: (() -> Unit)?) {
    val category = entry.presentation == MediaPresentation.CATEGORY || (entry.browsable && entry.artwork == null)
    val number = entry.item.mediaMetadata.trackNumber?.takeIf { it > 0 && entry.presentation == MediaPresentation.LIST }
    GlassSurface(Modifier.fillMaxWidth().heightIn(min = 72.dp), CarItemShape, selected = current,
        onClick = open, enabled = entry.browsable || entry.playable, opacity = .6f) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val colors = MaterialTheme.colorScheme
            val image = Modifier.size(54.dp).clip(CarItemShape)
            if (current || number != null || category) {
                Box(image.background(colors.primary.copy(alpha = .1f)), contentAlignment = Alignment.Center) {
                    when {
                        current -> CarGlyph(CarSymbol.Music, Modifier.size(26.dp), colors.primary)
                        number != null -> Text(number.toString(), style = MaterialTheme.typography.titleMedium)
                        entry.artwork != null -> Artwork(entry.artwork, Modifier.size(32.dp), CarSymbol.Library)
                        else -> CarGlyph(CarSymbol.Library, Modifier.size(26.dp), colors.primary)
                    }
                }
            } else Artwork(entry.artwork, image)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = if (entry.subtitle.isBlank()) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (entry.subtitle.isNotBlank()) Text(entry.subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (entry.browsable && entry.playable) GlassIconButton(CarSymbol.Play, stringResource(R.string.media_play_item, entry.title),
                play, size = 48.dp, iconSize = 24.dp, prominent = true)
            else if (entry.browsable) CarGlyph(CarSymbol.ChevronRight, Modifier.size(20.dp), colors.onSurfaceVariant)
            if (queue != null) GlassIconButton(CarSymbol.PageNext, stringResource(R.string.media_queue_item, entry.title),
                queue, size = 48.dp, iconSize = 22.dp, opacity = 0f)
        }
    }
}
