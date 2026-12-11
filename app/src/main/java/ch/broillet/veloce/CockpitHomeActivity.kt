package ch.broillet.veloce

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.projection.ScreenSpec
import ch.broillet.veloce.ui.CarLauncher
import ch.broillet.veloce.ui.CarNavigation
import ch.broillet.veloce.ui.CarTool
import kotlin.math.ceil

class CockpitHomeActivity : ComponentActivity() {
    private val model by viewModels<HomeModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val apps by model.apps.collectAsStateWithLifecycle()
            val navigation = remember { CarNavigation(localHome = true) }
            LaunchedEffect(model) { model.refresh() }
            BackHandler { navigation.back(navigation::home) }
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val density = LocalDensity.current
                val width = with(density) { maxWidth.roundToPx() }.coerceIn(64, 4096)
                val height = with(density) { maxHeight.roundToPx() }.coerceIn(64, 2160)
                val spec = ScreenSpec(width, height, ceil(density.density * 160).toInt().coerceIn(60, 640))
                CarLauncher(spec, apps, navigation, model.media) { navigation.tool = CarTool.ALL_APPS }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.refresh()
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }
}
