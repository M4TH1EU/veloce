package ch.broillet.veloce.overview

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import ch.broillet.veloce.io.readAtMost

internal data class WeatherCity(val name: String, val area: String, val latitude: Double, val longitude: Double) {
    val label = listOf(name, area).filter(String::isNotBlank).joinToString(", ")
}
internal data class WeatherReading(val celsius: Int, val code: Int, val isDay: Boolean)

internal class Weather(context: Context) {
    private val storage = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val selected = MutableStateFlow(storage.getString("city", null)?.let { city ->
        WeatherCity(city, storage.getString("area", "").orEmpty(), storage.getFloat("lat", 0f).toDouble(), storage.getFloat("lon", 0f).toDouble())
    })
    val city = selected.asStateFlow()
    private val lock = Mutex()
    private var cached: Triple<WeatherCity, Long, WeatherReading>? = null

    fun setCity(value: WeatherCity?) {
        storage.edit {
            clear()
            if (value != null) {
                putString("city", value.name); putString("area", value.area)
                putFloat("lat", value.latitude.toFloat()); putFloat("lon", value.longitude.toFloat())
            }
        }
        selected.value = value
    }

    suspend fun search(query: String): List<WeatherCity> = withContext(Dispatchers.IO) {
        if (query.trim().length < 2) return@withContext emptyList()
        val url = "https://geocoding-api.open-meteo.com/v1/search?count=8&name=${Uri.encode(query.trim().take(80))}"
        val results = request(url).optJSONArray("results") ?: return@withContext emptyList()
        (0 until minOf(results.length(), 8)).mapNotNull { index ->
            val item = results.optJSONObject(index) ?: return@mapNotNull null
            val lat = item.optDouble("latitude")
            val lon = item.optDouble("longitude")
            val name = item.optString("name").take(100)
            if (name.isBlank() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            val area = listOf(item.optString("admin1"), item.optString("country")).filter(String::isNotBlank).distinct().joinToString(", ")
            WeatherCity(name, area.take(100), lat, lon)
        }
    }

    suspend fun current(city: WeatherCity): WeatherReading = lock.withLock {
        val now = System.currentTimeMillis()
        cached?.takeIf { it.first == city && now - it.second in 0..600_000 }?.let { return@withLock it.third }
        val reading = withContext(Dispatchers.IO) {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=${city.latitude}&longitude=${city.longitude}" +
                "&current=temperature_2m,weather_code,is_day"
            val current = request(url).getJSONObject("current")
            WeatherReading(current.getDouble("temperature_2m").let { kotlin.math.round(it).toInt() },
                current.getInt("weather_code"), current.getInt("is_day") == 1)
        }
        cached = Triple(city, now, reading)
        reading
    }

    private fun request(url: String): JSONObject {
        val connection = (URL(url).openConnection() as HttpsURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 8_000; instanceFollowRedirects = false
        }
        return try {
            check(connection.responseCode == 200) { "Weather provider unavailable" }
            val data = connection.inputStream.use { it.readAtMost(65_537) }
            check(data.size <= 65_536) { "Weather response exceeded size limit" }
            JSONObject(data.toString(Charsets.UTF_8))
        } finally { connection.disconnect() }
    }
}
