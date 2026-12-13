package ch.broillet.veloce.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.settings.ThemeMode
import ch.broillet.veloce.apps.CarApp
import ch.broillet.veloce.hosting.PlaceSlot
import ch.broillet.veloce.hosting.SavedPlace
import ch.broillet.veloce.hosting.label
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.content.Context
import android.content.Intent

@Composable
internal fun CarTools(tool: CarTool, navigation: CarNavigation, app: VeloceApplication, modifier: Modifier,
    maps: List<CarApp>, go: (CarApp, SavedPlace) -> Unit) {
    when (tool) {
        CarTool.PLACES -> SavedPlacesPage(app, maps, go, modifier)
        CarTool.TODAY -> DayOverview(app, modifier)
        CarTool.ALL_APPS -> if (navigation.localHome) AndroidAppDrawer(modifier)
        CarTool.VEHICLE -> VehicleDashboard(navigation, modifier)
        CarTool.SETTINGS -> LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                GlassSurface {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.car_theme), style = MaterialTheme.typography.titleLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val current = LocalAppSettings.current.carTheme
                            ThemeMode.entries.forEach { mode ->
                                FilterChip(selected = mode == current, onClick = { app.settings.update { it.copy(carTheme = mode) } },
                                    label = { Text(stringResource(mode.carLabel())) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                }
            }
            item {
                GlassSurface {
                    SettingsToggle(stringResource(R.string.notification_banners), stringResource(R.string.notification_banners_detail),
                        LocalAppSettings.current.notificationBanners, { checked -> app.settings.update { it.copy(notificationBanners = checked) } },
                        modifier = Modifier.heightIn(min = 80.dp))
                }
            }
        }
    }
}

internal fun openAndroidApp(context: Context, pkg: String): Boolean = runCatching {
    val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
}.getOrDefault(false)

@Composable
private fun AndroidAppDrawer(modifier: Modifier) {
    val context = LocalContext.current
    val packages by produceState(emptyList(), context) {
        value = withContext(Dispatchers.IO) { ch.broillet.veloce.apps.CarApps(context).installedPackages() }
    }
    var failed by remember { mutableStateOf(false) }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (failed) item { Text(stringResource(R.string.app_launch_failed), color = MaterialTheme.colorScheme.error) }
        items(packages, key = { it.first }) { (pkg, label) ->
            GlassSurface(Modifier.fillMaxWidth(), onClick = { failed = !openAndroidApp(context, pkg) }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PackageIcon(pkg, Modifier.size(42.dp))
                    Text(label, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

@Composable
private fun SavedPlacesPage(app: VeloceApplication, maps: List<CarApp>, go: (CarApp, SavedPlace) -> Unit, modifier: Modifier) {
    val places by app.places.state.collectAsStateWithLifecycle()
    var destination by remember { mutableStateOf<SavedPlace?>(null) }
    var remove by remember { mutableStateOf<SavedPlace?>(null) }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (places.isEmpty()) item { Text(stringResource(R.string.saved_places_empty), Modifier.padding(12.dp)) }
        items(places.sortedBy { it.slot }, key = { it.id }) { place ->
            val title = if (place.slot == PlaceSlot.CUSTOM) place.label.ifBlank { stringResource(R.string.place_custom) }
                else stringResource(place.slot.label())
            GlassSurface(Modifier.fillMaxWidth(), onClick = { destination = place }) {
                SettingsRow(title, place.label.takeIf { it != title && it.isNotBlank() }, CarSymbol.Navigation, minHeight = 80.dp, trailing = {
                    GlassIconButton(CarSymbol.Close, stringResource(R.string.remove_place), { remove = place }, opacity = 0f)
                })
            }
        }
    }
    destination?.let { place ->
        CarOverlay({ destination = null }) {
            Surface(Modifier.padding(20.dp).widthIn(max = 460.dp).fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)) {
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(12.dp)) {
                    item { Text(stringResource(if (maps.isEmpty()) R.string.no_navigation_apps else R.string.choose_place_app), Modifier.padding(12.dp)) }
                    items(maps, key = { it.component.flattenToString() }) { map ->
                        SettingsRow(map.label, onClick = { destination = null; go(map, place) }, minHeight = 80.dp)
                    }
                }
            }
        }
    }
    remove?.let { place ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text(stringResource(R.string.remove_place)) },
            confirmButton = { TextButton(onClick = { app.places.remove(place.id); remove = null }) { Text(stringResource(R.string.remove_place)) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

internal fun ThemeMode.carLabel() = when (this) {
    ThemeMode.SYSTEM -> R.string.follow_car
    ThemeMode.DARK -> R.string.theme_dark
    ThemeMode.LIGHT -> R.string.theme_light
}

@Composable
private fun VehicleDashboard(navigation: CarNavigation, modifier: Modifier) {
    val data by navigation.vehicle.collectAsStateWithLifecycle()
    val model by navigation.carModel.collectAsStateWithLifecycle()
    val unavailable = stringResource(R.string.vehicle_unavailable)
    val gpsEnabled = LocalAppSettings.current.vehicleGps
    val gps = data.location?.takeIf { gpsEnabled }
    var clock by remember { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(Unit) {
        while (true) { delay(1_000); clock = System.nanoTime() }
    }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val name = model.filter(String::isNotBlank).joinToString(" ")
                if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(when {
                    !navigation.realCar -> R.string.vehicle_preview
                    data.supported.isEmpty() -> R.string.vehicle_no_sensors
                    else -> R.string.vehicle_source
                }), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                VehicleReading(R.string.vehicle_speed, data.liveSpeed(maxOf(clock, data.speedUpdatedAtNanos))?.let {
                    stringResource(R.string.speed_kmh, (it * 3.6f).roundToInt())
                } ?: unavailable, Modifier.weight(1f))
                VehicleReading(R.string.vehicle_compass, data.bearingDegrees?.let {
                    stringResource(R.string.compass_degrees, it.roundToInt() % 360)
                } ?: unavailable, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                VehicleReading(if (data.batteryOnly) R.string.vehicle_battery else R.string.vehicle_fuel,
                    data.fuelPercent?.let { stringResource(R.string.percent_value, it) } ?: unavailable,
                    Modifier.weight(1f), if (data.lowFuel == true) stringResource(R.string.vehicle_low_fuel) else null)
                VehicleReading(R.string.vehicle_range, data.rangeMeters?.let { stringResource(R.string.range_km, it / 1_000) }
                    ?: unavailable, Modifier.weight(1f))
            }
        }
        if (navigation.realCar && gpsEnabled) item {
            VehicleReading(R.string.vehicle_gps, gps?.let { stringResource(R.string.vehicle_coordinates, it.latitude, it.longitude) }
                ?: unavailable, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun VehicleReading(label: Int, value: String, modifier: Modifier, detail: String? = null) {
    GlassSurface(modifier) {
        Column(Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(value, style = MaterialTheme.typography.titleLarge)
            if (detail != null) Text(detail, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}
