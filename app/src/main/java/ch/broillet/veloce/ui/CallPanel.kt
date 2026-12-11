package ch.broillet.veloce.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.calls.CallView
import ch.broillet.veloce.calls.DialEntry
import ch.broillet.veloce.calls.PhoneCalls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class DialPage(val label: Int) {
    KEYPAD(R.string.call_keypad), FAVORITES(R.string.call_favorites), CONTACTS(R.string.call_contacts),
    RECENTS(R.string.call_recents), MISSED(R.string.call_missed)
}

@Composable
internal fun CallPanel(calls: PhoneCalls, modifier: Modifier, phone: Boolean = false, initialNumber: String = "") {
    val active by calls.active.collectAsStateWithLifecycle()
    val favorites by calls.favorites.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(DialPage.KEYPAD) }
    var number by rememberSaveable(initialNumber) { mutableStateOf(initialNumber) }
    var query by rememberSaveable { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var permissionRevision by remember { mutableIntStateOf(0) }
    val permissionRequest: ((String) -> Unit)? = if (phone) {
        val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionRevision++ }
        val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permissionRevision++ }
        if (!calls.hasRole && active.isEmpty()) {
            Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                PhoneHeader(stringResource(R.string.calls), stringResource(R.string.call_role_detail))
                Button(onClick = { role.launch(calls.roleIntent()) }, enabled = calls.canRequestRole) { Text(stringResource(R.string.call_enable)) }
            }
            return
        }
        { permission -> request.launch(if (permission == Manifest.permission.CALL_PHONE)
            arrayOf(permission, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(permission)) }
    } else null
    if (!phone && !calls.hasRole && active.isEmpty()) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.call_setup_phone), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.call_role_detail), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val current = active.firstOrNull()
    if (phone && current != null) {
        var keypad by remember(current.id) { mutableStateOf(false) }
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PhoneHeader(stringResource(R.string.calls), "")
            active.forEach { ActiveCallCard(it, calls, Modifier.fillMaxWidth()) }
            if (!current.ringing) TextButton(onClick = { keypad = !keypad }) { Text(stringResource(R.string.call_keypad)) }
            if (keypad) DialPad({ digit -> calls.tone(current.id, digit) })
        }
        return
    }
    val contacts = page == DialPage.CONTACTS
    val entries by produceState(emptyList(), page, permissionRevision, query, favorites) {
        value = withContext(Dispatchers.IO) {
            when (page) {
                DialPage.KEYPAD -> emptyList()
                DialPage.FAVORITES -> favorites.sorted().map { DialEntry(it, null) }
                DialPage.MISSED -> calls.entries(false).filter(DialEntry::missed)
                else -> calls.entries(contacts, query)
            }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (phone) {
            val revision = permissionRevision
            PhoneHeader(stringResource(R.string.calls), stringResource(R.string.call_role_enabled))
            if (remember(revision) { !calls.allowed(Manifest.permission.POST_NOTIFICATIONS) || !calls.allowed(Manifest.permission.CALL_PHONE) }) {
                TextButton(onClick = { permissionRequest?.invoke(Manifest.permission.CALL_PHONE) }) { Text(stringResource(R.string.call_permissions)) }
            }
        }
        if (current != null) ActiveCallCard(current, calls, Modifier.fillMaxWidth())
        SecondaryScrollableTabRow(selectedTabIndex = page.ordinal, edgePadding = 0.dp, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            DialPage.entries.forEach { value ->
                Tab(selected = page == value, onClick = { page = value }, text = { Text(stringResource(value.label), maxLines = 1) })
            }
        }
        if (failed) Text(stringResource(R.string.call_failed), color = MaterialTheme.colorScheme.error)
        if (page == DialPage.KEYPAD) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current == null) Row(Modifier.fillMaxWidth().widthIn(max = 440.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(number, Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    GlassIconButton(CarSymbol.Backspace, stringResource(R.string.keyboard_delete), { number = number.dropLast(1) }, enabled = number.isNotEmpty())
                }
                DialPad { digit -> if (current != null) calls.tone(current.id, digit) else number = (number + digit).take(64) }
                if (current == null) Button(onClick = {
                    if (!calls.dial(number)) {
                        failed = true
                        if (!calls.allowed(Manifest.permission.CALL_PHONE)) permissionRequest?.invoke(Manifest.permission.CALL_PHONE)
                    }
                }, enabled = number.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.call_dial)) }
            }
        } else {
            val permission = when (page) {
                DialPage.CONTACTS -> Manifest.permission.READ_CONTACTS
                DialPage.RECENTS, DialPage.MISSED -> Manifest.permission.READ_CALL_LOG
                else -> null
            }
            if (permission != null && !calls.allowed(permission)) {
                Text(stringResource(R.string.call_permission_detail))
                if (permissionRequest != null) FilledTonalButton(onClick = { permissionRequest(permission) }) { Text(stringResource(R.string.enable_access)) }
            } else {
                if (contacts) {
                    if (phone) OutlinedTextField(query, { query = it.take(200) }, singleLine = true, label = { Text(stringResource(R.string.search)) })
                    else CarSearchField(query, { query = it.take(200) }, stringResource(R.string.search), { query = it.take(200) }, Modifier.fillMaxWidth())
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (entries.isEmpty()) item { Text(stringResource(R.string.call_empty), Modifier.padding(12.dp)) }
                    items(entries) { entry ->
                        GlassSurface(Modifier.fillMaxWidth(), onClick = { number = entry.number; page = DialPage.KEYPAD }) {
                            Row(Modifier.heightIn(min = 60.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(entry.name ?: entry.number, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = { calls.favorite(entry.number) }) {
                                    Text(stringResource(if (entry.number in favorites) R.string.call_unfavorite else R.string.call_favorite))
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
private fun DialPad(digit: (Char) -> Unit) {
    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("123", "456", "789", "*0#").forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { key ->
                    FilledTonalButton(onClick = { digit(key) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(key.toString(), style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ActiveCallCard(call: CallView, calls: PhoneCalls, modifier: Modifier) {
    val muted by calls.muted.collectAsStateWithLifecycle()
    val bluetooth by calls.bluetooth.collectAsStateWithLifecycle()
    val hasBluetooth by calls.hasBluetooth.collectAsStateWithLifecycle()
    GlassSurface(modifier, opacity = 1f, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (call.ringing) R.string.incoming_call else R.string.call_in_progress),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(call.name ?: call.number ?: stringResource(R.string.unknown_caller), style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (call.ringing) Button(onClick = { calls.answer(call.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.call_answer))
                }
                if (!call.ringing && call.canMute) FilledTonalButton(onClick = calls::toggleMute, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (muted) R.string.call_unmute else R.string.call_mute))
                }
                if (!call.ringing && hasBluetooth) FilledTonalButton(onClick = calls::toggleBluetooth, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (bluetooth) R.string.call_handset else R.string.call_bluetooth))
                }
                Button(onClick = { calls.end(call.id) }, modifier = Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                    Text(stringResource(if (call.ringing) R.string.call_decline else R.string.call_end))
                }
            }
        }
    }
}
