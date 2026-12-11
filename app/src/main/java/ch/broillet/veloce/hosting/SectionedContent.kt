@file:Suppress("RestrictedApi")

package ch.broillet.veloce.hosting

import androidx.car.app.model.GridItem
import androidx.car.app.model.GridSection
import androidx.car.app.model.Item
import androidx.car.app.model.RowSection
import androidx.car.app.model.Section
import androidx.car.app.model.SectionedItemTemplate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.broillet.veloce.R
import ch.broillet.veloce.ui.GlassSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private data class LoadedSection(val section: Section<*>, val entries: List<Item>)

@Composable
internal fun SectionedContent(template: SectionedItemTemplate, host: CarAppHost, modifier: Modifier, showHeader: Boolean) {
    var loaded by remember(template) { mutableStateOf<List<LoadedSection>?>(null) }
    var failed by remember(template) { mutableStateOf(false) }
    LaunchedEffect(host, template) {
        if (template.isLoading) return@LaunchedEffect
        try {
            var remaining = 1_000
            val sections = mutableListOf<LoadedSection>()
            for (section in template.sections.take(50)) {
                val count = section.itemsDelegate.size.coerceIn(0, remaining)
                val entries = buildList {
                    for (start in 0 until count step 24) {
                        addAll(host.sectionItems(section.itemsDelegate, start, minOf(count, start + 24) - 1))
                    }
                }
                sections += LoadedSection(section, entries)
                remaining -= count
                if (remaining == 0) break
            }
            loaded = sections
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { failed = true }
    }
    val grid = rememberLazyGridState()
    LaunchedEffect(template, loaded) {
        if (template.scrollStatePersistenceStrategy == SectionedItemTemplate.SCROLL_STATE_RESET_TO_TOP && !loaded.isNullOrEmpty()) grid.scrollToItem(0)
    }
    val sections = loaded.orEmpty()
    val selectedRows = remember(template) { mutableStateMapOf<Int, Int>() }
    val alphabetical = remember(template.alphabeticalIndexingStrategy, sections) {
        if (template.alphabeticalIndexingStrategy == SectionedItemTemplate.ALPHABETICAL_INDEXING_DISABLED) emptyMap()
        else sectionIndex(sections, template.alphabeticalIndexingStrategy == SectionedItemTemplate.ALPHABETICAL_INDEXING_TITLE_IGNORE_ARTICLES_AND_SYMBOLS)
    }
    val scope = rememberCoroutineScope()
    var showIndex by remember { mutableStateOf(false) }
    LaunchedEffect(host, sections, grid) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }.collect { keys ->
            sections.forEachIndexed { index, section ->
                val visible = keys.mapNotNull { key -> key.substringAfter("$index:", "").toIntOrNull().takeIf { key.startsWith("$index:") } }
                val callback = section.section.onItemVisibilityChangedDelegate
                if (callback != null && visible.isNotEmpty()) host.event { callback.sendItemVisibilityChanged(visible.min(), visible.max(), it) }
            }
        }
    }
    Column(modifier) {
        if (showHeader) TemplateHeader(template.header, null, null, host)
        if ((template.isLoading || loaded == null) && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) Text(stringResource(R.string.section_load_failed), Modifier.padding(12.dp))
        if (showIndex && alphabetical.isNotEmpty()) {
            val letters = alphabetical.keys.toList()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(letters.size) { i ->
                    val letter = letters[i]
                    FilledTonalButton(onClick = {
                        scope.launch { grid.scrollToItem(checkNotNull(alphabetical[letter])) }
                    }, modifier = Modifier.heightIn(min = 48.dp)) { Text(letter) }
                }
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(132.dp), Modifier.fillMaxWidth().weight(1f), state = grid,
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sections.forEachIndexed { index, group ->
                val section = group.section
                val rows = section as? RowSection
                val tiles = section as? GridSection
                if (section.title != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(section.title.text(), Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
                }
                if (group.entries.isEmpty() && section.noItemsMessage != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(section.noItemsMessage.text(), Modifier.padding(8.dp))
                }
                itemsIndexed(group.entries, key = { itemIndex, _ -> "$index:$itemIndex" }, span = { _, _ ->
                    GridItemSpan(when (tiles?.itemSize) {
                        GridSection.ITEM_SIZE_EXTRA_LARGE -> maxLineSpan
                        GridSection.ITEM_SIZE_LARGE -> minOf(2, maxLineSpan)
                        null -> maxLineSpan
                        else -> 1
                    })
                }) { position, item ->
                    if (item is GridItem) SectionTile(item, tiles?.itemImageShape == GridSection.ITEM_IMAGE_SHAPE_CIRCLE, host)
                    else {
                        val selectable = rows?.isSelectionGroup == true
                        val selection = selectedRows[index] ?: rows?.initialSelectedIndex
                        ListItemContent(item, null, position, host,
                            selected = (selection == position).takeIf { selectable },
                            select = if (selectable && item is androidx.car.app.model.Row && item.onClickDelegate != null) ({
                                selectedRows[index] = position
                                host.click(item.onClickDelegate)
                            }) else null)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (alphabetical.size > 1) TextButton(onClick = { showIndex = !showIndex }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.alphabetical_index))
            }
            Actions(footerActions(template.header, null, template.actions), host)
        }
    }
}

private fun sectionIndex(sections: List<LoadedSection>, ignoreArticles: Boolean): Map<String, Int> {
    val results = linkedMapOf<String, Int>()
    var position = 0
    for ((section, entries) in sections) {
        if (section.title != null) position++
        if (entries.isEmpty() && section.noItemsMessage != null) position++
        for (item in entries) {
            val title = when (item) {
                is GridItem -> item.title.text().takeIf { item.isIndexable }
                is androidx.car.app.model.Row -> item.title.text().takeIf { item.isIndexable }
                else -> null
            }?.trim()
            val normalized = if (ignoreArticles) title?.trimStart { !it.isLetterOrDigit() }
                ?.replaceFirst(Regex("(?i)^(the |an |a |les |le |la |l[’'])"), "") else title
            normalized?.firstOrNull()?.let { char ->
                val letter = if (char.isLetter()) char.toString().uppercase(Locale.getDefault()) else "#"
                results.putIfAbsent(letter, position)
            }
            position++
        }
    }
    val compare = java.text.Collator.getInstance()
    return results.toSortedMap { first, second -> compare.compare(first, second).takeUnless { it == 0 } ?: first.compareTo(second) }
}

@Composable
@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
private fun SectionTile(tile: GridItem, round: Boolean, host: CarAppHost) {
    GlassSurface(onClick = tile.onClickDelegate?.let { { host.click(it) } }) {
        Column(Modifier.fillMaxWidth().heightIn(min = 112.dp).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
            if (tile.isLoading) CircularProgressIndicator(Modifier.size(32.dp))
            else Box(Modifier.size(52.dp)) {
                CarImage(tile.image, host, Modifier.fillMaxSize().then(if (round) Modifier.clip(CircleShape) else Modifier))
                val badge = tile.badge
                if (badge?.icon != null) Surface(Modifier.align(Alignment.BottomEnd).size(22.dp), shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer) {
                    CarImage(badge.icon, host, Modifier.padding(3.dp))
                } else if (badge?.hasDot() == true) Surface(Modifier.align(Alignment.TopEnd).size(10.dp), shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiary) {}
            }
            Text(tile.title.text(), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            if (tile.text != null) Text(tile.text.text(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            tile.progressBar?.let { progress -> LinearProgressIndicator(progress = { progress.progress.coerceIn(0f, 1f) }, Modifier.fillMaxWidth()) }
        }
    }
}
