package ch.broillet.veloce.settings

import android.content.Context
import android.text.format.DateFormat
import androidx.core.content.edit
import ch.broillet.veloce.projection.CarDisplaySettings
import ch.broillet.veloce.projection.ScreenFit
import ch.broillet.veloce.protocol.VideoPreference
import ch.broillet.veloce.notifications.NoticeKind
import ch.broillet.veloce.apps.AppKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, DARK, LIGHT }
enum class AppPalette { GRAPHITE, DYNAMIC, SAGE, OCEAN, EMBER }
enum class SidePlayerSize(val fraction: Float) { COMPACT(.27f), BALANCED(.32f), WIDE(.42f) }
enum class ClockFormat {
    SYSTEM, TWELVE_HOUR, TWENTY_FOUR_HOUR;

    fun is24Hour(context: Context): Boolean = when (this) {
        SYSTEM -> DateFormat.is24HourFormat(context)
        TWELVE_HOUR -> false
        TWENTY_FOUR_HOUR -> true
    }
}

data class AppSettings(
    val setupComplete: Boolean = false,
    val theme: ThemeMode = ThemeMode.DARK,
    val palette: AppPalette = AppPalette.GRAPHITE,
    val clockFormat: ClockFormat = ClockFormat.SYSTEM,
    val notificationBanners: Boolean = true,
    val artworkBackground: Boolean = true,
    val hiddenAppPackages: Set<String> = emptySet(),
    val carDisplay: CarDisplaySettings = CarDisplaySettings(),
    val carTheme: ThemeMode = ThemeMode.SYSTEM,
    val vehicleGps: Boolean = false,
    val autoplay: Boolean = false,
    val phoneNavigation: Boolean = false,
    val noticeKinds: Set<NoticeKind> = NoticeKind.entries.toSet(),
    val launcherOrder: List<String> = emptyList(),
    val manualApps: Map<String, AppKind> = emptyMap(),
    val iconAccents: Map<String, AppPalette> = emptyMap(),
    val mapRotary: Boolean = false,
    val placeTiles: Boolean = false,
    val showCalendar: Boolean = false,
    val clusterMaps: Boolean = false,
    val sidePlayerSize: SidePlayerSize = SidePlayerSize.BALANCED,
    val sidePlayerLeft: Boolean = false,
    val turnEdge: Boolean = false,
) {
    fun isAppVisible(packageName: String): Boolean = packageName !in hiddenAppPackages
}

class SettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private inline fun <reified T : Enum<T>> read(key: String, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == preferences.getString(key, null) } ?: fallback

    private val mutable = MutableStateFlow(AppSettings(
        setupComplete = preferences.getBoolean("setup_complete", false),
        theme = read("theme", ThemeMode.DARK),
        palette = read("palette", AppPalette.GRAPHITE),
        clockFormat = read("clock_format", ClockFormat.SYSTEM),
        notificationBanners = preferences.getBoolean("notification_banners", true),
        artworkBackground = preferences.getBoolean("artwork_background", true),
        hiddenAppPackages = preferences.getStringSet("hidden_apps", emptySet()).orEmpty().toSet(),
        carDisplay = CarDisplaySettings(
            quality = read("video_quality", VideoPreference.AUTO),
            density = preferences.getInt("car_density", 0),
            mapDensity = preferences.getInt("map_density", 0),
            fit = read("car_fit", ScreenFit.AUTO),
            visibleWidth = preferences.getInt("car_width", 0),
            visibleHeight = preferences.getInt("car_height", 0),
            touchWidth = preferences.getInt("touch_width", 0),
            touchHeight = preferences.getInt("touch_height", 0),
        ),
        carTheme = read("car_theme", ThemeMode.SYSTEM),
        vehicleGps = preferences.getBoolean("vehicle_gps", false),
        autoplay = preferences.getBoolean("autoplay", preferences.getBoolean("auto_play", false)),
        phoneNavigation = preferences.getBoolean("phone_navigation", false),
        noticeKinds = preferences.getStringSet("notice_kinds", null)?.let { names ->
            NoticeKind.entries.filterTo(mutableSetOf()) { it.name in names }
        } ?: NoticeKind.entries.toSet(),
        launcherOrder = preferences.getString("app_order", null)?.split(',')?.filter(String::isNotBlank).orEmpty(),
        manualApps = readMap("manual_apps"),
        iconAccents = readMap("app_accents"),
        mapRotary = preferences.getBoolean("map_rotary", false),
        placeTiles = preferences.getBoolean("place_tiles", false),
        showCalendar = preferences.getBoolean("show_calendar", false),
        clusterMaps = preferences.getBoolean("cluster_maps", false),
        sidePlayerSize = read("side_player_size", SidePlayerSize.BALANCED),
        sidePlayerLeft = preferences.getBoolean("side_player_left", false),
        turnEdge = preferences.getBoolean("turn_edge", false),
    ))
    val state = mutable.asStateFlow()

    @Synchronized fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(mutable.value)
        preferences.edit {
            putBoolean("setup_complete", next.setupComplete)
            putString("theme", next.theme.name)
            putString("palette", next.palette.name)
            putString("clock_format", next.clockFormat.name)
            putBoolean("notification_banners", next.notificationBanners)
            putBoolean("artwork_background", next.artworkBackground)
            putStringSet("hidden_apps", next.hiddenAppPackages)
            putString("video_quality", next.carDisplay.quality.name)
            putInt("car_density", next.carDisplay.density)
            putInt("map_density", next.carDisplay.mapDensity)
            putString("car_fit", next.carDisplay.fit.name)
            putInt("car_width", next.carDisplay.visibleWidth)
            putInt("car_height", next.carDisplay.visibleHeight)
            putInt("touch_width", next.carDisplay.touchWidth)
            putInt("touch_height", next.carDisplay.touchHeight)
            putString("car_theme", next.carTheme.name)
            putBoolean("vehicle_gps", next.vehicleGps)
            putBoolean("autoplay", next.autoplay)
            putBoolean("phone_navigation", next.phoneNavigation)
            putStringSet("notice_kinds", next.noticeKinds.mapTo(mutableSetOf()) { it.name })
            putString("app_order", next.launcherOrder.joinToString(","))
            putStringSet("manual_apps", next.manualApps.mapTo(mutableSetOf()) { (pkg, kind) -> "$pkg:${kind.name}" })
            putStringSet("app_accents", next.iconAccents.mapTo(mutableSetOf()) { (pkg, accent) -> "$pkg:${accent.name}" })
            putBoolean("map_rotary", next.mapRotary)
            putBoolean("place_tiles", next.placeTiles)
            putBoolean("show_calendar", next.showCalendar)
            putBoolean("cluster_maps", next.clusterMaps)
            putString("side_player_size", next.sidePlayerSize.name)
            putBoolean("side_player_left", next.sidePlayerLeft)
            putBoolean("turn_edge", next.turnEdge)
        }
        mutable.value = next
    }

    fun setAppVisible(packageName: String, visible: Boolean) = update {
        it.copy(hiddenAppPackages = if (visible) it.hiddenAppPackages - packageName else it.hiddenAppPackages + packageName)
    }

    private inline fun <reified T : Enum<T>> readMap(key: String): Map<String, T> =
        preferences.getStringSet(key, emptySet()).orEmpty().mapNotNull { entry ->
            enumValues<T>().firstOrNull { it.name == entry.substringAfter(':') }?.let { entry.substringBefore(':') to it }
        }.toMap()
}
