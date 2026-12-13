package ch.broillet.veloce.ui

import android.graphics.Bitmap
import android.media.session.PlaybackState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.broillet.veloce.R
import ch.broillet.veloce.media.MediaArtwork
import ch.broillet.veloce.media.NowPlaying
import ch.broillet.veloce.media.QueueTrack

internal val NowPlaying.hasUpcomingTracks: Boolean
    get() = queuePosition < queue.lastIndex

private val NowPlaying.queuePosition: Int get() {
    val active = queue.indexOfFirst { it.id == currentQueueId }
    if (active >= 0 || mediaId.isNullOrBlank()) return active
    return queue.indices.singleOrNull { queue[it].mediaId == mediaId } ?: -1
}

@Composable
internal fun MediaQueue(track: NowPlaying, artwork: Bitmap?, control: (Long) -> Boolean, jumpTo: (QueueTrack) -> Boolean,
    modifier: Modifier, cachedArtwork: (String?) -> MediaArtwork?) {
    val currentIndex = track.queuePosition
    val current = track.queue.getOrNull(currentIndex)
    val next = track.queue.getOrNull(currentIndex + 1) ?: return
    val later = track.queue.drop(currentIndex + 2)
    val title = track.title?.takeIf(String::isNotBlank) ?: current?.title
    val canJump = track.supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM)
    var failed by remember(track.packageName) { mutableStateOf(false) }
    val jump: (QueueTrack) -> Unit = { failed = !jumpTo(it) }
    BoxWithConstraints(modifier) {
        val sideBySide = maxWidth >= 570.dp && title != null
        val nowCard: @Composable (Modifier) -> Unit = { card ->
            if (title != null) {
                val toggle = track.toggleAction
                QueueCard(card, title, track.artist?.takeIf(String::isNotBlank) ?: current?.subtitle ?: track.album,
                    label = stringResource(R.string.now_playing), onClick = null, current = true,
                    artwork = artwork ?: rememberArtwork(current?.artwork ?: cachedArtwork(track.mediaId))) {
                    if (track.supports(toggle)) GlassIconButton(if (track.playing) CarSymbol.Pause else CarSymbol.Play,
                        stringResource(if (track.playing) R.string.pause else R.string.play), { failed = !control(toggle) },
                        size = 52.dp, prominent = true)
                }
            }
        }
        val nextCard: @Composable (Modifier) -> Unit = { card ->
            QueueCard(card, next.title, next.subtitle, label = stringResource(
                if (current != null) R.string.media_next_in_queue else R.string.media_first_in_queue),
                onClick = if (canJump) ({ jump(next) }) else null, artwork = rememberArtwork(next.artwork ?: cachedArtwork(next.mediaId))) {
                if (canJump) CarGlyph(CarSymbol.Next, Modifier.size(26.dp), MaterialTheme.colorScheme.primary)
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (failed) item {
                Text(stringResource(R.string.media_unavailable), color = MaterialTheme.colorScheme.error, maxLines = 2)
            }
            if (sideBySide) item("now-next") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        nowCard(Modifier.weight(1f))
                        nextCard(Modifier.weight(1f))
                    }
                    QueueProgress(track, Modifier.fillMaxWidth(.5f).padding(end = 4.dp))
                }
            } else {
                if (title != null) item("now") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        nowCard(Modifier.fillMaxWidth())
                        QueueProgress(track, Modifier.fillMaxWidth())
                    }
                }
                item("next") { nextCard(Modifier.fillMaxWidth()) }
            }
            if (later.isNotEmpty()) {
                item("later") {
                    Text(stringResource(R.string.media_later_in_queue), Modifier.padding(start = 8.dp, top = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(later, key = { it.id }) { item ->
                    QueueCard(Modifier.fillMaxWidth(), item.title, item.subtitle, artwork = rememberArtwork(item.artwork ?: cachedArtwork(item.mediaId)),
                        onClick = if (canJump) ({ jump(item) }) else null) {
                        if (canJump) CarGlyph(CarSymbol.ChevronRight, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueCard(modifier: Modifier, title: String, subtitle: String?, artwork: Bitmap?, onClick: (() -> Unit)?,
    label: String? = null, current: Boolean = false, trailing: @Composable () -> Unit) {
    GlassSurface(modifier.fillMaxWidth(), CarItemShape, selected = current, onClick = onClick, opacity = .7f) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (label == null) 66.dp else 104.dp).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val frame = Modifier.size(if (label == null) 46.dp else 72.dp).clip(RoundedCornerShape(12.dp))
            if (label == null) ArtworkImage(artwork, frame)
            else ArtworkTransition(artwork, frame) { image, layer -> ArtworkImage(image, layer) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (label != null) Text(label, style = MaterialTheme.typography.labelLarge,
                    color = if (current) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(title, style = if (label == null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    maxLines = if (label == null) 1 else 2, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            trailing()
        }
    }
}

@Composable
private fun QueueProgress(track: NowPlaying, modifier: Modifier) {
    if (track.durationMs <= 0 || track.positionMs < 0) return
    val position by rememberPlaybackPosition(track)
    LinearProgressIndicator(progress = { (position.toFloat() / track.durationMs).coerceIn(0f, 1f) },
        modifier.padding(horizontal = 10.dp).height(3.dp))
}
