@file:Suppress("DEPRECATION", "RestrictedApi")

package ch.broillet.veloce.hosting

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row as ComposeRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import android.graphics.Bitmap
import android.graphics.Color
import ch.broillet.veloce.R
import ch.broillet.veloce.apps.CarApp
import ch.broillet.veloce.apps.AppKind
import ch.broillet.veloce.ui.CarTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TemplateActionsTest {
    @Test fun legacyActionStripIsNotRenderedAgainWhenExposedByTheModernHeader() {
        val close = Action.Builder().setTitle("Close").setOnClickListener {}.build()
        val strip = ActionStrip.Builder().addAction(close).build()
        val pane = Pane.Builder().addRow(Row.Builder().setTitle("Destination").build()).build()
        val template = PaneTemplate.Builder(pane).setTitle("Start now").setActionStrip(strip).build()
        assertEquals(listOf(close), template.header!!.endHeaderActions)
        assertTrue(footerActions(template.header, strip).isEmpty())
        val navigate = Action.Builder().setTitle("Navigate").setOnClickListener {}.build()
        assertEquals(listOf(navigate), footerActions(template.header, strip, listOf(navigate)))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun actionTintIsAppliedBeforeRasterizingAndEmptyAssetsCanFallBackToAVisibleSymbol() {
        val context = RuntimeEnvironment.getApplication()
        val resource = IconCompat.createWithResource(context, R.drawable.ic_rounded_info).apply { setTint(Color.TRANSPARENT) }
        val icon = CarIcon.Builder(resource).build()
        assertNull(loadCarImage(context, icon, context.packageName, tinted = false))
        assertNotNull(loadCarImage(context, icon, context.packageName, tinted = true))
        val empty = CarIcon.Builder(IconCompat.createWithBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))).build()
        assertNull(loadCarImage(context, empty, context.packageName, tinted = true))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun textOnlyActionsKeepVisibleLabelsInsideAScrollingActionStrip() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val context = activity.get()
        val host = CarAppHost(context, CarApp(ComponentName(context.packageName, "Navigation"), "Navigation", AppKind.MAP), {}, {})
        val labels = listOf("Start route", "ⓘ")
        val view = ComposeView(context).apply {
            setContent { CarTheme {
                ComposeRow(Modifier.horizontalScroll(rememberScrollState())) {
                    labels.forEach { label -> ActionButton(Action.Builder().setTitle(label).setOnClickListener {}.build(), host) }
                }
            } }
        }
        try {
            context.setContentView(view)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            view.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 800, 480)
            val root = view.getChildAt(0) as ViewRootForTest
            root.measureAndLayoutForTest()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            labels.forEach { label ->
                val text = nodes.single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
                assertTrue("$label must have a visible width", text.boundsInRoot.width > 0)
            }
        } finally { view.disposeComposition(); host.close(); activity.pause().stop().destroy() }
    }
}
