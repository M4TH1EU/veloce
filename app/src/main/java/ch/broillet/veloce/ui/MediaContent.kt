package ch.broillet.veloce.ui

import android.media.session.PlaybackState
import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import ch.broillet.veloce.R
import ch.broillet.veloce.media.NowPlaying

@Composable
fun MediaPlayer(track: NowPlaying?, control: (Long) -> Boolean, modifier: Modifier = Modifier, error: String? = null,
    bitmap: Bitmap? = null, seekTo: (Long) -> Boolean = { false }, customAction: (String) -> Boolean = { false }) {
    var failed by remember(track?.packageName) { mutableStateOf(false) }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val wide = maxWidth >= 380.dp && maxWidth > maxHeight
        val compact = maxHeight < 340.dp || !wide
        val spacing = if (compact) 10.dp else 16.dp
        val buttonSize = if (compact) 52.dp else 60.dp
        val titleSize = if (compact) 22.sp else if (maxWidth >= 660.dp) 32.sp else 28.sp
        val coverSize = if (wide) minOf(maxHeight, maxWidth * .37f, 360.dp)
            else minOf(maxWidth * .48f, maxHeight * .38f, 200.dp)
        val cover: @Composable () -> Unit = {
            ArtworkTransition(bitmap, Modifier.size(coverSize).clip(RoundedCornerShape(24.dp))) { art, layer ->
                ArtworkImage(art, layer)
            }
        }
        val details: @Composable (Modifier) -> Unit = { area ->
            Column(area.then(if (wide) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically)) {
                Column(verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)) {
                    Text(track?.title ?: stringResource(R.string.start_playback), Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.headlineLarge, fontSize = titleSize, lineHeight = (titleSize.value + 6).sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (track != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(track.artist?.takeIf(String::isNotBlank) ?: track.album.orEmpty(), Modifier.weight(1f),
                                style = MaterialTheme.typography.titleLarge, fontSize = if (compact) 16.sp else 22.sp,
                                lineHeight = if (compact) 20.sp else 28.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            track.chapter?.let {
                                Text(stringResource(R.string.media_chapter, it), style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, maxLines = 1)
                            }
                        }
                    }
                    if (failed) Text(stringResource(R.string.media_unavailable), color = MaterialTheme.colorScheme.error, maxLines = 1)
                    else error?.let { Text(it, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                track?.let {
                    PlaybackTimeline(it, { position -> seekTo(position).also { success -> failed = !success } }, compact)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp, Alignment.CenterHorizontally)) {
                        PlaybackControls(it, { failed = !control(it) }, size = buttonSize, playSize = if (compact) 68.dp else 84.dp)
                    }
                    PlayerQuickActions(it, { failed = !control(it) }, { failed = !customAction(it) },
                        size = if (compact) 48.dp else 56.dp)
                }
            }
        }
        if (wide) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 24.dp else 32.dp)) {
            cover()
            details(Modifier.weight(1f).fillMaxHeight())
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            cover()
            details(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun PlayerQuickActions(track: NowPlaying, control: (Long) -> Unit, customAction: (String) -> Unit, size: Dp) {
    Row(Modifier.fillMaxWidth().height(size).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        track.customActions.forEach { action ->
            key(action.id) {
                GlassSurface(Modifier.size(size).semantics { contentDescription = action.label; role = Role.Button },
                    shape = CarItemShape, onClick = { customAction(action.id) }, enabled = action.enabled) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        MediaActionIcon(action, Modifier.size(26.dp)) {
                            Text(action.label, Modifier.padding(horizontal = 3.dp), style = MaterialTheme.typography.labelSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (track.supports(PlaybackState.ACTION_REWIND)) GlassIconButton(CarSymbol.Rewind, stringResource(R.string.rewind),
            { control(PlaybackState.ACTION_REWIND) }, size = size, iconSize = 24.dp)
        if (track.supports(PlaybackState.ACTION_FAST_FORWARD)) GlassIconButton(CarSymbol.Forward, stringResource(R.string.fast_forward),
            { control(PlaybackState.ACTION_FAST_FORWARD) }, size = size, iconSize = 24.dp)
    }
}

@Composable
internal fun PlaybackControls(track: NowPlaying?, control: (Long) -> Unit, size: Dp = 68.dp, playSize: Dp = size,
    plain: Boolean = false) {
    @Composable fun Button(symbol: CarSymbol, label: Int, action: Long, primary: Boolean = false) {
        val enabled = track?.supports(action) == true
        val description = stringResource(label)
        val iconSize = if (primary && playSize > size) 38.dp else if (size < 64.dp) 24.dp else 30.dp
        if (plain && !primary) IconButton({ control(action) }, Modifier.size(size), enabled = enabled) {
            CarGlyph(symbol, Modifier.size(iconSize).semantics { contentDescription = description }, LocalContentColor.current)
        } else GlassIconButton(symbol, description, { control(action) }, enabled = enabled,
            size = if (primary) playSize else size, iconSize = iconSize, prominent = primary)
    }
    Button(CarSymbol.Previous, R.string.previous_track, PlaybackState.ACTION_SKIP_TO_PREVIOUS)
    Button(if (track?.playing == true) CarSymbol.Pause else CarSymbol.Play,
        if (track?.playing == true) R.string.pause else R.string.play, track?.toggleAction ?: PlaybackState.ACTION_PLAY_PAUSE, primary = true)
    Button(CarSymbol.Next, R.string.next_track, PlaybackState.ACTION_SKIP_TO_NEXT)
}

@Composable
internal fun CompactMediaPlayer(track: NowPlaying?, open: () -> Unit, browse: () -> Unit, control: (Long) -> Boolean,
    modifier: Modifier, artwork: Bitmap?) {
    var failed by remember(track?.packageName) { mutableStateOf(false) }
    AlbumSceneTheme(artwork, dense = false) {
        BoxWithConstraints(modifier) {
            val compact = maxHeight < 400.dp
            GlassSurface(Modifier.fillMaxSize(), CarPanelShape,
                opacity = .72f, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                if (LocalCarDark.current && LocalAppSettings.current.artworkBackground && artwork != null) {
                    AlbumBackdrop(artwork, Modifier.matchParentSize(), radius = 32.dp)
                }
                Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.now_playing), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        GlassIconButton(CarSymbol.Library, stringResource(R.string.media_library), browse, size = 56.dp, iconSize = 28.dp, opacity = 0f)
                    }
                    Column(Modifier.fillMaxWidth().weight(1f)
                        .clickable(role = Role.Button, onClickLabel = stringResource(if (track == null) R.string.choose_audio_app else R.string.open_player), onClick = open),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            ArtworkTransition(artwork, Modifier.sizeIn(maxWidth = 200.dp, maxHeight = 200.dp)
                                .aspectRatio(1f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(24.dp))) { art, layer -> ArtworkImage(art, layer) }
                        }
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(track?.title?.takeIf { it.isNotBlank() } ?: stringResource(if (track == null) R.string.no_playback else R.string.now_playing),
                                style = MaterialTheme.typography.titleLarge,
                                fontSize = if (compact) 20.sp else 22.sp, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                            Text(when {
                                failed -> stringResource(R.string.media_unavailable)
                                track == null -> stringResource(R.string.choose_audio_app)
                                else -> track.artist?.takeIf { it.isNotBlank() } ?: track.album.orEmpty()
                            },
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlaybackControls(track, { failed = !control(it) }, size = 68.dp, playSize = 76.dp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MediaPlayerOptions(track: NowPlaying?, openQueue: (() -> Unit)?, openLibrary: (() -> Unit)?,
    setSpeed: ((Float) -> Boolean)?, dismiss: () -> Unit) {
    var speedPicker by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    CarOverlay(dismiss, scrimAlpha = .32f) {
        Surface(Modifier.align(Alignment.TopEnd).padding(start = 96.dp, top = 72.dp, end = 16.dp, bottom = 12.dp)
            .widthIn(max = 336.dp).fillMaxWidth(), CarItemShape, MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                if (failed) Text(stringResource(R.string.media_unavailable), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error)
                if (speedPicker && setSpeed != null) {
                    PlayerOption(stringResource(R.string.playback_speed_title), { failed = false; speedPicker = false }, CarSymbol.Back)
                    listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { speed ->
                                GlassSurface(Modifier.weight(1f).height(48.dp), CarItemShape, selected = speed == track?.speed,
                                    onClick = { if (setSpeed(speed)) dismiss() else failed = true }) {
                                    Text("$speed×", Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                } else {
                    if (openQueue != null) PlayerOption(stringResource(R.string.up_next), openQueue, CarSymbol.Music)
                    if (openLibrary != null) PlayerOption(stringResource(R.string.media_library), openLibrary, CarSymbol.Library)
                    if (setSpeed != null) PlayerOption(stringResource(R.string.playback_speed_title), { failed = false; speedPicker = true }, CarSymbol.Action)
                }
            }
        }
    }
}

@Composable
private fun PlayerOption(label: String, click: () -> Unit, icon: CarSymbol) {
    DropdownMenuItem(text = { Text(label, style = MaterialTheme.typography.titleMedium) },
        leadingIcon = { CarGlyph(icon, Modifier.size(24.dp), LocalContentColor.current) }, onClick = click)
}
