package ch.broillet.veloce.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.Call
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.calls.CarCalls
import ch.broillet.veloce.calls.ContactBook
import ch.broillet.veloce.calls.ContactSection
import ch.broillet.veloce.calls.DialEntry
import ch.broillet.veloce.calls.loadCallContacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class DialerPage(val label: Int) {
    CONTACTS(R.string.contacts), FAVORITES(R.string.favorites), KEYPAD(R.string.keypad),
    RECENTS(R.string.call_recents), MISSED(R.string.call_missed)
}
private data class DialTarget(val name: String, val number: String)

@Composable
internal fun CarPhoneContent(calls: CarCalls, navigation: CarNavigation, modifier: Modifier) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val current by calls.calls.collectAsStateWithLifecycle()
    val error by calls.error.collectAsStateWithLifecycle()
    val contactsAccess by calls.contactsAccess.collectAsStateWithLifecycle()
    val hasRole by calls.dialerRole.collectAsStateWithLifecycle()
    val historyAccess by calls.historyAccess.collectAsStateWithLifecycle()
    val phone = calls.phone
    val favorites = phone?.favorites?.collectAsStateWithLifecycle()?.value.orEmpty()
    var savedPage by rememberSaveable { mutableStateOf(DialerPage.CONTACTS) }
    val destinations = if (hasRole) DialerPage.entries else DialerPage.entries.take(3)
    val page = savedPage.takeIf { it in destinations } ?: DialerPage.CONTACTS
    val historyPage = page == DialerPage.RECENTS || page == DialerPage.MISSED
    val contactPage = page == DialerPage.CONTACTS || page == DialerPage.FAVORITES
    val searchContacts = page == DialerPage.CONTACTS && hasRole
    var number by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var alphabet by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DialTarget?>(null) }
    var tones by remember { mutableStateOf<Int?>(null) }
    val toneCall = tones?.takeIf { id -> current.any { it.telecomCall?.let { call -> call.id == id && call.state == Call.STATE_ACTIVE } == true } }
    var revision by remember { mutableIntStateOf(0) }
    val contactsList = rememberLazyListState()
    val favoritesList = rememberLazyListState()
    val list = if (page == DialerPage.FAVORITES) favoritesList else contactsList
    val scope = rememberCoroutineScope()
    val alphabetLabel = stringResource(R.string.pick_contact_letter)
    val searchLabel = stringResource(R.string.search)
    val keyboard = LocalCarKeyboard.current
    SideEffect {
        navigation.phoneBack = when {
            toneCall != null -> ({ tones = null })
            pending != null -> ({ pending = null })
            alphabet -> ({ alphabet = false })
            else -> null
        }
    }
    DisposableEffect(navigation) { onDispose { navigation.phoneBack = null } }
    LaunchedEffect(current.isNotEmpty()) { if (current.isNotEmpty()) { pending = null; alphabet = false } }
    LaunchedEffect(toneCall) { if (toneCall == null) tones = null }
    DisposableEffect(context, contactsAccess) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        val observing = contactsAccess && runCatching {
            context.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
        }.isSuccess
        onDispose { if (observing) context.contentResolver.unregisterContentObserver(observer) }
    }
    val book by produceState<Result<ContactBook>?>(null, contactsAccess, revision, locale) {
        value = null
        if (contactsAccess) value = try { Result.success(loadCallContacts(context, locale)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: RuntimeException) { Result.failure(failure) }
    }
    val sections = remember(book, page, favorites, query, searchContacts) {
        val digits = query.filter(Char::isDigit).takeIf { query.none(Char::isLetter) && it.isNotEmpty() }
        book?.getOrNull()?.sections.orEmpty().mapNotNull { section ->
            val contacts = when (page) {
                DialerPage.FAVORITES -> section.contacts.filter { it.favorite || it.number in favorites }
                DialerPage.CONTACTS -> if (!searchContacts || query.isBlank()) section.contacts else section.contacts.filter {
                    it.name.contains(query, ignoreCase = true) || digits != null && it.number.filter(Char::isDigit).contains(digits)
                }
                else -> section.contacts
            }
            contacts.takeIf { it.isNotEmpty() }?.let { ContactSection(section.letter, it) }
        }
    }
    val otherFavorites = remember(sections, page, favorites) {
        if (page != DialerPage.FAVORITES) emptyList()
        else (favorites - sections.flatMap { section -> section.contacts.map { it.number } }.toSet()).sorted()
    }
    val positions = remember(sections, otherFavorites.size) { buildMap {
        var offset = otherFavorites.size
        sections.forEach { section -> put(section.letter, offset); offset += section.contacts.size + 1 }
    } }
    val history by produceState<List<DialEntry>?>(null, historyPage, page, historyAccess, current.isEmpty()) {
        value = null
        if (historyPage && historyAccess && current.isEmpty()) value = withContext(Dispatchers.IO) {
            phone?.entries(false).orEmpty().filter { page != DialerPage.MISSED || it.missed }
        }
    }
    Box(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassIconButton(CarSymbol.Back, stringResource(R.string.back), { navigation.back {} }, size = 56.dp)
                if (current.isNotEmpty()) {
                    Text(stringResource(R.string.phone), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    GlassIconButton(CarSymbol.Minimize, stringResource(R.string.minimize_call), { navigation.back {} }, size = 56.dp)
                } else {
                    val tabs = if (hasRole) Modifier.weight(1f).horizontalScroll(rememberScrollState()) else Modifier.weight(1f)
                    Row(tabs, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        destinations.forEach { destination ->
                            val tab = if (hasRole) Modifier.widthIn(min = 96.dp) else Modifier.weight(1f)
                            GlassSurface(tab.fillMaxHeight().semantics { role = Role.Tab; selected = page == destination }, CircleShape, selected = page == destination,
                                onClick = { savedPage = destination; alphabet = false }, opacity = 0f) {
                                Text(stringResource(destination.label), Modifier.align(Alignment.Center).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (contactPage) GlassSurface(Modifier.size(56.dp).semantics {
                        contentDescription = alphabetLabel
                    }, CircleShape, selected = alphabet, enabled = sections.isNotEmpty(), onClick = { alphabet = !alphabet }) {
                        Text(stringResource(R.string.contact_alphabet), Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
                    }
                    if (searchContacts) GlassIconButton(CarSymbol.Search, searchLabel, {
                        keyboard(CarKeyboardRequest(query, searchLabel, {}, {
                            query = it.trim()
                            alphabet = false
                            scope.launch { contactsList.scrollToItem(0) }
                        }))
                    }, enabled = contactsAccess, selected = query.isNotBlank(), size = 56.dp)
                }
            }
            if (searchContacts && query.isNotBlank() && current.isEmpty()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(query, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    GlassIconButton(CarSymbol.Close, stringResource(R.string.clear_search), { query = "" }, size = 48.dp, opacity = 0f)
                }
            }
            when {
                current.isNotEmpty() -> FullscreenCall(current, calls, Modifier.fillMaxWidth().weight(1f)) { tones = it }
                page == DialerPage.KEYPAD -> PhoneDialPad(number, { number = it }, { pending = DialTarget(number, number) }, Modifier.fillMaxWidth().weight(1f))
                historyPage -> when {
                    !historyAccess -> PhoneMessage(stringResource(R.string.call_permission_detail), Modifier.weight(1f))
                    history == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    history.isNullOrEmpty() -> PhoneMessage(stringResource(R.string.call_empty), Modifier.weight(1f))
                    else -> LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(history.orEmpty()) { entry ->
                            val name = entry.name ?: entry.number
                            DialRow(name, entry.number, entry.number, { pending = DialTarget(name, entry.number) },
                                favorite = entry.number in favorites, toggleFavorite = phone?.let { { it.favorite(entry.number) } })
                        }
                    }
                }
                !contactsAccess && otherFavorites.isEmpty() -> PhoneMessage(stringResource(R.string.contacts_permissions_needed), Modifier.weight(1f))
                book == null && contactsAccess -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                book?.isFailure == true && otherFavorites.isEmpty() -> PhoneMessage(stringResource(R.string.contacts_failed), Modifier.weight(1f))
                sections.isEmpty() && otherFavorites.isEmpty() -> PhoneMessage(
                    stringResource(when {
                        page == DialerPage.FAVORITES -> R.string.favorites_empty
                        searchContacts && query.isNotBlank() -> R.string.no_matching_contacts
                        else -> R.string.contacts_empty
                    }), Modifier.weight(1f))
                alphabet -> ContactAlphabet(book?.getOrNull()?.letters.orEmpty(), positions.keys, Modifier.fillMaxWidth().weight(1f)) { letter ->
                    alphabet = false
                    scope.launch { list.scrollToItem(positions.getValue(letter)) }
                }
                else -> LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(otherFavorites, key = { "favorite/$it" }) { number ->
                        DialRow(number, number, "", { pending = DialTarget(number, number) },
                            favorite = true, toggleFavorite = phone?.let { { it.favorite(number) } })
                    }
                    sections.forEach { section ->
                        item(key = "section/${section.letter}") {
                            Text(section.letter, Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary)
                        }
                        items(section.contacts, key = { it.id }) { contact ->
                            val detail = listOf(contact.label, contact.number).filter(String::isNotBlank).joinToString(" · ")
                            DialRow(contact.name, contact.number, detail, { pending = DialTarget(contact.name, contact.number) },
                                favorite = contact.number in favorites, toggleFavorite = phone?.takeUnless { contact.favorite }?.let { { it.favorite(contact.number) } })
                        }
                    }
                }
            }
        }
        error?.let { HostNotice(stringResource(it), calls::dismissError, Modifier.align(Alignment.BottomCenter).padding(8.dp).widthIn(max = 640.dp)) }
        if (toneCall != null && phone != null) CarOverlay({ tones = null }) {
            Surface(Modifier.padding(16.dp).widthIn(max = 440.dp).fillMaxWidth(), CarPanelShape, MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DialPad { phone.tone(toneCall, it) }
                    CarTextButton(stringResource(R.string.close_keyboard), { tones = null }, Modifier.fillMaxWidth(), size = 48.dp)
                }
            }
        }
        pending?.takeIf { current.isEmpty() }?.let { target ->
            CarOverlay({ pending = null }) {
                Surface(Modifier.padding(24.dp).widthIn(max = 520.dp).fillMaxWidth(), CarPanelShape, MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        Text(stringResource(R.string.confirm_call, target.name), style = MaterialTheme.typography.headlineSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (target.name != target.number) Text(target.number, style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CarTextButton(stringResource(R.string.cancel), { pending = null }, Modifier.weight(1f), size = 60.dp)
                            CarTextButton(stringResource(R.string.start_call), { pending = null; calls.dial(target.number) }, Modifier.weight(1f),
                                CarSymbol.Phone, selected = true, size = 60.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialRow(name: String, number: String, detail: String, dial: () -> Unit,
    favorite: Boolean, toggleFavorite: (() -> Unit)?) {
    val label = stringResource(R.string.call_number, if (name == number) number else "$name, $number")
    GlassSurface(Modifier.fillMaxWidth().semantics { contentDescription = label }, CarItemShape, onClick = dial) {
        Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (toggleFavorite != null) TextButton(onClick = toggleFavorite, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (favorite) R.string.call_unfavorite else R.string.call_favorite))
            }
            else CarGlyph(CarSymbol.Phone, Modifier.size(28.dp), MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun PhoneMessage(text: String, modifier: Modifier) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ContactAlphabet(letters: List<String>, available: Set<String>, modifier: Modifier, select: (String) -> Unit) {
    BoxWithConstraints(modifier) {
        val spacing = if (maxHeight < 320.dp) 4.dp else 8.dp
        val columns = ((maxWidth + spacing) / (56.dp + spacing)).toInt().coerceIn(4, 10)
        val rows = ((letters.size + columns - 1) / columns).coerceAtLeast(1)
        val height = ((maxHeight - spacing * (rows - 1)) / rows).coerceIn(56.dp, 88.dp)
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            items(letters, key = { it }) { letter ->
                GlassSurface(Modifier.height(height), CarItemShape, onClick = { select(letter) }, enabled = letter in available) {
                    Text(letter, Modifier.align(Alignment.Center), style = MaterialTheme.typography.headlineSmall)
                }
            }
        }
    }
}

@Composable
internal fun PhoneDialPad(number: String, change: (String) -> Unit, call: () -> Unit, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val wide = maxWidth >= 360.dp && maxWidth > maxHeight
        val bounds = Modifier.widthIn(max = 880.dp).heightIn(max = 520.dp).fillMaxSize()
        val spacing = 8.dp
        val digits: @Composable (Modifier) -> Unit = { bounds ->
            Column(bounds, verticalArrangement = Arrangement.spacedBy(spacing)) {
                listOf("123", "456", "789", "*0#").forEach { row ->
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        row.forEach { digit ->
                            GlassSurface(Modifier.weight(1f).fillMaxHeight(), CarItemShape,
                                onClick = { if (number.length < 100) change(number + digit) }) {
                                Text(digit.toString(), Modifier.align(Alignment.Center), style = MaterialTheme.typography.headlineMedium)
                            }
                        }
                    }
                }
            }
        }
        val controls: @Composable (Modifier) -> Unit = { bounds ->
            Column(bounds, verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(number.ifEmpty { stringResource(R.string.enter_number) }, Modifier.fillMaxWidth(), style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (number.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CarTextButton("+", { if (number.isEmpty()) change("+") }, Modifier.weight(1f), enabled = number.isEmpty(), size = 56.dp)
                    GlassIconButton(CarSymbol.Backspace, stringResource(R.string.keyboard_delete), { change(number.dropLast(1)) },
                        enabled = number.isNotEmpty(), size = 56.dp)
                }
                CarTextButton(stringResource(R.string.start_call), call, Modifier.fillMaxWidth(), CarSymbol.Phone,
                    selected = true, enabled = number.any { it.isDigit() || it == '*' || it == '#' }, size = 64.dp)
            }
        }
        if (wide) Row(bounds.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            digits(Modifier.weight(1.15f).fillMaxHeight())
            controls(Modifier.weight(1f).fillMaxHeight())
        } else Column(bounds, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(number.ifEmpty { stringResource(R.string.enter_number) }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                GlassIconButton(CarSymbol.Backspace, stringResource(R.string.keyboard_delete), { change(number.dropLast(1)) },
                    enabled = number.isNotEmpty(), size = 56.dp)
            }
            digits(Modifier.fillMaxWidth().weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CarTextButton("+", { if (number.isEmpty()) change("+") }, enabled = number.isEmpty(), size = 56.dp)
                CarTextButton(stringResource(R.string.start_call), call, Modifier.weight(1f), CarSymbol.Phone,
                    selected = true, enabled = number.any { it.isDigit() || it == '*' || it == '#' }, size = 56.dp)
            }
        }
    }
}
