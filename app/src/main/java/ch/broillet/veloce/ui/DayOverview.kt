package ch.broillet.veloce.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.overview.CalendarEntry
import ch.broillet.veloce.overview.WeatherReading
import ch.broillet.veloce.overview.calendarToday
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

@Composable
internal fun DayOverview(app: VeloceApplication, modifier: Modifier) {
    val city by app.weather.city.collectAsStateWithLifecycle()
    val calendarEnabled = LocalAppSettings.current.showCalendar
    var day by remember { mutableStateOf(LocalDate.now()) }
    var reading by remember(city) { mutableStateOf<WeatherReading?>(null) }
    var error by remember(city) { mutableStateOf(false) }
    val events by produceState<List<CalendarEntry>?>(null, day, calendarEnabled) {
        if (!calendarEnabled) value = null
        else while (true) {
            value = calendarToday(app, day)
            delay(60_000)
        }
    }
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); day = LocalDate.now() }
    }
    LaunchedEffect(city) {
        val chosen = city ?: return@LaunchedEffect
        while (true) {
            try { reading = app.weather.current(chosen); error = false }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { reading = null; error = true }
            delay(if (error) 60_000 else 600_000)
        }
    }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)), style = MaterialTheme.typography.titleLarge)
        }
        item {
            GlassSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(city?.label ?: stringResource(R.string.weather), style = MaterialTheme.typography.titleLarge)
                    val current = reading
                    if (current != null) {
                        val (icon, condition) = when (current.code) {
                            0 -> (if (current.isDay) "☀" else "☾") to R.string.weather_clear
                            in 1..3 -> "☁" to R.string.weather_cloud
                            45, 48 -> "≋" to R.string.weather_fog
                            in 71..77, 85, 86 -> "❄" to R.string.weather_snow
                            in 95..99 -> "ϟ" to R.string.weather_storm
                            else -> "☂" to R.string.weather_rain
                        }
                        val animation = rememberInfiniteTransition(label = "Weather")
                        val drift by animation.animateFloat(0f, -3f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "Weather icon")
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(icon, Modifier.graphicsLayer { translationY = drift.dp.toPx() },
                                style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.weather_temperature, current.celsius, stringResource(condition)), style = MaterialTheme.typography.headlineSmall)
                        }
                        Text("Open-Meteo", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else Text(stringResource(when {
                        city == null -> R.string.weather_setup
                        error -> R.string.weather_unavailable
                        else -> R.string.weather_loading
                    }), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            Text(stringResource(R.string.calendar_today), style = MaterialTheme.typography.titleLarge)
            if (events.isNullOrEmpty()) Text(stringResource(if (events == null) R.string.calendar_setup else R.string.calendar_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(events.orEmpty()) { event ->
            GlassSurface(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val time = if (event.allDay) stringResource(R.string.calendar_all_day)
                        else android.text.format.DateFormat.getTimeFormat(app).format(Date(event.at))
                    Text(time, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(event.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
