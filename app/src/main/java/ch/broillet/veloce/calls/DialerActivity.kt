package ch.broillet.veloce.calls

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.ui.CallPanel
import ch.broillet.veloce.ui.VeloceTheme
import ch.broillet.veloce.ui.cabinBackground

class DialerActivity : ComponentActivity() {
    private var number by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        number = intent.dialNumber()
        val app = application as VeloceApplication
        setContent {
            val settings by app.settings.state.collectAsStateWithLifecycle()
            val calls by app.calls.active.collectAsStateWithLifecycle()
            SideEffect {
                setShowWhenLocked(calls.isNotEmpty())
                setTurnScreenOn(calls.any { it.ringing })
            }
            VeloceTheme(settings) {
                Box(Modifier.fillMaxSize().cabinBackground().safeDrawingPadding().padding(20.dp)) {
                    CallPanel(app.calls, Modifier.fillMaxSize(), initialNumber = number, permissionsChanged = app.carCalls::refreshPermissions)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        number = intent.dialNumber()
    }

    override fun onResume() {
        super.onResume()
        (application as VeloceApplication).carCalls.refreshPermissions()
    }

    private fun Intent.dialNumber() = data?.takeIf { action == Intent.ACTION_DIAL && it.scheme == "tel" }
        ?.schemeSpecificPart?.take(64).orEmpty()
}
