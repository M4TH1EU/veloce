@file:Suppress("RestrictedApi", "DEPRECATION")

package ch.broillet.veloce.hosting

import androidx.car.app.model.*
import androidx.car.app.model.signin.SignInTemplate
import androidx.car.app.navigation.model.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ch.broillet.veloce.ui.GlassSurface
import ch.broillet.veloce.ui.GlassIconButton
import ch.broillet.veloce.ui.CarSymbol
import ch.broillet.veloce.ui.CarGlyph
import ch.broillet.veloce.ui.CarTextButton
import ch.broillet.veloce.ui.LocalGlassOpacity
import ch.broillet.veloce.ui.carEntrance
import ch.broillet.veloce.ui.HostNotice
import ch.broillet.veloce.ui.CarPanelShape
import ch.broillet.veloce.ui.CarItemShape
import ch.broillet.veloce.ui.LocalCarDark
import ch.broillet.veloce.R
import androidx.car.app.media.model.MediaPlaybackTemplate
import androidx.compose.foundation.background
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import ch.broillet.veloce.ui.MediaPlayer
import ch.broillet.veloce.ui.rememberArtwork
import ch.broillet.veloce.ui.LocalAppSettings
import kotlinx.coroutines.delay

private val LocalCompactTemplate = staticCompositionLocalOf { false }

