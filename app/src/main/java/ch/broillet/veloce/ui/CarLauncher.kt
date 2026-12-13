package ch.broillet.veloce.ui

import android.media.session.PlaybackState
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.apps.AppKind
import ch.broillet.veloce.apps.CarApp
import ch.broillet.veloce.apps.visibleInCar
import ch.broillet.veloce.hosting.CarAppContent
import ch.broillet.veloce.hosting.hasMapSurface
import ch.broillet.veloce.hosting.pageTitle
import ch.broillet.veloce.hosting.HostedToolbarActions
import ch.broillet.veloce.hosting.MapScene
import ch.broillet.veloce.hosting.MapSurface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import androidx.car.app.model.SearchTemplate
import androidx.car.app.media.model.MediaPlaybackTemplate
import ch.broillet.veloce.media.ActiveMedia
import ch.broillet.veloce.calls.CarCalls
import ch.broillet.veloce.calls.CallPhase
import ch.broillet.veloce.media.NowPlaying
import ch.broillet.veloce.media.MediaLibrary
import ch.broillet.veloce.projection.ScreenSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import ch.broillet.veloce.protocol.VehicleData
import ch.broillet.veloce.protocol.ClusterTurn
import ch.broillet.veloce.settings.ThemeMode

internal enum class CarTool(val title: Int, val icon: CarSymbol) {
    PLACES(R.string.saved_places, CarSymbol.Navigation),
    VEHICLE(R.string.vehicle_data, CarSymbol.Car), TODAY(R.string.day_overview, CarSymbol.Info),
    SETTINGS(R.string.settings, CarSymbol.Settings), ALL_APPS(R.string.all_apps, CarSymbol.Library)
}

class CarNavigation(val realCar: Boolean = false, val localHome: Boolean = false) {
    val vehicle = MutableStateFlow(VehicleData())
    val carModel = MutableStateFlow(emptyList<String>())
    val clusterTurn = MutableStateFlow<ClusterTurn?>(null)
    val clusterApp = MutableStateFlow<CarApp?>(null)
    internal var tool by mutableStateOf<CarTool?>(null)
    var selected by mutableStateOf<CarApp?>(null)
    var player by mutableStateOf(false)
    var projected by mutableStateOf(true)
    var notificationsOpen by mutableStateOf(false)
    var phoneOpen by mutableStateOf(false)
    var lyrics by mutableStateOf(false)
    var dashboard by mutableStateOf(false)
    var queue by mutableStateOf(false)
    var playerOptions by mutableStateOf(false)
    var appBack: (() -> Unit)? = null
    var phoneBack: (() -> Unit)? = null
    var dismissKeyboard: (() -> Unit)? = null
    var mediaKey: ((Int) -> Unit)? = null
    var rotary: ((Int) -> Boolean)? = null
    fun home() {
        dismissKeyboard?.invoke()
        selected = null
        player = false
        notificationsOpen = false
        phoneOpen = false
        lyrics = false
        dashboard = false
        tool = null
        queue = false
        playerOptions = false
    }
    fun phone() {
        dismissKeyboard?.invoke()
        notificationsOpen = false
        phoneOpen = true
    }
    internal fun callKey(code: Int, calls: CarCalls, media: (Int) -> Unit) {
        if (calls.key(code)) return
        when (code) {
            KeyEvent.KEYCODE_CALL -> if (projected) phone()
            KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (calls.calls.value.isEmpty()) media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                else if (projected) phone()
            }
        }
    }
    fun back(exit: () -> Unit) {
        dismissKeyboard?.let { it(); return }
        if (playerOptions) { playerOptions = false; return }
        if (notificationsOpen) { notificationsOpen = false; return }
        if (phoneOpen) { phoneBack?.invoke() ?: run { phoneOpen = false }; return }
        if (tool != null) { tool = null; return }
        if (dashboard) { dashboard = false; return }
        if (lyrics) { lyrics = false; return }
        if (queue) { queue = false; return }
        if (player) { if (selected?.sessionOnly == true) home() else player = false; return }
        val hostedBack = appBack
        if (selected != null && hostedBack != null) hostedBack() else if (selected != null) home() else exit()
    }
}

