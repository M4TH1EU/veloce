package ch.broillet.veloce.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.HomeModel
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.overview.Weather
import ch.broillet.veloce.overview.WeatherCity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun OverviewSettings(model: HomeModel) {
    val context = LocalContext.current
    val app = context.applicationContext as VeloceApplication
    val city by app.weather.city.collectAsStateWithLifecycle()
    val settings = LocalAppSettings.current
    var weather by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        model.settings.update { it.copy(showCalendar = allowed) }
    }
    PhonePanel {
        SettingsRow(stringResource(R.string.weather), city?.label ?: stringResource(R.string.weather_choose_city), CarSymbol.Info,
            onClick = { weather = true })
        PanelDivider()
        SettingsToggle(stringResource(R.string.calendar_today), stringResource(R.string.calendar_detail), settings.showCalendar, { enabled ->
            if (enabled && context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.READ_CALENDAR)
            } else model.settings.update { it.copy(showCalendar = enabled) }
        })
    }
    if (weather) CityPicker(app.weather) { weather = false }
}

@Composable
private fun CityPicker(weather: Weather, dismiss: () -> Unit) {
    val selected by weather.city.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var cities by remember { mutableStateOf<List<WeatherCity>?>(null) }
    var progress by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.weather_choose_city)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.weather_city_privacy), color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(query, { query = it.take(80) }, singleLine = true, label = { Text(stringResource(R.string.weather_city_name)) })
            TextButton(enabled = query.trim().length >= 2 && !progress, onClick = {
                scope.launch {
                    progress = true
                    failed = false
                    try { cities = weather.search(query) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { cities = null; failed = true }
                    finally { progress = false }
                }
            }) { Text(stringResource(R.string.search)) }
            if (progress) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) Text(stringResource(R.string.weather_unavailable), color = MaterialTheme.colorScheme.error)
            if (cities?.isEmpty() == true) Text(stringResource(R.string.weather_no_cities))
            LazyColumn(Modifier.heightIn(max = 230.dp)) {
                items(cities.orEmpty()) { city ->
                    SettingsRow(city.name, city.area, onClick = { weather.setCity(city); dismiss() })
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.done)) } }, dismissButton = {
        if (selected != null) TextButton(onClick = { weather.setCity(null); dismiss() }) { Text(stringResource(R.string.weather_remove_city)) }
    })
}

@Composable
internal fun LocalHelpDialog(openBluetooth: () -> Unit, openMedia: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.setup_help)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.help_usb), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.help_wireless), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = openBluetooth) { Text(stringResource(R.string.bluetooth_settings)) }
            Text(stringResource(R.string.help_media), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = openMedia) { Text(stringResource(R.string.notification_access)) }
            Text(stringResource(R.string.recommended_apps), style = MaterialTheme.typography.titleMedium)
            SettingsRow("OsmAnd", stringResource(R.string.recommended_osmand), onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://osmand.net/"))) }
            })
            SettingsRow("AntennaPod", stringResource(R.string.recommended_antennapod), onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://antennapod.org/"))) }
            })
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.done)) } })
}