@Composable
internal fun CarAppContent(host: CarAppHost, home: () -> Unit, modifier: Modifier, mapInsets: PaddingValues = PaddingValues(12.dp),
    headerInToolbar: Boolean = false, bottomOverlay: Dp = 0.dp, mapScene: MapScene? = null, mapOverview: Boolean = false) {
    BoxWithConstraints(modifier) {
        CompositionLocalProvider(LocalGlassOpacity provides .8f, LocalCompactTemplate provides (maxHeight <= 420.dp)) {
            val failure = host.error
            val template = host.template
            when {
                failure != null -> Column(Modifier.fillMaxSize().padding(mapInsets).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                    Text("Could not open ${host.app.label}", style = MaterialTheme.typography.titleLarge)
                    Text(failure, maxLines = 5, overflow = TextOverflow.Ellipsis)
                    Text("Check the app’s host-validation patch and Car App Library compatibility. Details are in the connection log.")
                    CarTextButton("Home", home)
                }
                template == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                host.showRegisteredPlayback -> HostedMediaPlayer(host, Modifier.fillMaxSize())
                mapOverview -> MapOverviewContent(template as? NavigationTemplate, host, Modifier.fillMaxSize(), mapInsets, mapScene, bottomOverlay)
                else -> TemplateContent(template, host, Modifier.fillMaxSize(), mapInsets, !headerInToolbar, bottomOverlay, mapScene)
            }
            host.alert?.let { alert ->
                GlassSurface(Modifier.align(Alignment.TopCenter).padding(mapInsets).widthIn(max = 520.dp).keepMapGesturesOut(),
                    opacity = 1f) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CarGlyph(CarSymbol.Warning, Modifier.size(32.dp), MaterialTheme.colorScheme.primary)
                            Text(alert.title.text(), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            GlassIconButton(CarSymbol.Close, stringResource(R.string.dismiss_alert),
                                { host.dismissAlert(AlertCallback.REASON_USER_ACTION) })
                        }
                        if (alert.subtitle.text().isNotBlank()) {
                            Text(alert.subtitle.text(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (alert.actions.isNotEmpty()) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                alert.actions.forEach { action ->
                                    ActionButton(action, host) { host.selectAlertAction(alert, action) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
internal fun TemplateContent(template: Template, host: CarAppHost, modifier: Modifier, mapInsets: PaddingValues = PaddingValues(12.dp),
    showHeader: Boolean = true, bottomOverlay: Dp = 0.dp, mapScene: MapScene? = null) {
    if (template.hasMapSurface()) {
        MapTemplateContent(template, host, modifier, mapInsets, bottomOverlay, mapScene)
        return
    }
    when (template) {
        is PlaceListMapTemplate -> HostPlaceMap(template, host, modifier, showHeader)
        is SectionedItemTemplate -> SectionedContent(template, host, modifier, showHeader)
        is MediaPlaybackTemplate -> Column(modifier) {
            if (showHeader) TemplateHeader(template.header, null, null, host)
            HostedMediaPlayer(host, Modifier.weight(1f).fillMaxWidth())
        }
        is ListTemplate -> Column(modifier) {
            if (showHeader) TemplateHeader(template.header, template.title, template.headerAction, host)
            Loading(template.isLoading)
            if (template.singleList != null) ItemListContent(template.singleList, host, Modifier.weight(1f))
            else LazyColumn(Modifier.weight(1f)) {
                template.sectionedLists.forEach { section ->
                    item { Text(section.header.text(), Modifier.padding(8.dp), style = MaterialTheme.typography.titleMedium) }
                    itemsIndexed(section.itemList.items) { index, item -> ListItemContent(item, section.itemList, index, host) }
                }
            }
            Actions(footerActions(template.header, template.actionStrip, template.actions), host)
        }
        is GridTemplate -> Column(modifier) {
            if (showHeader) TemplateHeader(template.header, template.title, template.headerAction, host)
            Loading(template.isLoading)
            LazyVerticalGrid(GridCells.Adaptive(132.dp), Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 8.dp)) {
                items(template.singleList?.items.orEmpty()) { item ->
                    if (item is GridItem) GlassSurface(onClick = { host.click(item.onClickDelegate) }) {
                        Column(Modifier.fillMaxWidth().heightIn(min = 132.dp).padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CarImage(item.image, host, Modifier.size(40.dp))
                            Loading(item.isLoading)
                            Text(item.title.text(), maxLines = 2, style = MaterialTheme.typography.titleMedium,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis)
                            if (item.text.text().isNotBlank()) Text(item.text.text(), maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Actions(footerActions(template.header, template.actionStrip, template.actions), host)
        }
        is PaneTemplate -> Column(modifier) {
            if (showHeader) TemplateHeader(template.header, template.title, template.headerAction, host)
            PaneContent(template.pane, host, Modifier.weight(1f), template.header?.endHeaderActions.orEmpty())
            Actions(footerActions(template.header, template.actionStrip), host)
        }
        is MessageTemplate -> Column(modifier) {
            if (showHeader) TemplateHeader(template.header, template.title, template.headerAction, host)
            Loading(template.isLoading)
            Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.Center) {
                CarImage(template.icon, host)
                Text(template.message.text(), style = MaterialTheme.typography.titleLarge)
            }
            Actions(footerActions(template.header, template.actionStrip, template.actions), host)
        }
        is LongMessageTemplate -> Column(modifier) {
            if (showHeader) TemplateHeader(null, template.title, template.headerAction, host)
            LazyColumn(Modifier.weight(1f)) { item { Text(template.message.text(), Modifier.padding(16.dp)) } }
            Actions(template.actions + template.actionStrip?.actions.orEmpty(), host)
        }
        is SearchTemplate -> SearchContent(template, host, modifier, showHeader)
        is TabTemplate -> Column(modifier) {
            if (showHeader) Actions(listOfNotNull(template.headerAction), host)
            Loading(template.isLoading)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                template.tabs.forEach { tab ->
                    GlassSurface(onClick = { host.event { template.tabCallbackDelegate.sendTabSelected(tab.contentId, it) } },
                        selected = tab.contentId == template.activeTabContentId) {
                        Row(Modifier.heightIn(min = 68.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CarImage(tab.icon, host)
                            Text(tab.title.text(), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
            if (!template.isLoading) TemplateContent(template.tabContents.template, host, Modifier.weight(1f), showHeader = showHeader)
        }
        is SignInTemplate -> Column(modifier.padding(16.dp), verticalArrangement = Arrangement.Center) {
            if (showHeader) Text(template.title.text(), style = MaterialTheme.typography.titleLarge)
            Text(template.instructions.text())
            Text("Complete sign-in on your phone while parked, then reopen this app.")
        }
        else -> Column(modifier.padding(16.dp), verticalArrangement = Arrangement.Center) {
            Text("Unsupported car template: ${template.javaClass.simpleName}")
            Text("This app needs host functionality that Veloce has not implemented yet.")
        }
    }
}

@Composable
private fun HostedMediaPlayer(host: CarAppHost, modifier: Modifier) {
    val track = host.templatedTrack
    MediaPlayer(track, host::mediaControl, modifier, bitmap = rememberArtwork(track?.artwork), seekTo = host::mediaSeek,
        customAction = host::mediaAction)
}

internal fun footerActions(header: Header?, strip: ActionStrip?, actions: List<Action> = emptyList()): List<Action> =
    (actions + strip?.actions.orEmpty()).distinct().filterNot { it in header?.endHeaderActions.orEmpty() }

@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
internal fun Template?.hasMapSurface(): Boolean = when (this) {
    is NavigationTemplate, is MapWithContentTemplate, is MapTemplate, is PlaceListNavigationTemplate, is RoutePreviewNavigationTemplate -> true
    else -> false
}

@Composable
@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
private fun MapTemplateContent(template: Template, host: CarAppHost, modifier: Modifier, insets: PaddingValues,
    bottomOverlay: Dp, mapScene: MapScene?) {
    val navigation = template as? NavigationTemplate
    val controller = when (template) {
        is MapWithContentTemplate -> template.mapController
        is MapTemplate -> template.mapController
        else -> null
    }
    val actions = when (template) {
        is NavigationTemplate -> template.actionStrip
        is MapWithContentTemplate -> template.actionStrip
        is MapTemplate -> template.actionStrip
        is PlaceListNavigationTemplate -> template.actionStrip
        is RoutePreviewNavigationTemplate -> template.actionStrip
        else -> null
    }?.actions.orEmpty()
    val mapActions = when (template) {
        is NavigationTemplate -> template.mapActionStrip
        is PlaceListNavigationTemplate -> template.mapActionStrip
        is RoutePreviewNavigationTemplate -> template.mapActionStrip
        else -> controller?.mapActionStrip
    }?.actions.orEmpty()
    val pan = when (template) {
        is NavigationTemplate -> template.panModeDelegate
        is PlaceListNavigationTemplate -> template.panModeDelegate
        is RoutePreviewNavigationTemplate -> template.panModeDelegate
        else -> controller?.panModeDelegate
    }
    val panToggle = navigation?.panModeToggle
    val travel = navigation?.destinationTravelEstimate
    var panning by remember { mutableStateOf(false) }
    var touching by remember { mutableStateOf(false) }
    var rotaryMode by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val primary = actions.filter { it.type != Action.TYPE_PAN }.distinct()
    val ownStop = actions.any {
        it.title.text().equals("Stop", ignoreCase = true) || it.title.text().equals("Stop navigation", ignoreCase = true) ||
            it.title.text().equals("End route", ignoreCase = true)
    }
    val showStop = navigation != null && host.navigating && !ownStop
    val mapButtons = mapActions.filter { it.type != Action.TYPE_PAN && it !in primary }.distinct()
    val hasPan = (actions + mapActions).any { it.type == Action.TYPE_PAN }
    val setPanning: (Boolean) -> Unit = { enabled ->
        if (panning != enabled) {
            panning = enabled
            if (panToggle != null) host.event { panToggle.onCheckedChangeDelegate.sendCheckedChange(enabled, it) }
            else pan?.let { delegate -> host.event { delegate.sendPanModeChanged(enabled, it) } }
        }
    }
    val finishPan by rememberUpdatedState { setPanning(false) }
    LaunchedEffect(panning, touching) {
        if (panning && !touching) { delay(8_000); finishPan() }
    }
    DisposableEffect(host, mapScene) { onDispose {
        finishPan()
        mapScene?.panStart = {}
        mapScene?.panEnd = {}
        mapScene?.rotary = null
    } }
    val noticeSpace = if (host.notice != null) 80.dp else 0.dp
    val topHeight = noticeSpace + if (primary.isNotEmpty()) 64.dp else 0.dp
    var infoWidth by remember { mutableStateOf(0.dp) }
    var travelWidth by remember { mutableStateOf(0.dp) }
    BoxWithConstraints(modifier) {
        val start = insets.calculateStartPadding(direction)
        val end = insets.calculateEndPadding(direction)
        val availableWidth = (maxWidth - start - end).coerceAtLeast(0.dp)
        val navigationWidth = minOf(320.dp, availableWidth * .5f)
        val panelFraction = if (LocalCompactTemplate.current) .49f else .56f
        val panelWidth = if (navigation == null) minOf(availableWidth * panelFraction, 440.dp) else 0.dp
        val actionWidth = minOf(320.dp, (availableWidth - maxOf(navigationWidth.takeIf { navigation != null } ?: 0.dp, panelWidth) - 12.dp).coerceAtLeast(64.dp))
        val actionSize = minOf(64.dp, ((actionWidth - 8.dp * (primary.size - 1).coerceAtLeast(0)) / primary.size.coerceAtLeast(1)).coerceAtLeast(56.dp))
        val buttonRows = ((maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding() - topHeight - bottomOverlay - 12.dp) / 72.dp)
            .toInt().coerceAtLeast(1)
        val buttonColumns = mapButtons.chunked(buttonRows)
        val buttonInset = (buttonColumns.size * 76).dp
        val panelStart = start + if (panelWidth > 0.dp) panelWidth + 12.dp else 0.dp
        val sideWidth = if (navigation != null) maxOf(infoWidth, if (travel != null || showStop) travelWidth else 0.dp) else 0.dp
        val visibleInsets = PaddingValues(
            start = panelStart + if (sideWidth > 0.dp) sideWidth + 12.dp else 0.dp,
            top = insets.calculateTopPadding() + topHeight,
            end = end + buttonInset,
            bottom = insets.calculateBottomPadding() + bottomOverlay,
        )
        val stableStart = if (navigation != null) maxOf(visibleInsets.calculateStartPadding(direction), start + navigationWidth + 12.dp)
            else visibleInsets.calculateStartPadding(direction)
        val stableInsets = PaddingValues(start = stableStart, top = insets.calculateTopPadding() + maxOf(topHeight, 64.dp),
            end = end + maxOf(76.dp, buttonInset), bottom = insets.calculateBottomPadding() + bottomOverlay)
        val startPan = { touching = true; if (hasPan && panToggle?.isEnabled != false) setPanning(true) }
        val endPan = { touching = false }
        if (mapScene == null) MapSurface(host, Modifier.fillMaxSize(), visibleInsets, stableInsets, startPan, endPan)
        else SideEffect {
            mapScene.visibleInsets = visibleInsets
            mapScene.stableInsets = stableInsets
            mapScene.panStart = startPan
            mapScene.panEnd = endPan
            mapScene.rotary = if (rotaryMode == 0) null else ({ delta ->
                when (rotaryMode) {
                    1 -> {
                        val x = with(density) { (start + availableWidth / 2).toPx() }
                        val y = with(density) { (maxHeight / 2).toPx() }
                        host.gesture { it.onScale(x, y, Math.pow(1.12, -delta.toDouble()).toFloat()) }
                    }
                    2 -> host.gesture { it.onScroll(delta * 28f, 0f) }
                }
                true
            })
        }
        if (navigation != null && LocalAppSettings.current.turnEdge && host.navigating) {
            val routing = navigation.navigationInfo as? RoutingInfo
            val step = routing?.currentStep
            val turn = step?.clusterTurn(routing.currentDistance)
            val side = turn?.legacySide?.takeIf { it in 1..2 && (turn.meters ?: Int.MAX_VALUE) <= 400 }
            val glow = remember { androidx.compose.animation.core.Animatable(0f) }
            LaunchedEffect(step?.cue, step?.road, step?.maneuver?.type, side) {
                glow.snapTo(0f)
                if (side != null) {
                    glow.animateTo(.65f, androidx.compose.animation.core.tween(300))
                    delay(1_500)
                    glow.animateTo(0f, androidx.compose.animation.core.tween(700))
                }
            }
            if (side != null) {
                val tint = MaterialTheme.colorScheme.primary.copy(alpha = glow.value)
                val colors = if (side == 1) listOf(tint, androidx.compose.ui.graphics.Color.Transparent)
                    else listOf(androidx.compose.ui.graphics.Color.Transparent, tint)
                Box(Modifier.align(if (side == 1) Alignment.CenterStart else Alignment.CenterEnd).fillMaxHeight().width(18.dp)
                    .background(androidx.compose.ui.graphics.Brush.horizontalGradient(colors)))
            }
        }
        Row(Modifier.fillMaxSize().padding(insets),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (panelWidth > 0.dp) GlassSurface(Modifier.width(panelWidth).padding(bottom = bottomOverlay).fillMaxHeight(), CarPanelShape) {
                Box(Modifier.padding(8.dp)) {
                    MapPanel(template, host)
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.weight(1f)) {
                        Box(Modifier.widthIn(max = navigationWidth).onSizeChanged { infoWidth = with(density) { it.width.toDp() } }) {
                            if (navigation != null) NavigationInfo(navigation, host)
                        }
                    }
                    Box(Modifier.width(actionWidth).height(topHeight)) {
                        host.notice?.let { message ->
                            HostNotice(message, host::dismissNotice, Modifier.fillMaxWidth().carEntrance(message))
                        }
                        Row(Modifier.align(Alignment.TopEnd).fillMaxWidth().padding(top = noticeSpace)
                            .horizontalScroll(rememberScrollState()).widthIn(min = actionWidth), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            primary.forEach { ActionButton(it, host, compact = true, size = actionSize) }
                        }
                    }
                }
                Row(Modifier.align(Alignment.BottomEnd).padding(top = topHeight + 12.dp, bottom = bottomOverlay),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    buttonColumns.forEach { column ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            column.forEach { ActionButton(it, host, compact = true) }
                        }
                    }
                }
                if (mapScene != null && LocalAppSettings.current.mapRotary) {
                    FilledTonalButton(onClick = {
                        rotaryMode = (rotaryMode + 1) % 3
                        if (hasPan) setPanning(rotaryMode == 2)
                    }, modifier = Modifier.align(Alignment.CenterEnd).heightIn(min = 48.dp)) {
                        Text(stringResource(when (rotaryMode) {
                            1 -> R.string.rotary_zoom
                            2 -> R.string.rotary_pan
                            else -> R.string.rotary_focus
                        }))
                    }
                }
                if (travel != null || showStop) Box(Modifier.align(Alignment.BottomStart).padding(bottom = bottomOverlay)
                    .width(minOf(340.dp, (availableWidth - buttonInset).coerceAtLeast(1.dp)))
                    .onSizeChanged { travelWidth = with(density) { it.width.toDp() } }) {
                    TravelInfo(travel, if (showStop) host::stopNavigation else null)
                }
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
private fun MapPanel(template: Template, host: CarAppHost) {
    Column(Modifier.fillMaxSize()) {
        when (template) {
            is MapWithContentTemplate -> TemplateContent(template.contentTemplate, host, Modifier.fillMaxSize())
            is MapTemplate -> {
                TemplateHeader(template.header, null, null, host)
                template.pane?.let { PaneContent(it, host, Modifier.weight(1f), template.header?.endHeaderActions.orEmpty()) }
                template.itemList?.let { ItemListContent(it, host, Modifier.weight(1f)) }
            }
            is PlaceListNavigationTemplate -> {
                TemplateHeader(template.header, template.title, template.headerAction, host)
                Loading(template.isLoading)
                template.onContentRefreshDelegate?.let { delegate ->
                    CarTextButton("Refresh", { host.event { delegate.sendContentRefreshRequested(it) } })
                }
                ItemListContent(template.itemList, host, Modifier.weight(1f))
            }
            is RoutePreviewNavigationTemplate -> {
                TemplateHeader(template.header, template.title, template.headerAction, host)
                Loading(template.isLoading)
                ItemListContent(template.itemList, host, Modifier.weight(1f))
                template.navigateAction?.let { ActionButton(it, host,
                    size = if (LocalCompactTemplate.current) 52.dp else 68.dp,
                    fallbackLabel = stringResource(R.string.start_route), fallbackSymbol = CarSymbol.Navigation) }
            }
        }
    }
}

@Composable
private fun NavigationInfo(template: NavigationTemplate, host: CarAppHost) {
    if (template.navigationInfo == null) return
    GlassSurface(Modifier.widthIn(max = 360.dp).keepMapGesturesOut(), CarPanelShape) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (val info = template.navigationInfo) {
                is RoutingInfo -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Loading(info.isLoading)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val icon = info.currentStep?.maneuver?.icon
                        if (icon != null) CarImage(icon, host, Modifier.size(48.dp))
                        else info.currentStep?.let { step ->
                            Text(step.turnArrow(), style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (info.currentDistance != null) Text(info.currentDistance.distance(), style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.primary)
                            Text(info.currentStep?.cue.text(), fontSize = 20.sp, lineHeight = 26.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    info.currentStep?.lanesImage?.let { CarImage(it, host, Modifier.fillMaxWidth().height(48.dp)) }
                    if (info.currentStep?.lanesImage == null) info.currentStep?.lanes?.take(8)?.takeIf { it.isNotEmpty() }?.let { lanes ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            lanes.forEach { lane ->
                                val directions = lane.directions
                                val best = directions.firstOrNull { it.isRecommended } ?: directions.firstOrNull()
                                Text(best?.arrow().orEmpty(), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    color = if (best?.isRecommended == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                    info.currentStep?.road?.let { Text(it.text(), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    info.nextStep?.let { step ->
                        val cue = step.cue.text().ifBlank { step.road.text() }
                        if (cue.isNotBlank()) Text(stringResource(R.string.then_maneuver, step.turnArrow(), cue),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                is MessageInfo -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(info.title.text(), style = MaterialTheme.typography.titleLarge)
                    Text(info.text.text(), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

private fun Step.turnArrow(): String = when (maneuver?.type) {
    Maneuver.TYPE_KEEP_LEFT, Maneuver.TYPE_TURN_SLIGHT_LEFT, Maneuver.TYPE_FORK_LEFT, Maneuver.TYPE_MERGE_LEFT -> "↖"
    Maneuver.TYPE_KEEP_RIGHT, Maneuver.TYPE_TURN_SLIGHT_RIGHT, Maneuver.TYPE_FORK_RIGHT, Maneuver.TYPE_MERGE_RIGHT -> "↗"
    Maneuver.TYPE_TURN_NORMAL_LEFT, Maneuver.TYPE_TURN_SHARP_LEFT, Maneuver.TYPE_DESTINATION_LEFT -> "←"
    Maneuver.TYPE_TURN_NORMAL_RIGHT, Maneuver.TYPE_TURN_SHARP_RIGHT, Maneuver.TYPE_DESTINATION_RIGHT -> "→"
    Maneuver.TYPE_U_TURN_LEFT, Maneuver.TYPE_U_TURN_RIGHT -> "↶"
    Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW_WITH_ANGLE -> "⟳"
    Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE -> "⟲"
    Maneuver.TYPE_STRAIGHT, Maneuver.TYPE_DEPART, Maneuver.TYPE_DESTINATION_STRAIGHT -> "↑"
    else -> ""
}

private fun LaneDirection.arrow(): String = when (shape) {
    LaneDirection.SHAPE_STRAIGHT -> "↑"
    LaneDirection.SHAPE_SLIGHT_LEFT -> "↖"
    LaneDirection.SHAPE_SLIGHT_RIGHT -> "↗"
    LaneDirection.SHAPE_NORMAL_LEFT, LaneDirection.SHAPE_SHARP_LEFT -> "←"
    LaneDirection.SHAPE_NORMAL_RIGHT, LaneDirection.SHAPE_SHARP_RIGHT -> "→"
    LaneDirection.SHAPE_U_TURN_LEFT, LaneDirection.SHAPE_U_TURN_RIGHT -> "↶"
    else -> "·"
}

@Composable
private fun TravelInfo(estimate: TravelEstimate?, stop: (() -> Unit)?) {
    GlassSurface(Modifier.fillMaxWidth().keepMapGesturesOut()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (estimate != null) {
                    val duration = estimate.remainingTimeSeconds.takeIf { it >= 0 }?.let {
                        stringResource(R.string.remaining_minutes, (it + 59) / 60)
                    }
                    val summary = listOfNotNull(duration, estimate.remainingDistance.distance().takeIf { it.isNotBlank() }).joinToString(" · ")
                    if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    arrivalTime(estimate)?.let { Text(stringResource(R.string.arrival_time, it), style = MaterialTheme.typography.titleMedium) }
                    if (estimate.tripText.text().isNotBlank()) Text(estimate.tripText.text(), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else Text(stringResource(R.string.navigation), style = MaterialTheme.typography.titleLarge)
            }
            if (stop != null) GlassIconButton(CarSymbol.Close, stringResource(R.string.stop_navigation), stop, size = 52.dp)
        }
    }
}

@Composable
internal fun TemplateHeader(header: Header?, title: CarText?, action: Action?, host: CarAppHost) {
    val label = header?.title ?: title
    val leading = header?.startHeaderAction ?: action
    if (label == null && leading == null && header?.endHeaderActions.isNullOrEmpty()) return
    val compact = LocalCompactTemplate.current
    val buttonSize = if (compact) 52.dp else 68.dp
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (compact) 2.dp else 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
        leading?.let { ActionButton(it, host, size = buttonSize) }
        Text(label.text(), Modifier.weight(1f),
            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        header?.endHeaderActions?.forEach { ActionButton(it, host, size = buttonSize) }
    }
}

@Composable
private fun ItemListContent(list: ItemList?, host: CarAppHost, modifier: Modifier) {
    if (list == null) { Spacer(modifier); return }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    var selected by remember(list) { mutableIntStateOf(list.selectedIndex) }
    LaunchedEffect(list, state) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            if (visible.isNotEmpty()) list.onItemVisibilityChangedDelegate?.let { delegate ->
                host.event { delegate.sendItemVisibilityChanged(visible.first(), visible.last(), it) }
            }
        }
    }
    LazyColumn(modifier, state = state) {
        if (list.items.isEmpty()) item { Text(list.noItemsMessage.text(), Modifier.padding(16.dp)) }
        itemsIndexed(list.items) { index, item ->
            val delegate = list.onSelectedDelegate
            ListItemContent(item, list, index, host, selected = (selected == index).takeIf { delegate != null },
                select = delegate?.let { { selected = index; host.event { callback -> it.sendSelected(index, callback) } } })
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
internal fun ListItemContent(item: Item, list: ItemList?, index: Int, host: CarAppHost,
    selected: Boolean? = null, select: (() -> Unit)? = null) {
    if (item !is Row) { Text("Unsupported item: ${item.javaClass.simpleName}"); return }
    val selection = list?.onSelectedDelegate
    val clickable = select != null || selection != null || item.onClickDelegate != null
    val checked = selected ?: (selection != null && list.selectedIndex == index)
    val compact = LocalCompactTemplate.current
    val iconSize = if (compact) 32.dp else 40.dp
    GlassSurface(onClick = if (clickable) ({
        if (select != null) select()
        else if (selection != null) host.event { selection.sendSelected(index, it) }
        else host.click(item.onClickDelegate)
    }) else null, enabled = item.isEnabled, selected = checked,
        modifier = Modifier.fillMaxWidth().padding(vertical = if (compact) 3.dp else 4.dp).heightIn(min = if (compact) 60.dp else 80.dp),
        shape = CarItemShape) {
        Row(Modifier.padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 8.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
            if (selection != null || selected != null) RadioButton(selected = checked, onClick = null)
            CarImage(item.image, host, Modifier.size(iconSize))
            Column(Modifier.weight(1f)) {
                Text(item.title.text(), style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                item.texts.forEach { detail ->
                    val value = detail.text()
                    if (detail.isPlaceTag()) {
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp)) {
                            Text(value, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else Text(value, style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                item.progressBar?.let { progress ->
                    LinearProgressIndicator(progress = { progress.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
            item.toggle?.let { toggle ->
                key(host.template.pageTitle(), item.title.text()) {
                    var checked by remember(toggle.isChecked) { mutableStateOf(toggle.isChecked) }
                    Switch(checked, { value ->
                        checked = value
                        host.event { toggle.onCheckedChangeDelegate.sendCheckedChange(value, it) }
                    }, enabled = toggle.isEnabled)
                }
            }
            CarImage(item.endImage, host, Modifier.size(iconSize))
            item.actions.forEach { ActionButton(it, host, size = if (compact) 52.dp else 68.dp) }
        }
    }
}

@Composable
private fun PaneContent(pane: Pane, host: CarAppHost, modifier: Modifier, headerActions: List<Action> = emptyList()) {
    Column(modifier) {
        Loading(pane.isLoading)
        LazyColumn(Modifier.weight(1f)) {
            pane.image?.let { image -> item { CarImage(image, host) } }
            itemsIndexed(pane.rows) { index, row -> ListItemContent(row, null, index, host) }
        }
        Actions(pane.actions.filterNot { it in headerActions }, host)
    }
}

@Composable
private fun SearchContent(template: SearchTemplate, host: CarAppHost, modifier: Modifier, showToolbar: Boolean) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (LocalCompactTemplate.current) 8.dp else 12.dp)) {
        if (showToolbar) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            template.headerAction?.let { ActionButton(it, host, size = 56.dp) }
            HostedSearch(template, host)
        }
        Loading(template.isLoading)
        ItemListContent(template.itemList, host, Modifier.weight(1f))
        Actions(template.actionStrip?.actions.orEmpty(), host)
    }
}

@Composable
internal fun Actions(actions: List<Action>, host: CarAppHost) {
    if (actions.isEmpty()) return
    val compact = LocalCompactTemplate.current
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
        actions.forEach { ActionButton(it, host, size = if (compact) 52.dp else 68.dp) }
    }
}

@Composable
internal fun ActionButton(action: Action, host: CarAppHost, compact: Boolean = false,
    size: Dp = if (compact) 64.dp else 68.dp, fallbackLabel: String? = null, fallbackSymbol: CarSymbol = CarSymbol.Info,
    onClick: (() -> Unit)? = null) {
    val click = onClick ?: { host.click(action) }
    val opacity = if (compact) .8f else LocalGlassOpacity.current
    if (action.type == Action.TYPE_BACK) {
        GlassIconButton(CarSymbol.Back, stringResource(R.string.back), click, enabled = action.isEnabled, opacity = opacity, size = size)
        return
    }
    val icon = action.icon ?: action.title.inlineIcon()
    val title = action.title.actionTitle().ifEmpty { fallbackLabel.orEmpty() }.ifEmpty {
        when (action.type) {
            Action.TYPE_APP_ICON -> stringResource(R.string.home)
            Action.TYPE_PAN -> stringResource(R.string.pan_map)
            else -> ""
        }
    }
    if (action.type == Action.TYPE_MEDIA_PLAYBACK && icon == null && title.isBlank()) {
        GlassIconButton(CarSymbol.Music, stringResource(R.string.now_playing), click,
            selected = host.templatedTrack?.playing == true, enabled = action.isEnabled, opacity = opacity, size = size)
        return
    }
    val primary = action.flags and Action.FLAG_PRIMARY != 0 || fallbackLabel != null
    val description = title.ifBlank { stringResource(R.string.information) }
    val symbol = when (action.type) {
        Action.TYPE_PAN -> CarSymbol.Pan
        Action.TYPE_APP_ICON -> CarSymbol.Home
        else -> fallbackSymbol
    }
    val leading: (@Composable () -> Unit)? = if (icon != null || title.isEmpty() || symbol != CarSymbol.Info) ({
        CarImage(icon, host, Modifier.size(28.dp), defaultTint = LocalContentColor.current, fallback = symbol)
    }) else null
    val modifier = Modifier.widthIn(min = size, max = if (compact) 200.dp else 320.dp).semantics { contentDescription = description }
    if (title.isNotEmpty()) CarTextButton(title, click, modifier, selected = primary, enabled = action.isEnabled, size = size, leading = leading)
    else GlassSurface(modifier.size(size), RoundedCornerShape(size / 2), selected = primary,
        onClick = click, enabled = action.isEnabled, opacity = opacity) {
        Box(Modifier.align(Alignment.Center)) { leading?.invoke() }
    }
}

@Composable
internal fun CarImage(icon: CarIcon?, host: CarAppHost, modifier: Modifier = Modifier,
    defaultTint: Color? = null, fallback: CarSymbol? = null) {
    if (icon == null) {
        fallback?.let { CarGlyph(it, modifier.size(32.dp), defaultTint ?: MaterialTheme.colorScheme.onSurface) }
        return
    }
    val configuration = LocalConfiguration.current
    val dark = LocalCarDark.current
    val tinted = defaultTint != null && icon.type != CarIcon.TYPE_APP_ICON
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, host, icon, tinted, configuration, dark) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { loadCarImage(host.imageContext(configuration, dark), icon, host.app.component.packageName, tinted)?.asImageBitmap() }
                .getOrNull()
        }
    }
    val tint = if (icon.type == CarIcon.TYPE_APP_ICON) null else defaultTint ?: icon.tint?.let { color ->
        when (color.type) {
            CarColor.TYPE_CUSTOM -> Color(if (dark) color.colorDark else color.color)
            CarColor.TYPE_PRIMARY -> MaterialTheme.colorScheme.primary
            CarColor.TYPE_SECONDARY -> MaterialTheme.colorScheme.secondary
            CarColor.TYPE_RED -> Color(0xFFEE675C)
            CarColor.TYPE_GREEN -> Color(0xFF61AC70)
            CarColor.TYPE_BLUE -> Color(0xFF669DF6)
            CarColor.TYPE_YELLOW -> Color(0xFFE9A240)
            else -> MaterialTheme.colorScheme.onSurface
        }
    }
    bitmap?.let { Image(it, contentDescription = null, modifier = modifier.size(32.dp), colorFilter = tint?.let(ColorFilter::tint)) }
        ?: when (icon.type) {
            CarIcon.TYPE_BACK -> CarGlyph(CarSymbol.Back, modifier.size(32.dp), MaterialTheme.colorScheme.onSurface)
            CarIcon.TYPE_ALERT, CarIcon.TYPE_ERROR -> CarGlyph(CarSymbol.Warning, modifier.size(32.dp), MaterialTheme.colorScheme.error)
            CarIcon.TYPE_PAN -> CarGlyph(CarSymbol.Pan, modifier.size(32.dp), MaterialTheme.colorScheme.onSurface)
            CarIcon.TYPE_MEDIA_PLAYBACK -> CarGlyph(CarSymbol.Music, modifier.size(32.dp), MaterialTheme.colorScheme.onSurface)
            else -> fallback?.let { CarGlyph(it, modifier.size(32.dp), tint ?: MaterialTheme.colorScheme.onSurface) }
        }
}

@Composable
private fun Loading(loading: Boolean) { if (loading) LinearProgressIndicator(Modifier.fillMaxWidth()) }
