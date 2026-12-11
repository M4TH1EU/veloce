package ch.broillet.veloce.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import ch.broillet.veloce.calls.loadCallContacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class DialerPage { CONTACTS, FAVORITES, KEYPAD }
private data class DialTarget(val name: String, val number: String)

@Composable
internal fun CarPhoneContent(calls: CarCalls, navigation: CarNavigation, modifier: Modifier) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val current by calls.calls.collectAsStateWithLifecycle()
    val error by calls.error.collectAsStateWithLifecycle()
    val contactsAccess by calls.contactsAccess.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(DialerPage.CONTACTS) }
    var number by rememberSaveable { mutableStateOf("") }
    var alphabet by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DialTarget?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val contactsList = rememberLazyListState()
    val favoritesList = rememberLazyListState()
    val list = if (page == DialerPage.FAVORITES) favoritesList else contactsList
    val scope = rememberCoroutineScope()
    val alphabetLabel = stringResource(R.string.pick_contact_letter)
    SideEffect {
        navigation.phoneBack = when {
            pending != null -> ({ pending = null })
            alphabet -> ({ alphabet = false })
            else -> null
        }
    }
    DisposableEffect(navigation) { onDispose { navigation.phoneBack = null } }
    LaunchedEffect(current.isNotEmpty()) { if (current.isNotEmpty()) { pending = null; alphabet = false } }
    DisposableEffect(context, contactsAccess) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        if (contactsAccess) context.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
        onDispose { if (contactsAccess) context.contentResolver.unregisterContentObserver(observer) }
    }
    val book by produceState<Result<ContactBook>?>(null, contactsAccess, revision, locale) {
        value = null
        if (contactsAccess) value = try { Result.success(loadCallContacts(context, locale)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: RuntimeException) { Result.failure(failure) }
    }
    val sections = remember(book, page) {
        book?.getOrNull()?.sections.orEmpty().mapNotNull { section ->
            val contacts = if (page == DialerPage.FAVORITES) section.contacts.filter { it.favorite } else section.contacts
            contacts.takeIf { it.isNotEmpty() }?.let { ContactSection(section.letter, it) }
        }
    }
    val positions = remember(sections) { buildMap {
        var offset = 0
        sections.forEach { section -> put(section.letter, offset); offset += section.contacts.size + 1 }
    } }
    Box(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassIconButton(CarSymbol.Back, stringResource(R.string.back), { navigation.back {} }, size = 56.dp)
                if (current.isNotEmpty()) {
                    Text(stringResource(R.string.phone), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    GlassIconButton(CarSymbol.Minimize, stringResource(R.string.minimize_call), { navigation.back {} }, size = 56.dp)
                } else {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        DialerPage.entries.forEach { destination ->
                            GlassSurface(Modifier.weight(1f).fillMaxHeight().semantics { role = Role.Tab; selected = page == destination }, CircleShape, selected = page == destination,
                                onClick = { page = destination; alphabet = false }, opacity = 0f) {
                                Text(stringResource(when (destination) {
                                    DialerPage.CONTACTS -> R.string.contacts
                                    DialerPage.FAVORITES -> R.string.favorites
                                    DialerPage.KEYPAD -> R.string.keypad
                                }), Modifier.align(Alignment.Center).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (page != DialerPage.KEYPAD) GlassSurface(Modifier.size(56.dp).semantics {
                        contentDescription = alphabetLabel
                    }, CircleShape, selected = alphabet, enabled = sections.isNotEmpty(), onClick = { alphabet = !alphabet }) {
                        Text(stringResource(R.string.contact_alphabet), Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            when {
                current.isNotEmpty() -> FullscreenCall(current, calls, Modifier.fillMaxWidth().weight(1f))
                page == DialerPage.KEYPAD -> PhoneDialPad(number, { number = it }, { pending = DialTarget(number, number) }, Modifier.fillMaxWidth().weight(1f))
                !contactsAccess -> PhoneMessage(stringResource(R.string.contacts_permissions_needed), Modifier.weight(1f))
                book == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                book?.isFailure == true -> PhoneMessage(stringResource(R.string.contacts_failed), Modifier.weight(1f))
                sections.isEmpty() -> PhoneMessage(stringResource(if (page == DialerPage.FAVORITES) R.string.favorites_empty else R.string.contacts_empty), Modifier.weight(1f))
                alphabet -> ContactAlphabet(book?.getOrNull()?.letters.orEmpty(), positions.keys, Modifier.fillMaxWidth().weight(1f)) { letter ->
                    alphabet = false
                    scope.launch { list.scrollToItem(positions.getValue(letter)) }
                }
                else -> LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sections.forEach { section ->
                        item(key = "section/${section.letter}") {
                            Text(section.letter, Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary)
                        }
                        items(section.contacts, key = { it.id }) { contact ->
                            val label = stringResource(R.string.call_number, "${contact.name}, ${contact.number}")
                            GlassSurface(Modifier.fillMaxWidth().semantics { contentDescription = label }, CarItemShape,
                                onClick = { pending = DialTarget(contact.name, contact.number) }) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text(contact.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${contact.label} · ${contact.number}", style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    CarGlyph(CarSymbol.Phone, Modifier.size(28.dp), MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
        error?.let { HostNotice(stringResource(it), calls::dismissError, Modifier.align(Alignment.BottomCenter).padding(8.dp).widthIn(max = 640.dp)) }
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
