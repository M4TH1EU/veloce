@file:Suppress("RestrictedApi", "DEPRECATION")

package ch.broillet.veloce.hosting

import androidx.car.app.model.ItemList
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.Row
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.ui.GlassSurface
import ch.broillet.veloce.ui.LocalAppSettings
import kotlinx.coroutines.delay
import kotlin.math.*

private data class Point(val x: Double, val y: Double)
private data class PlottedPlace(val id: Int, val title: String, val coordinates: Point)

private fun projection(latitude: Double, longitude: Double): Point {
    val rad = latitude.coerceIn(-85.05112878, 85.05112878) * PI / 180
    return Point((longitude + 180) / 360, (1 - ln(tan(rad) + 1 / cos(rad)) / PI) / 2)
}

@Composable
internal fun HostPlaceMap(template: PlaceListMapTemplate, host: CarAppHost, modifier: Modifier, showHeader: Boolean) {
    val app = LocalContext.current.applicationContext as VeloceApplication
    val list = template.itemList
    val rows = list?.items.orEmpty()
    val places = remember(rows) {
        rows.mapIndexedNotNull { index, item ->
            val row = item as? Row ?: return@mapIndexedNotNull null
            val location = row.metadata?.place?.location ?: return@mapIndexedNotNull null
            if (location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return@mapIndexedNotNull null
            PlottedPlace(index, row.title.text(), projection(location.latitude, location.longitude))
        }
    }
    var selected by remember(host, list) { mutableIntStateOf(list?.selectedIndex ?: -1) }
    var showMap by remember(host) { mutableStateOf(false) }
    var save by remember { mutableStateOf(false) }
    val open: (Int) -> Unit = { index ->
        selected = index
        val row = rows.getOrNull(index) as? Row
        val delegate = list?.onSelectedDelegate
        if (delegate != null) host.event { delegate.sendSelected(index, it) }
        else row?.onClickDelegate?.let(host::click)
    }
    Column(modifier) {
        if (showHeader) TemplateHeader(null, template.title, template.headerAction, host)
        if (template.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 620.dp
            Column {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (wide || !showMap || places.isEmpty()) {
                        LazyColumn(Modifier.weight(if (wide && places.isNotEmpty()) .48f else 1f).fillMaxHeight()) {
                            if (rows.isEmpty() && !template.isLoading) item { Text(list?.noItemsMessage.text(), Modifier.padding(12.dp)) }
                            itemsIndexed(rows) { index, item ->
                                ListItemContent(item, null, index, host, selected = index == selected, select = { open(index) })
                            }
                        }
                    }
                    if ((wide || showMap) && places.isNotEmpty()) PlaceMap(places, selected, { selected = it },
                        online = LocalAppSettings.current.placeTiles, modifier = Modifier.weight(.52f).fillMaxHeight())
                }
                if (!wide && places.isNotEmpty()) TextButton(onClick = { showMap = !showMap }) {
                    Text(stringResource(if (showMap) R.string.place_list else R.string.place_map))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (places.any { it.id == selected }) FilledTonalButton(onClick = { save = true }) { Text(stringResource(R.string.save_place)) }
            template.onContentRefreshDelegate?.let { refresh ->
                TextButton(onClick = { host.event { refresh.sendContentRefreshRequested(it) } }) { Text(stringResource(R.string.refresh)) }
            }
            template.actionStrip?.actions.orEmpty().forEach { ActionButton(it, host, compact = true) }
        }
    }
    if (save) {
        val row = rows.getOrNull(selected) as? Row
        val location = row?.metadata?.place?.location
        if (row != null && location != null) SavePlaceDialog(row.title.text(), location.latitude, location.longitude, app.places) { save = false }
    }
}

@Composable
private fun PlaceMap(places: List<PlottedPlace>, selected: Int, select: (Int) -> Unit, online: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val tiles = remember(context) { PlaceMapTiles(context.applicationContext) }
    val edge = with(LocalDensity.current) { 256.dp.toPx() }.toDouble()
    var view by remember { mutableStateOf(IntSize.Zero) }
    val first = places.first()
    val fit = remember(places, view, edge) {
        val minX = places.minOf { it.coordinates.x }
        val maxX = places.maxOf { it.coordinates.x }
        val localX = maxX - minX <= .5
        val minY = places.minOf { it.coordinates.y }
        val maxY = places.maxOf { it.coordinates.y }
        val center = if (localX) Point((minX + maxX) / 2, (minY + maxY) / 2) else first.coordinates
        val ratio = max((maxX - minX) * edge / view.width.coerceAtLeast(1), (maxY - minY) * edge / view.height.coerceAtLeast(1))
        center to if (!localX) 4 else floor(-log2(ratio * 2)).toInt().coerceIn(2, 16)
    }
    var center by remember(fit) { mutableStateOf(fit.first) }
    var zoom by remember(fit) { mutableIntStateOf(fit.second) }
    val grid = 1 shl zoom
    val scale = grid * edge
    val positions = remember(view, center, grid, edge) {
        if (view == IntSize.Zero) emptyList() else {
            val x = center.x * grid
            val y = center.y * grid
            val left = floor(x - view.width / (2 * edge)).toInt()
            val right = floor(x + view.width / (2 * edge)).toInt()
            val top = floor(y - view.height / (2 * edge)).toInt().coerceIn(0, grid - 1)
            val end = floor(y + view.height / (2 * edge)).toInt().coerceIn(0, grid - 1)
            buildList {
                for (column in left..right.coerceAtMost(left + 7)) for (row in top..end.coerceAtMost(top + 7)) {
                    add(MapTile(zoom, Math.floorMod(column, grid), row) to IntOffset(
                        ((column - x) * edge + view.width / 2).roundToInt(), ((row - y) * edge + view.height / 2).roundToInt()))
                }
            }
        }
    }
    val requested = positions.map { it.first }.distinct()
    val images = remember(online) { mutableStateMapOf<MapTile, ImageBitmap>() }
    LaunchedEffect(online, requested) {
        if (!online || requested.isEmpty()) return@LaunchedEffect
        delay(250)
        images.keys.filter { it !in requested }.forEach(images::remove)
        requested.forEach { tile -> if (tile !in images) tiles.tile(tile)?.let { images[tile] = it } }
    }
    fun position(point: Point, size: IntSize): Offset {
        val dx = point.x - center.x
        val wrapped = dx - round(dx)
        return Offset((wrapped * scale + size.width / 2).toFloat(), ((point.y - center.y) * scale + size.height / 2).toFloat())
    }
    val marker = MaterialTheme.colorScheme.primary
    val ring = MaterialTheme.colorScheme.surface
    val selectPlace by rememberUpdatedState(select)
    val actualCenter by rememberUpdatedState(center)
    val viewScale by rememberUpdatedState(scale)
    val locate by rememberUpdatedState(::position)
    Box(modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).onSizeChanged { view = it }) {
        Canvas(Modifier.fillMaxSize().pointerInput(places) {
            detectTapGestures { touch ->
                places.minByOrNull { (locate(it.coordinates, view) - touch).getDistance() }
                    ?.takeIf { (locate(it.coordinates, view) - touch).getDistance() <= 36.dp.toPx() }?.let { selectPlace(it.id) }
            }
        }.pointerInput(Unit) {
            detectDragGestures { change, delta ->
                change.consume()
                center = Point((actualCenter.x - delta.x / viewScale + 1) % 1, (actualCenter.y - delta.y / viewScale).coerceIn(0.0, 1.0))
            }
        }) {
            positions.forEach { (tile, offset) ->
                images[tile]?.let {
                    val size = (edge.roundToInt() + 1).coerceAtLeast(1)
                    drawImage(it, dstOffset = offset, dstSize = IntSize(size, size))
                }
            }
            places.forEach { place ->
                val point = position(place.coordinates, view)
                val radius = if (place.id == selected) 13.dp.toPx() else 8.dp.toPx()
                drawCircle(ring, radius + 3.dp.toPx(), point)
                drawCircle(marker, radius, point)
            }
        }
        Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(onClick = { zoom-- }, enabled = zoom > 2, modifier = Modifier.heightIn(min = 48.dp)) { Text("−") }
            FilledTonalButton(onClick = { zoom++ }, enabled = zoom < 18, modifier = Modifier.heightIn(min = 48.dp)) { Text("+") }
        }
        val chosen = places.firstOrNull { it.id == selected }
        GlassSurface(Modifier.align(Alignment.BottomStart).padding(8.dp), opacity = .94f) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                chosen?.let { Text(it.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(stringResource(if (online) R.string.osm_credit else R.string.place_map_offline), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
