package ch.broillet.veloce.projection

import android.content.Context
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.apps.CarApp
import ch.broillet.veloce.hosting.CarAppHost
import ch.broillet.veloce.hosting.MapSurface
import ch.broillet.veloce.protocol.VideoFrames
import ch.broillet.veloce.protocol.VideoMode
import ch.broillet.veloce.settings.ThemeMode
import ch.broillet.veloce.ui.CarNavigation
import ch.broillet.veloce.ui.CarTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.Closeable

internal class ClusterProjection(private val context: Context, private val scope: CoroutineScope,
    private val navigation: CarNavigation, private val failure: () -> Unit) : Closeable {
    private val app = context.applicationContext as VeloceApplication
    private var job: Job? = null
    private var encoder: VideoEncoder? = null
    private var window: ProjectedWindow? = null
    private var shown: CarApp? = null
    private var activeMode: VideoMode? = null

    fun display(mode: VideoMode?, frames: VideoFrames, map: CarApp?) {
        if (mode == null || map == null) { close(); return }
        val spec = CarDisplaySettings().screen(mode)
        val previous = activeMode
        if (shown?.component == map.component && previous?.width == mode.width && previous.height == mode.height && window != null) {
            window?.updateScreen(spec)
            return
        }
        close()
        shown = map
        activeMode = mode
        job = scope.launch {
            var unowned: VideoEncoder? = null
            try {
                withContext(Dispatchers.IO) {
                    unowned = VideoEncoder(mode, true, frames,
                        { scope.launch { fail() } }, { scope.launch { window?.redraw() } }, lowLoad = true)
                }
                val ready = checkNotNull(unowned)
                encoder = ready
                unowned = null
                window = ProjectedWindow(context, ready.surface, spec, {}, {}) { current ->
                    ClusterMap(map, current, navigation, app, ::fail)
                }
                ready.start()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { fail() }
            finally { withContext(NonCancellable + Dispatchers.IO) { unowned?.close() } }
        }
    }

    private fun fail() {
        app.connections.log("Cluster map stopped; using the car’s native cluster")
        close()
        failure()
    }

    override fun close() {
        job?.cancel()
        job = null
        runCatching { window?.close() }
        window = null
        runCatching { encoder?.close() }
        encoder = null
        activeMode = null
        shown = null
    }
}

@Composable
private fun ClusterMap(map: CarApp, spec: ScreenSpec, navigation: CarNavigation, app: VeloceApplication, fail: () -> Unit) {
    val context = LocalContext.current
    val host = remember(context, map.component) {
        CarAppHost(context, map, fail, app.connections::log, vehicle = navigation.vehicle, carModel = navigation.carModel, clusterDisplay = true)
    }
    DisposableEffect(host) {
        host.connect()
        onDispose { host.close() }
    }
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val night by remember(navigation) { navigation.vehicle.map { it.night }.distinctUntilChanged() }.collectAsStateWithLifecycle(initialValue = null)
    val dark = when (settings.carTheme) {
        ThemeMode.SYSTEM -> night ?: true
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val config = LocalConfiguration.current
    val error = host.error
    LaunchedEffect(host, config, dark) { host.updateConfiguration(config, dark) }
    LaunchedEffect(error) { if (error != null) fail() }
    val template = host.template
    LaunchedEffect(template == null) {
        if (template == null) { delay(12_000); fail() }
    }
    val margins = with(LocalDensity.current) {
        PaddingValues.Absolute((spec.insets.left * spec.aspectScale).toDp(), spec.insets.top.toDp(),
            (spec.insets.right * spec.aspectScale).toDp(), spec.insets.bottom.toDp())
    }
    CarTheme(settings, dark) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (template is NavigationTemplate) MapSurface(host, Modifier.fillMaxSize(), margins, interactive = false)
        }
    }
}
