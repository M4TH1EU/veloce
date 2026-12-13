package ch.broillet.veloce.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.HomeModel
import ch.broillet.veloce.R
import ch.broillet.veloce.projection.CarDisplaySettings
import ch.broillet.veloce.projection.ScreenFit
import ch.broillet.veloce.protocol.VideoPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.cert.X509Certificate
import java.text.DateFormat

@Composable
internal fun ProjectionIdentityDialog(model: HomeModel, dismiss: () -> Unit) {
    val state by model.connections.state.collectAsStateWithLifecycle()
    var p12 by rememberSaveable { mutableStateOf<Uri?>(null) }
    var certificate by rememberSaveable { mutableStateOf<Uri?>(null) }
    var upload by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    var source by remember { mutableStateOf(model.connections.identity.httpsSource.orEmpty()) }
    var password by remember { mutableStateOf("") }
    val working = state.active || state.preparing
    val active by produceState<X509Certificate?>(null, state.identityReady, state.preparing) {
        value = if (state.identityReady && !state.preparing) withContext(Dispatchers.IO) {
            runCatching { model.connections.identity.certificate() }.getOrNull()
        } else null
    }
    val chooseP12 = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { p12 = it; upload = true }
    }
    val chooseKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { key ->
        certificate?.let { cert -> if (key != null) model.importIdentity(cert, key) }
        certificate = null
    }
    val chooseCert = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { certificate = it; chooseKey.launch(arrayOf("*/*")) }
    }
    AlertDialog(onDismissRequest = { password = ""; dismiss() },
        title = { Text(stringResource(R.string.projection_identity)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (state.active) R.string.identity_disconnected else R.string.identity_detail))
                active?.let { cert ->
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(cert.subjectX500Principal.name, style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.identity_issuer, cert.issuerX500Principal.name))
                            Text(stringResource(R.string.identity_expiry, DateFormat.getDateInstance().format(cert.notAfter)))
                            val fingerprint = remember(cert) {
                                java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                                    .joinToString(":") { "%02X".format(it) }
                            }
                            Text(stringResource(R.string.identity_fingerprint, fingerprint), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (state.preparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.error && !state.active) Text(state.detail, color = MaterialTheme.colorScheme.error)
                when {
                    remove -> Text(stringResource(R.string.identity_remove_confirm))
                    upload -> {
                        if (p12 == null) OutlinedTextField(source, { source = it }, label = { Text(stringResource(R.string.identity_https_url)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true)
                        OutlinedTextField(password, { password = it }, visualTransformation = PasswordVisualTransformation(),
                            label = { Text(stringResource(R.string.identity_password)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true)
                    }
                    else -> {
                        FilledTonalButton(enabled = !working, onClick = { chooseP12.launch(arrayOf("*/*")) }) {
                            Text(stringResource(R.string.identity_choose_p12))
                        }
                        TextButton(enabled = !working, onClick = { chooseCert.launch(arrayOf("*/*")) }) {
                            Text(stringResource(R.string.identity_choose_pem))
                        }
                        TextButton(enabled = !working, onClick = {
                            p12 = null
                            source = model.connections.identity.httpsSource ?: source
                            upload = true
                        }) { Text(stringResource(if (model.connections.identity.httpsSource == null) R.string.identity_fetch else R.string.identity_refetch)) }
                        TextButton(enabled = !working, onClick = model::prepareIdentity) { Text(stringResource(R.string.identity_use_default)) }
                        if (state.identityReady) TextButton(enabled = !working, onClick = { remove = true }) {
                            Text(stringResource(R.string.identity_remove))
                        }
                    }
                }
            }
        }, confirmButton = {
            when {
                remove -> TextButton(enabled = !working, onClick = { model.removeIdentity(); remove = false }) {
                    Text(stringResource(R.string.identity_remove))
                }
                upload -> TextButton(enabled = !working && (p12 != null || source.startsWith("https://")), onClick = {
                    val input = password.toCharArray()
                    val file = p12
                    if (file != null) model.importIdentity(file, input) else model.importIdentity(source.trim(), input)
                    password = ""
                    upload = false
                }) { Text(stringResource(if (p12 == null) R.string.identity_fetch else R.string.apply)) }
                else -> TextButton(onClick = dismiss) { Text(stringResource(R.string.done)) }
            }
        }, dismissButton = {
            if (upload || remove) TextButton(onClick = { remove = false; upload = false; password = "" }) { Text(stringResource(R.string.cancel)) }
        })
}

@Composable
internal fun CarDisplayDialog(original: CarDisplaySettings, dismiss: () -> Unit, save: (CarDisplaySettings) -> Unit) {
    var quality by rememberSaveable { mutableStateOf(original.quality) }
    var fit by rememberSaveable { mutableStateOf(original.fit) }
    val values = listOf(original.density, original.mapDensity, original.visibleWidth, original.visibleHeight, original.touchWidth, original.touchHeight)
    val labels = listOf(R.string.density_dpi, R.string.map_density, R.string.width_pixels, R.string.height_pixels, R.string.touch_width, R.string.touch_height)
    val ranges = listOf(60..480, 60..480, 64..4096, 64..2160, 64..65535, 64..65535)
    val fields = rememberSaveable { mutableStateOf(ArrayList(values.map { if (it == 0) "" else it.toString() })) }
    val parsed = fields.value.map { if (it.isEmpty()) 0 else it.toIntOrNull() ?: -1 }
    val valid = parsed.indices.all { parsed[it] == 0 || parsed[it] in ranges[it] }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.display_overrides)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.display_reconnect))
                OptionMenu(stringResource(R.string.video_quality), VideoPreference.entries, quality, {
                    when (it) {
                        VideoPreference.AUTO -> R.string.automatic
                        VideoPreference.LOW_LOAD -> R.string.video_low_load
                        VideoPreference.SMALL -> R.string.video_small
                        VideoPreference.HD -> R.string.video_hd
                        VideoPreference.FULL_HD -> R.string.video_full_hd
                    }
                }, { quality = it })
                OptionMenu(stringResource(R.string.display_fit), ScreenFit.entries, fit, {
                    when (it) {
                        ScreenFit.AUTO -> R.string.automatic
                        ScreenFit.CROP -> R.string.display_crop
                        ScreenFit.SQUASH -> R.string.display_squash
                    }
                }, { fit = it })
                Text(stringResource(R.string.display_dimensions_detail), style = MaterialTheme.typography.bodySmall)
                labels.indices.forEach { index ->
                    if (fit != ScreenFit.AUTO || index !in 2..3) OutlinedTextField(fields.value[index], { input ->
                        fields.value = ArrayList(fields.value).apply { set(index, input.filter(Char::isDigit).take(5)) }
                    }, Modifier.fillMaxWidth(), label = { Text(stringResource(labels[index])) }, singleLine = true,
                        placeholder = { Text(stringResource(R.string.automatic)) },
                        isError = parsed[index] != 0 && parsed[index] !in ranges[index],
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
        }, confirmButton = {
            TextButton(enabled = valid, onClick = { save(CarDisplaySettings(quality, parsed[0], parsed[1], fit,
                parsed[2], parsed[3], parsed[4], parsed[5])) }) { Text(stringResource(R.string.apply)) }
        }, dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable
internal fun <T> OptionMenu(title: String, choices: List<T>, selected: T, label: (T) -> Int, select: (T) -> Unit, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    Box {
        SettingsRow(title, stringResource(label(selected)), onClick = { open = true }, enabled = enabled) {
            val rotation = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 90f else -90f
            CarGlyph(CarSymbol.ChevronRight, Modifier.size(20.dp).rotate(rotation),
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else .5f))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { value ->
                DropdownMenuItem(text = { Text(stringResource(label(value))) }, onClick = { open = false; select(value) },
                    trailingIcon = if (value == selected) ({ CarGlyph(CarSymbol.Check, Modifier.size(20.dp), MaterialTheme.colorScheme.primary) }) else null)
            }
        }
    }
}

@Composable
internal fun VehicleGpsSetting(model: HomeModel) {
    val settings = LocalAppSettings.current
    val context = LocalContext.current
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        model.settings.update { settings -> settings.copy(vehicleGps = it[Manifest.permission.ACCESS_FINE_LOCATION] == true) }
    }
    SettingsToggle(stringResource(R.string.vehicle_gps), stringResource(R.string.vehicle_gps_detail), settings.vehicleGps, { enabled ->
        if (enabled && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else model.settings.update { it.copy(vehicleGps = enabled) }
    })
}
