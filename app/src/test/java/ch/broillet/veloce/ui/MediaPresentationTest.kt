package ch.broillet.veloce.ui

import android.app.Application
import android.graphics.Color
import android.media.session.PlaybackState
import android.os.Looper
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.createBitmap
import ch.broillet.veloce.R
import ch.broillet.veloce.media.MediaAction
import ch.broillet.veloce.media.NowPlaying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaPresentationTest {
    @Test fun openingThePlayerKeepsItsPreparedPaletteAndLateActionsDoNotMovePlaybackControls() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val context = activity.get()
        val bitmap = createBitmap(32, 32).apply { eraseColor(Color.BLUE) }
        val accent = artworkAccent(bitmap)!!
        var full by mutableStateOf(false)
        var actionsReady by mutableStateOf(false)
        var splitColors: ColorScheme? = null
        val fullColors = mutableListOf<ColorScheme>()
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher().immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val view = ComposeView(context).apply {
            setParentCompositionContext(recomposer)
            setContent { CarTheme {
                AlbumSceneTheme(bitmap, dense = !full, applyArtwork = full) {
                    if (full) {
                        val colors = MaterialTheme.colorScheme
                        SideEffect { fullColors += colors }
                        MediaPlayer(NowPlaying("music.app", "Track", if (actionsReady) "Artist" else null, true,
                            PlaybackState.ACTION_PAUSE, customActions = if (actionsReady) listOf(MediaAction("favorite", "Favorite")) else emptyList()),
                            { true }, Modifier.fillMaxSize(), bitmap = bitmap)
                    } else AlbumSceneTheme(bitmap, dense = false) {
                        val colors = MaterialTheme.colorScheme
                        SideEffect { splitColors = colors }
                        Text("Split")
                    }
                }
            } }
        }
        var frameTime = 0L
        fun waitUntil(condition: () -> Boolean) {
            repeat(150) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                frameTime += 16_000_000
                clock.sendFrame(frameTime)
                if (condition()) return
                Thread.sleep(5)
            }
            fail("Composition did not settle: split=${splitColors?.primary}, expected=$accent, full=${fullColors.size}")
        }
        try {
            context.setContentView(view, ViewGroup.LayoutParams(800, 480))
            view.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 800, 480)
            waitUntil { splitColors?.primary == accent }
            val prepared = splitColors!!
            full = true
            waitUntil { fullColors.isNotEmpty() }
            assertEquals(prepared.primary, fullColors.first().primary)
            assertEquals(prepared.surfaceContainerHigh, fullColors.first().surfaceContainerHigh)

            val root = view.getChildAt(0) as ViewRootForTest
            fun button(label: String) = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            root.measureAndLayoutForTest()
            val pause = context.getString(R.string.pause)
            val before = button(pause)!!.boundsInRoot
            actionsReady = true
            waitUntil { root.measureAndLayoutForTest(); button("Favorite") != null }
            assertEquals(before, button(pause)!!.boundsInRoot)
        } finally {
            view.disposeComposition()
            recomposer.cancel()
            scope.cancel()
            activity.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            bitmap.recycle()
        }
    }
}