@Composable
fun CarLauncher(spec: ScreenSpec, apps: List<CarApp>, navigation: CarNavigation, media: ActiveMedia, exit: () -> Unit) {
    val app = LocalContext.current.applicationContext as VeloceApplication
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val visibleApps = remember(apps, settings) { apps.visibleInCar(settings) }
    val night by remember(navigation) { navigation.vehicle.map { it.night }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = null)
    val dark = when (settings.carTheme) {
        ThemeMode.SYSTEM -> night ?: true
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val artworkNetwork = rememberArtworkNetwork()
    CompositionLocalProvider(LocalArtworkNetwork provides artworkNetwork) {
        CarTheme(settings, dark) { CarKeyboardHost(navigation) { CarLauncherContent(spec, visibleApps, navigation, media, exit, dark) } }
    }
}

@Composable
private fun CarLauncherContent(spec: ScreenSpec, apps: List<CarApp>, navigation: CarNavigation, media: ActiveMedia, exit: () -> Unit, dark: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext as VeloceApplication
    val notifications = app.notifications
    val appearance = LocalAppSettings.current
    val allNotices by notifications.notices.collectAsStateWithLifecycle()
    val notices = allNotices.filter { it.kind in LocalAppSettings.current.noticeKinds }
    val phoneNavigation by notifications.navigation.collectAsStateWithLifecycle()
    val calls = app.carCalls
    val currentCalls by calls.calls.collectAsStateWithLifecycle()
    val callError by calls.error.collectAsStateWithLifecycle()
    DisposableEffect(calls) {
        val observer = calls.observe()
        onDispose { observer.close() }
    }
    val density = LocalDensity.current
    val displayWidth = with(density) { ((spec.width - spec.insets.left - spec.insets.right) * spec.aspectScale).toDp() }
    val displayHeight = with(density) { ((spec.height - spec.insets.top - spec.insets.bottom) * spec.logicalHeightScale).toDp() }
    val canSplit = displayWidth >= 800.dp && displayHeight >= 420.dp && displayWidth > displayHeight
    val workspace = remember(context, navigation, canSplit) {
        CarWorkspace(context, navigation, app.connections::log, canSplit)
    }
    DisposableEffect(workspace) { onDispose { workspace.close() } }
    val artworkNetwork = LocalArtworkNetwork.current
    LaunchedEffect(workspace, artworkNetwork) {
        snapshotFlow { artworkNetwork.value }.drop(1).collectLatest { network ->
            if (network != null) {
                delay(1_500)
                workspace.library?.recoverArtwork()
                media.refreshMetadata()
            }
        }
    }
    val selected = navigation.selected
    val host = workspace.host
    val configuration = LocalConfiguration.current
    LaunchedEffect(host, configuration, dark) { host?.updateConfiguration(configuration, dark) }
    val selectedHost = host?.takeIf { navigation.dashboard || selected?.component == it.app.component }
    val library = workspace.library?.takeUnless { selected?.sessionOnly == true }
    val phoneVisible = navigation.phoneOpen && !navigation.notificationsOpen
    val compactCall = currentCalls.firstOrNull()?.takeUnless { phoneVisible }
    val playerVisible = navigation.player && !navigation.notificationsOpen && !navigation.phoneOpen && !navigation.dashboard && navigation.tool == null
    val appVisible = (!navigation.player || navigation.dashboard) && !navigation.notificationsOpen && !navigation.phoneOpen && navigation.tool == null
    val active by media.nowPlaying.collectAsStateWithLifecycle()
    val tracks by media.tracks.collectAsStateWithLifecycle()
    val currentTrack = active?.takeIf { it.playing } ?: library?.nowPlaying?.takeIf { it.playing } ?: active ?: library?.nowPlaying
    val playerTrack = if (selected?.kind == AppKind.AUDIO) {
        library?.nowPlaying?.takeIf { it.title != null }
            ?: tracks.firstOrNull { it.packageName == selected.component.packageName && it.playing }
            ?: tracks.firstOrNull { it.packageName == selected.component.packageName }
            ?: library?.nowPlaying
    } else currentTrack
    val libraryPlayer = library?.takeIf { playerTrack != null && playerTrack === it.nowPlaying }
    var choosingApp by remember { mutableStateOf<AppKind?>(null) }
    var choosingDashboard by remember { mutableStateOf(false) }
    var openedForCall by remember { mutableStateOf(false) }
    var openedIncoming by remember { mutableStateOf<String?>(null) }
    var returnAfterCall by remember { mutableStateOf(false) }
    val incoming = currentCalls.firstOrNull { it.phase == CallPhase.RINGING }?.key
    LaunchedEffect(currentCalls.isNotEmpty(), incoming, navigation.projected) {
        if (currentCalls.isEmpty()) {
            if (returnAfterCall) navigation.phoneOpen = false
            openedForCall = false
            openedIncoming = null
            returnAfterCall = false
        } else if (navigation.projected && (!openedForCall || incoming != null && incoming != openedIncoming)) {
            if (!navigation.phoneOpen) returnAfterCall = true
            openedForCall = true
            openedIncoming = incoming
            choosingApp = null
            navigation.phone()
        }
    }
    val maps = remember(apps) { apps.filter { it.kind == AppKind.MAP } }
    val audioApps = remember(apps) { apps.filter { it.kind == AppKind.AUDIO || it.kind == AppKind.TEMPLATED_MEDIA } }
    val mapSource = maps.firstOrNull { it.component == host?.app?.component } ?: maps.singleOrNull()
    val audioSource = library?.app?.takeIf { it in audioApps && it.component.packageName == currentTrack?.packageName }
        ?: audioApps.firstOrNull { it.component.packageName == currentTrack?.packageName } ?: audioApps.singleOrNull()
    val openMap: () -> Unit = {
        navigation.phoneOpen = false
        choosingDashboard = false
        if (mapSource != null) workspace.open(mapSource) else choosingApp = AppKind.MAP
    }
    val openPlayer: () -> Unit = {
        navigation.phoneOpen = false
        navigation.tool = null
        navigation.notificationsOpen = false
        if (selected?.kind != AppKind.MAP) {
            if (library != null && library.app in audioApps && library.app.component.packageName == currentTrack?.packageName) workspace.open(library.app)
            else navigation.home()
        }
        navigation.player = true
        navigation.dashboard = false
    }
    val openAudio: () -> Unit = {
        navigation.phoneOpen = false
        choosingDashboard = false
        if (audioSource != null) workspace.open(audioSource) else choosingApp = AppKind.AUDIO
    }
    val toggleDashboard: () -> Unit = {
        navigation.phoneOpen = false
        navigation.tool = null
        if (navigation.dashboard && !navigation.notificationsOpen) workspace.setSplitLayout(false)
        else {
            val map = maps.firstOrNull { it.component == host?.app?.component } ?: maps.singleOrNull()
            if (map != null) workspace.openDashboard(map)
            else { choosingDashboard = true; choosingApp = AppKind.MAP }
        }
    }
    val control: (Long) -> Boolean = { action ->
        libraryPlayer?.control(action) ?: media.control(action, playerTrack?.packageName)
    }
    val miniLibrary = library?.takeIf { currentTrack != null && currentTrack === it.nowPlaying }
    val miniControl: (Long) -> Boolean = { action -> miniLibrary?.control(action) ?: media.control(action, currentTrack?.packageName) }
    LaunchedEffect(host, selected, navigation.player, navigation.dashboard, navigation.projected, navigation.notificationsOpen,
        navigation.phoneOpen, navigation.tool) { workspace.updateVisibility() }
    LaunchedEffect(navigation) {
        snapshotFlow { "${navigation.selected?.label ?: "Home"} · player=${navigation.player}, lyrics=${navigation.lyrics}, dashboard=${navigation.dashboard}, notifications=${navigation.notificationsOpen}" }
            .collect { app.connections.log("Car screen: $it") }
    }
    SideEffect {
        navigation.mediaKey = { media.key(it, workspace.library) }
        navigation.appBack = when {
            selected?.kind == AppKind.AUDIO -> ({ if (library?.takeIf { it.app.component == selected.component }?.back() != true) navigation.home() })
            selectedHost != null -> selectedHost::back
            else -> null
        }
    }
    val safeArea = with(density) {
        PaddingValues.Absolute(left = (spec.insets.left * spec.aspectScale).toDp(), top = spec.insets.top.toDp(),
            right = (spec.insets.right * spec.aspectScale).toDp(), bottom = spec.insets.bottom.toDp())
    }
    val mapVisible = appVisible && selectedHost != null && selectedHost.error == null &&
        (selectedHost.template.hasMapSurface() || navigation.dashboard)
    val mapScene = remember(host) { MapScene() }
    SideEffect { navigation.rotary = if (mapVisible && !navigation.dashboard) mapScene.rotary else null }
    val mapBackdrop = appVisible && selectedHost?.app?.kind == AppKind.MAP && selectedHost.error == null
    val denseChrome = mapVisible || mapBackdrop
    val displayedTrack = if (playerVisible) playerTrack else currentTrack
    val album = rememberArtwork(displayedTrack?.artwork ?: library?.takeIf {
        it.app.component.packageName == displayedTrack?.packageName
    }?.cachedArtwork(displayedTrack?.mediaId))
    val wallpaperVersion by app.wallpaper.version.collectAsStateWithLifecycle()
    val wallpaper by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, wallpaperVersion) {
        value = if (wallpaperVersion == 0L) null else withContext(Dispatchers.IO) { app.wallpaper.read()?.asImageBitmap() }
    }
    val titlePackage = if (phoneVisible) null else if (playerVisible) playerTrack?.packageName else selected?.component?.packageName
    val notice = selectedHost?.notice?.takeIf { appVisible }
    val browser = library?.takeIf { selected?.kind == AppKind.AUDIO && selected.component == it.app.component && appVisible && !navigation.dashboard }
    val hostedPage = selectedHost?.takeIf { appVisible && !mapVisible }
    val hostedPlayer = hostedPage?.takeIf { it.showRegisteredPlayback || it.template is MediaPlaybackTemplate }
    val optionsTrack = if (playerVisible) playerTrack else hostedPlayer?.templatedTrack
    val queueTrack = optionsTrack?.takeIf { it.hasUpcomingTracks }
    val queueOpen = navigation.queue && queueTrack != null
    val queueShortcut = playerVisible && queueTrack != null && displayWidth >= 600.dp
    val playerLibrary = libraryPlayer?.app?.takeIf { playerVisible && it in audioApps }
    LaunchedEffect(playerVisible, hostedPlayer, optionsTrack?.packageName) {
        navigation.queue = false
        navigation.playerOptions = false
    }
    LaunchedEffect(queueTrack == null) { if (queueTrack == null) navigation.queue = false }
    val hostedSearch = hostedPage?.template is SearchTemplate
    val mediaSections = browser?.sections.orEmpty()
    val compactSections = displayHeight < 410.dp && mediaSections.count { it.entries.size > 1 } == 2
    var showMainSections by remember(browser, mediaSections.firstOrNull()?.selectedId) { mutableStateOf(false) }
    val mediaQuery = browser?.page?.folder?.query
    val pageState = rememberSaveableStateHolder()
    val lyricsVisible = playerVisible && navigation.lyrics
    val adjustableSpeed = optionsTrack?.supports(PlaybackState.ACTION_SET_PLAYBACK_SPEED) == true
    val showPlayerOptions = !lyricsVisible && !queueOpen && (!queueShortcut && queueTrack != null || playerLibrary != null || adjustableSpeed)
    LaunchedEffect(showPlayerOptions) { if (!showPlayerOptions) navigation.playerOptions = false }
    var appPageCount by remember { mutableIntStateOf(1) }
    val appPager = rememberPagerState { appPageCount }
    AlbumSceneTheme(album, denseChrome, applyArtwork = !mapBackdrop && !phoneVisible) {
        CarGlassScene { glass ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(safeArea)) {
                val splitVisible = canSplit && navigation.dashboard && mapVisible
                val mediaWidth = ((maxWidth - 112.dp) * appearance.sidePlayerSize.fraction).coerceIn(252.dp, 460.dp)
                val leftPlayer = appearance.sidePlayerLeft
                val side = if (leftPlayer) -1f else 1f
                val expandMap: () -> Unit = {
                    selectedHost?.let { workspace.open(it.app); workspace.setSplitLayout(false) }
                }
                val expandPlayer = if (currentTrack != null) openPlayer else openAudio
                var drag by remember(splitVisible, leftPlayer) { mutableFloatStateOf(0f) }
                val dragLimit = with(density) { 96.dp.toPx() }
                val threshold = with(density) { 64.dp.toPx() }
                val motion by animateFloatAsState(drag, spring(1f, 850f), label = "Split expansion")
                val swipe = Modifier.splitViewSwipe(splitVisible, { drag = (drag + it * side).coerceIn(-dragLimit, dragLimit) }) { released ->
                    val distance = drag
                    drag = 0f
                    if (released && distance >= threshold) expandMap()
                    if (released && distance <= -threshold) expandPlayer()
                }
                val mapWidthPx = with(density) { (maxWidth - mediaWidth - 104.dp).coerceAtLeast(1.dp).toPx() }
                val mediaWidthPx = with(density) { mediaWidth.toPx() }
                val pillTrack = currentTrack?.takeUnless {
                    playerVisible || hostedPlayer != null || phoneVisible || splitVisible || (hostedSearch && maxHeight <= 420.dp) ||
                        (browser != null && it.title.isNullOrBlank())
                }
                val bottomOverlay = if (compactCall != null || pillTrack != null) 80.dp else 0.dp
                val mapBounds = if (splitVisible) Modifier.fillMaxSize()
                    .padding(start = if (leftPlayer) 96.dp + mediaWidth else 88.dp, top = 8.dp,
                        end = if (leftPlayer) 8.dp else mediaWidth + 16.dp, bottom = 8.dp)
                    else Modifier.fillMaxSize()
                val mapFrame = if (splitVisible) Modifier.graphicsLayer {
                    transformOrigin = TransformOrigin(if (leftPlayer) 1f else 0f, .5f)
                    scaleX = 1f + motion.coerceAtLeast(0f) / mapWidthPx
                    translationX = side * motion.coerceAtMost(0f) * .18f
                    alpha = 1f + motion.coerceAtMost(0f) / dragLimit * .35f
                }.clip(CarPanelShape) else Modifier.clipToBounds()
                Box(Modifier.matchParentSize().glassSource(glass).cabinBackground()) {
                    val showArtwork = dark && !mapBackdrop && !phoneVisible && appearance.artworkBackground && album != null
                    if (showArtwork && (wallpaper == null || playerVisible)) AlbumBackdrop(album, Modifier.fillMaxSize(),
                        radius = if (playerVisible) 48.dp else 80.dp, subdued = !playerVisible)
                    if (!mapBackdrop && (!playerVisible || !showArtwork)) wallpaper?.let {
                        Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.background.copy(alpha = .73f)))
                    }
                    if (mapBackdrop) key(selectedHost) {
                        Box(mapBounds.then(mapFrame).background(MaterialTheme.colorScheme.surface)) {
                            MapSurface(checkNotNull(selectedHost), Modifier.fillMaxSize(), mapScene.visibleInsets, mapScene.stableInsets,
                                onPanStart = { mapScene.panStart() }, onPanEnd = { mapScene.panEnd() },
                                blurred = !mapVisible, interactive = mapVisible && !splitVisible)
                            if (!mapVisible) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .42f)))
                        }
                    }
                }
                Box(mapBounds.then(swipe).then(mapFrame)) {
                    if (splitVisible) {
                        val label = stringResource(R.string.fullscreen_map)
                        Box(Modifier.matchParentSize().semantics { contentDescription = label }
                            .clickable(role = Role.Button, onClickLabel = label, onClick = expandMap))
                    }
                    if (mapVisible) key(selectedHost) {
                        CarAppContent(selectedHost, navigation::home, Modifier.fillMaxSize(),
                            mapInsets = if (splitVisible) PaddingValues(12.dp) else PaddingValues(start = 96.dp, top = 12.dp, end = 12.dp, bottom = 8.dp),
                            bottomOverlay = bottomOverlay,
                            mapScene = mapScene.takeIf { mapBackdrop }, mapOverview = splitVisible)
                    }
                }
                if (splitVisible) CompactMediaPlayer(currentTrack, expandPlayer, openAudio, miniControl,
                    Modifier.align(if (leftPlayer) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(start = if (leftPlayer) 84.dp else 0.dp, end = if (leftPlayer) 0.dp else 8.dp,
                            top = 8.dp, bottom = 8.dp + bottomOverlay)
                        .width(mediaWidth).fillMaxHeight().then(swipe).graphicsLayer {
                            transformOrigin = TransformOrigin(if (leftPlayer) 0f else 1f, .5f)
                            scaleX = 1f - motion.coerceAtMost(0f) / mediaWidthPx
                            translationX = side * motion.coerceAtLeast(0f) * .18f
                            alpha = 1f - motion.coerceAtLeast(0f) / dragLimit * .35f
                        }, artwork = album)
                if (splitVisible) {
                    val label = stringResource(R.string.split_view_handle)
                    val mapLabel = stringResource(R.string.fullscreen_map)
                    val playerLabel = stringResource(R.string.open_player)
                    Box(Modifier.align(if (leftPlayer) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(start = if (leftPlayer) mediaWidth + 76.dp else 0.dp, end = if (leftPlayer) 0.dp else mediaWidth)
                        .width(24.dp).fillMaxHeight().then(swipe).semantics {
                            contentDescription = label
                            customActions = listOf(CustomAccessibilityAction(mapLabel) { expandMap(); true },
                                CustomAccessibilityAction(playerLabel) { expandPlayer(); true })
                        }, contentAlignment = Alignment.Center) {
                        Box(Modifier.width(4.dp).height(56.dp).graphicsLayer { translationX = motion * side }
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .35f), CircleShape))
                    }
                }
                val pageEntrance = Modifier.carEntrance(listOf(navigation.notificationsOpen, navigation.phoneOpen, navigation.player,
                    navigation.tool, selected?.component))
                Column(Modifier.fillMaxSize().padding(start = 96.dp, top = 12.dp, end = 16.dp, bottom = 8.dp)
                    .then(if (mapVisible) Modifier else pageEntrance), verticalArrangement = Arrangement.spacedBy(if (browser != null) 8.dp else 12.dp)) {
                    if (!mapVisible) {
                        val toolbarButtonSize = if (browser != null || playerVisible || hostedPlayer != null || hostedSearch) 56.dp else 68.dp
                        if (!phoneVisible) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (selected != null || navigation.player || navigation.notificationsOpen || navigation.tool != null) {
                                GlassIconButton(CarSymbol.Back, stringResource(R.string.back), { navigation.back(exit) }, size = toolbarButtonSize)
                            }
                            if (titlePackage != null && !navigation.notificationsOpen && navigation.tool == null) PackageIcon(titlePackage, Modifier.size(32.dp))
                            if (!hostedSearch) Column(Modifier.weight(1f)) {
                                if (playerVisible && !queueOpen && playerTrack != null) Text(
                                    if (lyricsVisible) playerTrack.artist.orEmpty() else stringResource(R.string.now_playing),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (mediaQuery != null) Text(stringResource(R.string.media_search_results),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(when {
                                    navigation.notificationsOpen -> stringResource(R.string.notifications)
                                    navigation.tool != null -> stringResource(checkNotNull(navigation.tool).title)
                                    queueOpen -> stringResource(R.string.up_next)
                                    lyricsVisible -> playerTrack?.title ?: stringResource(R.string.lyrics)
                                    navigation.player -> apps.firstOrNull { it.component.packageName == playerTrack?.packageName }?.label
                                        ?: stringResource(R.string.now_playing)
                                    browser != null -> when {
                                        compactSections && !showMainSections -> mediaSections.first().let { menu ->
                                            menu.entries.first { it.id == menu.selectedId }.title
                                        }
                                        mediaSections.lastOrNull()?.entries?.size?.let { it > 1 } == true -> browser.app.label
                                        else -> browser.page.folder?.title ?: browser.app.label
                                    }
                                    selected?.kind == AppKind.MESSAGING -> selected.label
                                    hostedPage != null -> hostedPage.template.pageTitle().ifBlank { hostedPage.app.label }
                                    else -> stringResource(R.string.your_apps)
                                }, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (compactSections) GlassIconButton(CarSymbol.Library, stringResource(R.string.media_switch_section),
                                { showMainSections = !showMainSections }, selected = showMainSections, size = 56.dp)
                            if (browser?.supportsSearch == true && browser.page.folder != null) {
                                val keyboard = LocalCarKeyboard.current
                                val hint = stringResource(R.string.media_search_hint)
                                val search: () -> Unit = { keyboard(CarKeyboardRequest(mediaQuery.orEmpty(), hint, {}, browser::search)) }
                                val label = stringResource(R.string.search)
                                if (displayWidth >= 560.dp) CarTextButton(label, search, symbol = CarSymbol.Search, size = 56.dp)
                                else GlassIconButton(CarSymbol.Search, label, search, size = 56.dp)
                            }
                            if (hostedPage != null && !queueOpen) HostedToolbarActions(hostedPage)
                            if (notice != null) HostNotice(notice, host::dismissNotice, Modifier.widthIn(max = if (hostedSearch) 208.dp else 280.dp))
                            if (navigation.notificationsOpen && notices.isNotEmpty()) Text(notices.size.toString(),
                                style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                            if (selected == null && !navigation.player && !navigation.notificationsOpen && navigation.tool == null) LauncherPageIndicator(appPager)
                            if (playerVisible && !queueOpen && !playerTrack?.title.isNullOrBlank()) {
                                GlassIconButton(if (lyricsVisible) CarSymbol.Close else CarSymbol.Lyrics,
                                    stringResource(if (lyricsVisible) R.string.close_lyrics else R.string.lyrics), {
                                        navigation.lyrics = !navigation.lyrics
                                    },
                                    selected = lyricsVisible, size = toolbarButtonSize)
                            }
                            if (queueShortcut && !queueOpen && !lyricsVisible) GlassIconButton(CarSymbol.Queue,
                                stringResource(R.string.up_next), { navigation.queue = true }, size = toolbarButtonSize)
                            if (showPlayerOptions) GlassIconButton(CarSymbol.More, stringResource(R.string.player_options),
                                { navigation.playerOptions = true }, selected = navigation.playerOptions, size = toolbarButtonSize)
                        }
                        when {
                            navigation.notificationsOpen -> CarNotificationsContent(notifications, Modifier.fillMaxWidth().weight(1f))
                            phoneVisible -> pageState.SaveableStateProvider("phone") {
                                CarPhoneContent(calls, navigation, Modifier.fillMaxWidth().weight(1f))
                            }
                             navigation.tool != null -> CarTools(checkNotNull(navigation.tool), navigation, app, Modifier.fillMaxWidth().weight(1f), maps) { map, place ->
                                workspace.open(map)
                                workspace.host?.navigate(place)
                             }
                            selected?.kind == AppKind.MESSAGING && !playerVisible -> CarNotificationsContent(notifications,
                                Modifier.fillMaxWidth().weight(1f), packageFilter = selected.component.packageName)
                            lyricsVisible -> LyricsContent(playerTrack, app.lyrics, control,
                                { libraryPlayer?.seekTo(it) ?: media.seekTo(it, playerTrack?.packageName) }, Modifier.fillMaxWidth().weight(1f))
                             queueOpen && queueTrack != null -> {
                                 val queueLibrary = library?.takeIf { it.app.component.packageName == queueTrack.packageName }
                                 MediaQueue(queueTrack, if (hostedPlayer != null) rememberArtwork(queueTrack.artwork) else album,
                                     hostedPlayer?.let { it::mediaControl } ?: control, { item ->
                                         val jumped = if (hostedPlayer != null) hostedPlayer.mediaJumpTo(item)
                                             else libraryPlayer?.jumpTo(item) ?: media.jumpTo(item, queueTrack.packageName)
                                         if (jumped) navigation.queue = false
                                         jumped
                                     }, Modifier.fillMaxWidth().weight(1f), { queueLibrary?.cachedArtwork(it) })
                             }
                            navigation.player -> MediaPlayer(playerTrack, control, Modifier.fillMaxWidth().weight(1f),
                                if (selected?.kind == AppKind.AUDIO || libraryPlayer != null) library?.playbackError else null,
                                bitmap = album, seekTo = { libraryPlayer?.seekTo(it) ?: media.seekTo(it, playerTrack?.packageName) },
                                customAction = { libraryPlayer?.customAction(it) ?: media.customAction(it, playerTrack?.packageName) })
                            browser != null -> {
                                Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    mediaSections.forEachIndexed { level, sections ->
                                        if (!compactSections || level == (if (showMainSections) 0 else 1)) {
                                            MediaSectionTabs(sections, compact = level > 0) {
                                                showMainSections = false
                                                browser.selectSection(level, it)
                                            }
                                        }
                                    }
                                    val stateKey = browser.app.component.flattenToString() + browser.location.joinToString("/", prefix = "/") { Uri.encode(it) } +
                                        "/${browser.page.folder?.page ?: 0}"
                                    pageState.SaveableStateProvider(stateKey) {
                                        MediaLibraryContent(browser, { navigation.player = true },
                                            { if (browser.canRefresh) browser.refresh() else workspace.open(browser.app) },
                                            Modifier.fillMaxWidth().weight(1f))
                                    }
                                }
                            }
                            hostedPage != null -> key(hostedPage) {
                                CarAppContent(hostedPage, navigation::home, Modifier.fillMaxWidth().weight(1f), headerInToolbar = true)
                            }
                            else -> CarAppPages(apps, workspace::open, exit, navigation::phone, appPager, { appPageCount = it }, Modifier.fillMaxWidth().weight(1f),
                                navigation.localHome) { tool ->
                                navigation.home()
                                navigation.tool = tool
                            }
                        }
                    } else Spacer(Modifier.weight(1f))
                    if (compactCall != null || pillTrack != null) Box(
                        Modifier.align(Alignment.CenterHorizontally).widthIn(max = if (browser != null && compactCall == null) 760.dp else 440.dp)
                            .fillMaxWidth(), contentAlignment = Alignment.Center
                    ) {
                        val opacity = if (denseChrome) .9f else .72f
                        when {
                            compactCall != null -> CallPill(compactCall, calls, navigation::phone, Modifier.carEntrance(compactCall.key), opacity)
                            pillTrack != null -> MiniPlayer(pillTrack, {
                                if (browser?.app?.component?.packageName == pillTrack.packageName) navigation.player = true
                                else openPlayer()
                            }, miniControl, Modifier.fillMaxWidth(), opacity, artwork = album, dock = browser != null)
                        }
                    }
                }
                CarSidebar(navigation, notices.size, openMap, openAudio, denseChrome, Modifier
                    .align(Alignment.CenterStart).padding(start = 8.dp, top = 8.dp, bottom = 8.dp).width(72.dp).fillMaxHeight(), splitVisible,
                    if (canSplit && maps.isNotEmpty()) toggleDashboard else null,
                    mapSource?.component?.packageName, audioSource?.component?.packageName)
                if (navigation.projected && !phoneVisible && callError != null) HostNotice(stringResource(checkNotNull(callError)), calls::dismissError,
                    Modifier.align(Alignment.TopCenter).padding(start = 108.dp, end = 24.dp, top = 16.dp).widthIn(max = 680.dp))
                if (navigation.projected && !navigation.notificationsOpen && !phoneVisible && currentCalls.isEmpty() && appearance.notificationBanners) {
                    CarNotificationBanner(notifications, { navigation.notificationsOpen = true },
                        Modifier.align(Alignment.TopCenter).padding(start = if (lyricsVisible) 24.dp else 108.dp, end = 24.dp, top = 16.dp))
                }
                if (navigation.realCar && navigation.projected && selectedHost?.navigating != true && !mapVisible &&
                    !navigation.notificationsOpen && !phoneVisible && appearance.phoneNavigation) {
                    phoneNavigation?.let { turn ->
                        GlassSurface(Modifier.align(Alignment.TopEnd).padding(top = 68.dp, end = 16.dp).widthIn(max = 280.dp)) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text(turn.title.ifBlank { turn.app }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (turn.text.isNotBlank()) Text(turn.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (navigation.playerOptions && showPlayerOptions) {
                    val dismiss = { navigation.playerOptions = false }
                    MediaPlayerOptions(optionsTrack,
                        openQueue = if (queueTrack != null && !queueShortcut) ({ dismiss(); navigation.queue = true }) else null,
                        openLibrary = playerLibrary?.let { { dismiss(); workspace.open(it) } },
                        setSpeed = if (adjustableSpeed) ({ speed -> hostedPlayer?.mediaSpeed(speed)
                            ?: libraryPlayer?.setSpeed(speed) ?: media.setSpeed(speed, optionsTrack?.packageName) }) else null,
                        dismiss = dismiss)
                }
            }
        }
        choosingApp?.let { kind ->
            val choices = if (kind == AppKind.MAP) maps else audioApps
            CarOverlay({ choosingApp = null }) {
                Surface(Modifier.padding(24.dp).widthIn(max = 560.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(if (kind == AppKind.MAP) R.string.navigation else R.string.choose_audio_app), style = MaterialTheme.typography.headlineSmall)
                        if (choices.isEmpty()) Text(stringResource(if (kind == AppKind.MAP) R.string.no_navigation_apps else R.string.no_audio_apps))
                        else Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { choices.forEach { choice ->
                            Surface(onClick = {
                                choosingApp = null
                                if (choosingDashboard) workspace.openDashboard(choice) else workspace.open(choice)
                            }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Row(Modifier.heightIn(min = 68.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    PackageIcon(choice.component.packageName, Modifier.size(44.dp))
                                    Text(choice.label, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        } }
                        TextButton(onClick = { choosingApp = null }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.cancel)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CarSidebar(navigation: CarNavigation, count: Int, openMap: () -> Unit, openAudio: () -> Unit, dense: Boolean, modifier: Modifier,
    split: Boolean, toggleSplit: (() -> Unit)?, mapPackage: String?, audioPackage: String?) {
    GlassSurface(modifier, CarPanelShape,
        opacity = if (dense) .64f else .54f, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 480.dp
            val short = maxHeight < 360.dp
            val buttonSize = when {
                maxHeight < 280.dp -> 40.dp
                compact -> 48.dp
                else -> 56.dp
            }
            val spacing = if (short) 2.dp else if (compact) 4.dp else 8.dp
            val pageControls = !navigation.notificationsOpen && !navigation.phoneOpen && navigation.tool == null
            Column(Modifier.fillMaxSize().padding(vertical = if (short) 4.dp else if (compact) 8.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (!short) CarSidebarStatus(compact)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(spacing)) {
                        CarRailButton(CarSymbol.Navigation, stringResource(R.string.navigation), openMap,
                             selected = pageControls && (navigation.dashboard || navigation.selected?.kind == AppKind.MAP && !navigation.player),
                             size = buttonSize, packageName = mapPackage)
                        CarRailButton(CarSymbol.Music, stringResource(R.string.media_apps), openAudio,
                              selected = pageControls && !navigation.dashboard &&
                                  (navigation.player || navigation.selected?.kind in setOf(AppKind.AUDIO, AppKind.TEMPLATED_MEDIA)),
                             size = buttonSize, packageName = audioPackage)
                        CarRailButton(CarSymbol.Phone, stringResource(R.string.phone), navigation::phone,
                            selected = navigation.phoneOpen && !navigation.notificationsOpen, size = buttonSize)
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Box {
                        CarRailButton(CarSymbol.Bell, stringResource(R.string.notification_count, count),
                             { navigation.phoneOpen = false; navigation.notificationsOpen = !navigation.notificationsOpen },
                             selected = navigation.notificationsOpen, size = buttonSize)
                        if (count > 0) Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(7.dp)
                            .background(MaterialTheme.colorScheme.tertiary, CircleShape))
                    }
                    if (toggleSplit != null) CarRailButton(if (split) CarSymbol.Fullscreen else CarSymbol.SplitScreen,
                        stringResource(if (split) R.string.fullscreen_view else R.string.split_screen), toggleSplit, selected = split, size = buttonSize)
                    CarRailButton(CarSymbol.Home, stringResource(R.string.home), navigation::home,
                         selected = pageControls && navigation.selected == null && !navigation.player && !navigation.dashboard, size = buttonSize)
                }
            }
        }
    }
}

@Composable
private fun CarRailButton(symbol: CarSymbol, label: String, click: () -> Unit, selected: Boolean, size: Dp, packageName: String? = null) {
    GlassSurface(Modifier.size(size).semantics { contentDescription = label; this.selected = selected },
        CarAppIconShape, selected = selected, onClick = click, opacity = 0f) {
        if (packageName != null) PackageIcon(packageName, Modifier.size(size - 8.dp).align(Alignment.Center))
        else CarGlyph(symbol, Modifier.size(28.dp).align(Alignment.Center), LocalContentColor.current)
    }
}

@Composable
private fun MiniPlayer(track: NowPlaying, open: () -> Unit, control: (Long) -> Boolean, modifier: Modifier, opacity: Float,
    artwork: android.graphics.Bitmap?, dock: Boolean = false) {
    val label = stringResource(R.string.now_playing)
    AlbumSceneTheme(artwork, dense = false) {
        GlassSurface(modifier.height(68.dp).semantics { contentDescription = "$label: ${track.title.orEmpty()}" },
            onClick = open, shape = if (dock) CarPanelShape else CircleShape,
            opacity = opacity, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            if (LocalCarDark.current && LocalAppSettings.current.artworkBackground && artwork != null) {
                AlbumBackdrop(artwork, Modifier.matchParentSize(), radius = 24.dp)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val showArtwork = maxWidth >= 340.dp
                Row(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showArtwork) ArtworkImage(artwork, Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)))
                    Column(Modifier.weight(1f)) {
                        Text(track.title ?: label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val subtitle = track.artist?.takeIf(String::isNotBlank) ?: track.album
                        if (dock && !subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    PlaybackControls(track, { control(it) }, size = 48.dp, playSize = 52.dp, plain = true)
                }
            }
        }
    }
}

@Composable
internal fun PackageIcon(packageName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon by produceState<android.graphics.Bitmap?>(null, packageName) {
        value = withContext(Dispatchers.IO) {
            try {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                if (drawable is AdaptiveIconDrawable) {
                    val bitmap = createBitmap(192, 192)
                    val inset = (192 * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
                    LayerDrawable(arrayOf(drawable.background, drawable.foreground)).apply {
                        setBounds(-inset, -inset, 192 + inset, 192 + inset)
                        draw(android.graphics.Canvas(bitmap))
                    }
                    bitmap
                } else drawable.toBitmap(192, 192)
            }
            catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }
        }
    }
    if (icon != null) ArtworkImage(icon, modifier.clip(CarAppIconShape))
    else Box(modifier.clip(CarAppIconShape).background(MaterialTheme.colorScheme.primary.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
        CarGlyph(CarSymbol.Veloce, Modifier.fillMaxSize(.6f), MaterialTheme.colorScheme.primary)
    }
}
