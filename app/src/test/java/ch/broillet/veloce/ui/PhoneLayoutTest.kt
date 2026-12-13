package ch.broillet.veloce.ui

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.createBitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaLibraryService
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import ch.broillet.veloce.HomeModel
import ch.broillet.veloce.calls.CarCalls
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.apps.AppKind
import ch.broillet.veloce.apps.CarApp
import ch.broillet.veloce.media.MediaLibraryTest
import ch.broillet.veloce.media.MediaArtwork
import ch.broillet.veloce.projection.ScreenSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneLayoutTest {
    @Test fun dialPadAndTabsFitTheViewportAndCallsRequireConfirmation() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        val telecom = shadowOf(app.getSystemService(TelecomManager::class.java)).apply { setCallPhonePermission(true) }
        listOf(800 to 480, 800 to 320, 480 to 800, 1280 to 480).forEach { (width, height) ->
            val calls = CarCalls(app) { fail(it) }
            val navigation = CarNavigation().apply { phoneOpen = true }
            Scene(width, height) {
                CarPhoneContent(calls, navigation, Modifier.fillMaxSize().padding(start = 96.dp, top = 12.dp, end = 16.dp, bottom = 8.dp))
            }.use { scene ->
                scene.click("Keypad")
                listOf("Contacts", "Favorites", "Keypad").forEach { scene.assertFits(it) }
                "1234567890*#".forEach { scene.assertFits(it.toString()) }
                scene.assertFits("Call")
                scene.click("1"); scene.click("2"); scene.click("3")
                val before = telecom.allOutgoingCalls.size
                scene.click("Call")
                scene.waitUntil { scene.hasText("Call 123?") }
                assertEquals(before, telecom.allOutgoingCalls.size)
                scene.click("Cancel")
                assertEquals(before, telecom.allOutgoingCalls.size)
                scene.click("Call")
                scene.click("Call", last = true)
                assertEquals(before + 1, telecom.allOutgoingCalls.size)
                assertEquals("123", telecom.lastOutgoingCall.address.schemeSpecificPart)
            }
        }
    }

    @Test fun alphabetNavigationReachesContactsBeyondTheOldLimitAndKeepsFavoritesAccessible() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?) =
                MatrixCursor(projection).apply {
                    repeat(121) { id -> addRow(arrayOf<Any?>(id.toLong(), id.toLong(), if (id == 120) "Zoë" else "Alice $id", "070$id",
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE, null, if (id == 120) 1 else 0)) }
                }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        })
        val calls = CarCalls(app) { fail(it) }.apply { refreshPermissions() }
        val navigation = CarNavigation().apply { phoneOpen = true }
        Scene(800, 480) { CarPhoneContent(calls, navigation, Modifier.fillMaxSize()) }.use { scene ->
            scene.waitUntil { scene.hasText("Alice 0") }
            scene.click("A–Z")
            scene.assertFits("Z")
            scene.click("Z")
            scene.waitUntil { scene.hasText("Zoë") }
            scene.click("Call Zoë, 070120")
            scene.waitUntil { scene.hasText("Call Zoë?") }
            navigation.back { fail("Back exited the phone instead of dismissing confirmation") }
            scene.pump()
            assertFalse(scene.hasText("Call Zoë?"))
            scene.click("Favorites")
            scene.waitUntil { scene.hasText("Zoë") }
            assertFalse(scene.hasText("Alice 0"))
        }
    }

    @Test fun keyboardUsesLargeKeysWithinShortAndWideScreens() {
        listOf(533 to 320, 800 to 320, 1280 to 480).forEach { (width, height) ->
            Scene(width, height) { Box(Modifier.fillMaxSize()) {
                CarKeyboard(CarKeyboardRequest("", "Search", {}, {}), {}, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(8.dp))
            } }.use { scene ->
                ('a'..'z').forEach { scene.assertFits(it.toString()) }
                listOf("Shift", "Delete", "Space", "Search", "123", "Close keyboard").forEach { scene.assertFits(it) }
            }
        }
    }

    @Test @Config(application = VeloceApplication::class)
    @Suppress("DEPRECATION")
    fun activeCallMinimizesIntoTheFooterAndItsQuickHangupKeepsTheCurrentPageOpen() {
        val app = RuntimeEnvironment.getApplication() as VeloceApplication
        val end = PendingIntent.getBroadcast(app, 1, Intent("test.hangup").setPackage(app.packageName), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(app, "calls").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName("Alice").build(), end)).build()
        val sbn = StatusBarNotification("calling.app", "calling.app", 1, null, 1000, 0, 0, notification, Process.myUserHandle(), 1)
        app.carCalls.posted(sbn)
        val navigation = CarNavigation()
        Scene(800, 320) { CarLauncher(ScreenSpec(800, 320, 160), emptyList(), navigation, app.media, {}) }.use { scene ->
            scene.waitUntil { scene.hasText("Minimize call") }
            scene.assertFits("End call")
            scene.click("Minimize call")
            assertFalse(navigation.phoneOpen)
            scene.assertFits("End call")
            assertFalse(scene.hasText("Minimize call"))
            scene.click("Alice")
            assertTrue(navigation.phoneOpen)
            scene.click("Minimize call")
            scene.click("End call")
            assertEquals("test.hangup", shadowOf(app).broadcastIntents.last().action)
            assertFalse(navigation.phoneOpen)
            app.carCalls.remove(sbn.key)
            scene.pump()
            assertFalse(scene.hasText("End call"))
        }
    }

    @Test @Config(application = VeloceApplication::class)
    fun mediaShortcutsAndQueueKeepPlaybackAndSearchWithinTheProjectionViewport() {
        val app = RuntimeEnvironment.getApplication() as VeloceApplication
        val service = Robolectric.buildService(MediaLibraryTest.LibraryService::class.java).create()
        try {
            service.get().shortcutMenus = true
            val component = ComponentName(app, MediaLibraryTest.LibraryService::class.java)
            val action = MediaLibraryService.SERVICE_INTERFACE
            shadowOf(app.packageManager).apply {
                addServiceIfNotPresent(component).exported = true
                addIntentFilterForService(component, IntentFilter(action))
            }
            shadowOf(app).setComponentNameAndServiceForBindService(component, service.get().onBind(Intent(action)))
            val sources = listOf(CarApp(component, "Music", AppKind.AUDIO))
            listOf(320, 480).forEach { height ->
                val navigation = CarNavigation()
                Scene(800, height) { CarLauncher(ScreenSpec(800, height, 160), sources, navigation, app.media, {}) }.use { scene ->
                    scene.click("Media apps")
                    scene.waitUntil { scene.hasText("mix") }
                    scene.assertFits("Search")
                    assertEquals(1, scene.actionCount("Search"))
                    scene.click("mix")
                    scene.waitUntil { scene.hasText("Pause") }
                    val player = service.get().player
                    player.setMediaItems(listOf(checkNotNull(player.currentMediaItem), MediaItem.Builder().setMediaId("encore")
                        .setMediaMetadata(MediaMetadata.Builder().setTitle("Encore").setIsPlayable(true).setIsBrowsable(false)
                            .setArtworkUri(Uri.parse("content://test/art/encore")).build()).build()), false)
                    scene.waitUntil { scene.hasText("Up next") }
                    scene.assertFits("Up next")
                    scene.click("Up next")
                    assertTrue(scene.hasText("Next in queue"))
                    scene.assertFits("Pause")
                    scene.assertFits("Encore")
                    scene.click("Encore")
                    scene.waitUntil { Player.COMMAND_SEEK_TO_MEDIA_ITEM in player.seeks }
                    assertFalse(navigation.queue)
                    scene.click("Back")
                    scene.click("library")
                    scene.waitUntil { scene.hasText("saved-mix") }
                    listOf("saved-mix", "playlists", "albums", "Pause").forEach(scene::assertFits)
                    if (height == 320) {
                        scene.click("Switch browse section")
                        scene.assertFits("home")
                    } else scene.assertFits("home")
                }
            }
        } finally { service.destroy() }
    }

    @Test fun aVisibleCoverRetriesWhenTheDefaultNetworkBecomesValidated() {
        val app = RuntimeEnvironment.getApplication()
        val manager = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        val uri = Uri.parse("content://test/art/reconnect")
        val online = AtomicBoolean()
        val attempts = AtomicInteger()
        val cover = createBitmap(12, 12)
        val png = ByteArrayOutputStream().also { cover.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        cover.recycle()
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            attempts.incrementAndGet()
            if (!online.get()) throw FileNotFoundException()
            png.inputStream()
        }
        Scene(800, 480) {
            CompositionLocalProvider(LocalArtworkNetwork provides rememberArtworkNetwork()) {
                val bitmap = rememberArtwork(MediaArtwork(uri = uri))
                Text(if (bitmap == null) "Placeholder" else "Cover loaded")
            }
        }.use { scene ->
            scene.waitUntil { attempts.get() == 1 }
            val callback = manager.networkCallbacks.single()
            val network = ShadowNetwork.newInstance(42)
            val caps = ShadowNetworkCapabilities.newInstance()
            val capabilities = shadowOf(caps)
            capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            callback.onCapabilitiesChanged(network, caps)
            scene.pump()
            assertEquals(1, attempts.get())
            assertTrue(scene.hasText("Placeholder"))
            online.set(true)
            capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            callback.onCapabilitiesChanged(network, caps)
            scene.waitUntil { scene.hasText("Cover loaded") }
            assertEquals(2, attempts.get())
        }
        assertTrue(manager.networkCallbacks.isEmpty())
    }

    @Test @Config(application = VeloceApplication::class)
    fun callAccessIsOneActionOnANarrowPhoneAndBackReturnsToSettings() {
        val app = RuntimeEnvironment.getApplication() as VeloceApplication
        app.settings.update { it.copy(setupComplete = true) }
        shadowOf(app).grantPermissions(*CarCalls.PHONE_PERMISSIONS, Manifest.permission.READ_CONTACTS)
        val model = HomeModel(app)
        val settings = app.settings.state.value
        Scene(320, 700) {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.35f)) {
                VeloceTheme(settings) {
                    VeloceApp(model, {}, {}, {}, {}, {}, {}, {})
                }
            }
        }.use { scene ->
            scene.click("Settings")
            scene.waitUntil { scene.hasText("Calls & contacts") }
            scene.click("Calls & contacts")
            scene.assertFits("Manage access")
            assertEquals(1, scene.actionCount("Manage access"))
            assertFalse(scene.hasText("Android app permissions"))
            scene.click("Manage access")
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(app).nextStartedActivity.action)
            scene.back()
            assertTrue(scene.hasText("Connection & audio"))
            assertFalse(scene.hasText("Manage access"))
        }
    }

    private class Scene(val width: Int, val height: Int, content: @Composable () -> Unit) : AutoCloseable {
        private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        private val clock = BroadcastFrameClock()
        private val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher().immediate + clock)
        private val recomposer = Recomposer(scope.coroutineContext)
        private val view = ComposeView(activity.get()).apply { setParentCompositionContext(recomposer); setContent { CarTheme(content = content) } }
        private var frameTime = 0L
        private val root get() = view.getChildAt(0) as ViewRootForTest
        init {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            activity.get().setContentView(view, ViewGroup.LayoutParams(width, height))
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            pump()
        }
        fun pump() { repeat(4) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            frameTime += 16_000_000
            clock.sendFrame(frameTime)
            root.measureAndLayoutForTest()
        } }
        private fun nodes() = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        private fun matches(node: SemanticsNode, label: String) = node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        private fun buttons(label: String) = nodes().filter { matches(it, label) && it.config.getOrNull(SemanticsActions.OnClick) != null }
        fun hasText(label: String) = nodes().any { matches(it, label) }
        fun actionCount(label: String) = buttons(label).size
        fun back() { activity.get().onBackPressedDispatcher.onBackPressed(); pump() }
        fun click(label: String, last: Boolean = false) {
            val button = (if (last) buttons(label).lastOrNull() else buttons(label).firstOrNull()) ?: error("Missing button: $label")
            assertTrue(button.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true)
            pump()
        }
        fun assertFits(label: String) {
            val bounds = buttons(label).firstOrNull()?.boundsInRoot ?: error("Missing button: $label")
            assertTrue("$label too small or clipped at ${width}x$height: $bounds", bounds.width >= 47.5f && bounds.height >= 47.5f)
            assertTrue("$label outside viewport: $bounds", bounds.left >= 0 && bounds.top >= 0 && bounds.right <= width + .5f && bounds.bottom <= height + .5f)
        }
        fun waitUntil(condition: () -> Boolean) {
            repeat(150) { pump(); if (condition()) return; Thread.sleep(5) }
            fail("UI did not settle")
        }
        override fun close() {
            view.disposeComposition(); recomposer.cancel(); scope.cancel()
            activity.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
