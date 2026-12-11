package ch.broillet.veloce.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ch.broillet.veloce.settings.AppSettings

enum class AppKind { MAP, AUDIO, TEMPLATED_MEDIA, OTHER, MESSAGING }

data class CarApp(
    val component: ComponentName,
    val label: String,
    val kind: AppKind,
    val sessionOnly: Boolean = false,
    val cluster: Boolean = false,
)

fun List<CarApp>.visibleInCar(settings: AppSettings): List<CarApp> {
    val order = settings.launcherOrder.withIndex().associate { it.value to it.index }
    return filter { settings.isAppVisible(it.component.packageName) }
        .sortedBy { order[it.component.packageName] ?: Int.MAX_VALUE }
}

@Suppress("DEPRECATION")
class CarApps(context: Context) {
    private val packages = context.packageManager

    fun installedPackages(): List<Pair<String, String>> = packages.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName to it.loadLabel(packages).toString() }.distinctBy { it.first }.sortedBy { it.second.lowercase() }

    suspend fun discover(activeSessions: Set<String> = emptySet(), manualApps: Map<String, AppKind> = emptyMap()): List<CarApp> = withContext(Dispatchers.IO) {
        val templates = services("androidx.car.app.CarAppService")
        val maps = services("androidx.car.app.CarAppService", "androidx.car.app.category.NAVIGATION")
            .mapTo(mutableSetOf()) { it.serviceInfo.packageName to it.serviceInfo.name }
        val cluster = services("androidx.car.app.CarAppService", "androidx.car.app.category.FEATURE_CLUSTER")
            .mapTo(mutableSetOf()) { it.serviceInfo.packageName to it.serviceInfo.name }
        val templatedMedia = services("androidx.car.app.CarAppService", "androidx.car.app.category.MEDIA")
            .mapTo(mutableSetOf()) { it.serviceInfo.packageName to it.serviceInfo.name }
        val audio = services("android.media.browse.MediaBrowserService") +
            services("androidx.media3.session.MediaLibraryService")

        val services = (templates.map { result ->
            val service = result.serviceInfo
            val id = service.packageName to service.name
            val kind = when (id) {
                in maps -> AppKind.MAP
                in templatedMedia -> AppKind.TEMPLATED_MEDIA
                else -> AppKind.OTHER
            }
            CarApp(ComponentName(service.packageName, service.name), result.loadLabel(packages).toString(), kind,
                cluster = kind == AppKind.MAP && id in cluster)
        } + audio.map { result ->
            val service = result.serviceInfo
            CarApp(ComponentName(service.packageName, service.name), result.loadLabel(packages).toString(), AppKind.AUDIO)
        }).distinctBy { it.component }
        val extras = (activeSessions + manualApps.keys).mapNotNull { pkg ->
            val kind = manualApps[pkg] ?: AppKind.AUDIO
            if (services.any { it.component.packageName == pkg && (it.kind == kind ||
                    kind == AppKind.AUDIO && it.kind == AppKind.TEMPLATED_MEDIA) }) return@mapNotNull null
            val installed = runCatching { packages.getApplicationInfo(pkg, 0) }.getOrNull()
            if (installed == null && pkg !in activeSessions) return@mapNotNull null
            CarApp(ComponentName(pkg, "${pkg}.Veloce.${kind.name}"),
                installed?.loadLabel(packages)?.toString() ?: pkg, kind, sessionOnly = true)
        }
        (services + extras).sortedWith(compareBy({ it.kind }, { it.label.lowercase() }))
    }

    private fun services(action: String, category: String? = null) = packages.queryIntentServices(
        Intent(action).apply { category?.let(::addCategory) },
        0,
    ).filter { it.serviceInfo.exported && it.serviceInfo.enabled && it.serviceInfo.applicationInfo.enabled }
}
