package ch.broillet.veloce.ui

import android.media.session.PlaybackState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.broillet.veloce.R
import ch.broillet.veloce.media.NowPlaying
import ch.broillet.veloce.media.QueueTrack

internal val NowPlaying.hasUpcomingTracks: Boolean
    get() = queue.indexOfFirst { it.id == currentQueueId } < queue.lastIndex

@Composable
internal fun MediaQueue(track: NowPlaying, jumpTo: (QueueTrack) -> Boolean, modifier: Modifier) {
    val active = track.queue.indexOfFirst { it.id == track.currentQueueId }
    val entries = track.queue.drop(active.coerceAtLeast(0))
    var failed by remember(track.packageName) { mutableStateOf(false) }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (failed) item { Text(stringResource(R.string.media_unavailable), color = MaterialTheme.colorScheme.error) }
        items(entries) { item ->
            val current = item.id == track.currentQueueId
            GlassSurface(Modifier.fillMaxWidth(), selected = current,
                onClick = if (!current && track.supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM)) ({ failed = !jumpTo(item) }) else null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (current) CarGlyph(CarSymbol.Music, Modifier.size(24.dp), MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val subtitle = if (current) stringResource(R.string.now_playing) else item.subtitle.orEmpty()
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
