@file:Suppress("RestrictedApi")

package ch.broillet.veloce.hosting

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.Rect
import android.location.Location
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Binder
import android.os.IBinder
import androidx.car.app.*
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.hardware.ICarHardwareHost
import androidx.car.app.hardware.ICarHardwareResult
import androidx.car.app.model.*
import androidx.car.app.media.IMediaPlaybackHost
import androidx.car.app.serialization.ListDelegate
import androidx.car.app.navigation.INavigationHost
import androidx.car.app.navigation.INavigationManager
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.serialization.Bundleable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import ch.broillet.veloce.apps.CarApp
import ch.broillet.veloce.apps.AppKind
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ch.broillet.veloce.media.NowPlaying
import ch.broillet.veloce.media.platformNowPlaying
import ch.broillet.veloce.media.QueueTrack
import ch.broillet.veloce.media.skipToQueueItem
import ch.broillet.veloce.protocol.VehicleData
import ch.broillet.veloce.protocol.ClusterTurn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.util.UUID

class CarAppHost(
    displayContext: Context,
    val app: CarApp,
    private val finish: () -> Unit,
    private val log: (String) -> Unit,
    private val home: () -> Unit = finish,
    private val onNavigationStarted: () -> Unit = {},
    private val vehicle: StateFlow<VehicleData> = MutableStateFlow(VehicleData()),
    private val carModel: StateFlow<List<String>> = MutableStateFlow(emptyList()),
    private val onTurn: (ClusterTurn?) -> Unit = {},
    private val clusterDisplay: Boolean = false,
) : Closeable {
    private val context = displayContext.applicationContext
    private var imageResources: Pair<Configuration, Context>? = null

    @Synchronized
    internal fun imageContext(configuration: Configuration, dark: Boolean): Context {
        val themed = Configuration(configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        imageResources?.takeIf { it.first == themed }?.let { return it.second }
        return carImageContext(context, app.component.packageName, themed).also { imageResources = themed to it }
    }
    private val configuration = Configuration(displayContext.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycle = Mutex()
    private val appCalls = Mutex()
    private val surfaceCalls = Mutex()
    private val invalidations = Channel<Unit>(Channel.CONFLATED)
    private var remote: ICarApp? = null
    private var manager: IAppManager? = null
    private var navigation: INavigationManager? = null
    private var bound = false
    @Volatile private var closed = false
    private var created = false
    private var started = false
    private var resumed = false
    private var visible = true
    private var surfaceCallback: ISurfaceCallback? = null
    private var surface: SurfaceContainer? = null
    private val ownedSurfaces = mutableSetOf<SurfaceContainer>()
    private var visibleArea = Rect()
    private var stableArea = Rect()
    private var alertTimer: Job? = null
    private val alertCallbacks = Channel<suspend () -> Unit>(8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var dismissedNotice: String? = null
    private var dismissedAlert: Alert? = null
    private var trip: Trip? = null
    private var pendingDestination: Intent? = null
    private var mediaController: MediaController? = null
    var templatedTrack by mutableStateOf<NowPlaying?>(null)
        private set
    var showRegisteredPlayback by mutableStateOf(false)
        private set
    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = publishMedia()
        override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) = publishMedia()
        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = publishMedia()
        override fun onSessionDestroyed() { installMediaController(null) }
    }
    var navigating by mutableStateOf(false)
        private set
    var template by mutableStateOf<Template?>(null, referentialEqualityPolicy())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var alert by mutableStateOf<Alert?>(null)
        private set

    init {
        scope.launch {
            for (callback in alertCallbacks) {
                try { callback() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { log("Car app ${app.label}: alert callback did not complete") }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (closed) return
            if (remote != null) { fail(IllegalStateException("App service reconnected; reopen the app")); return }
            val endpoint = ICarApp.Stub.asInterface(binder)
            remote = endpoint
            launch {
                lifecycle.withLock {
                    val info = request { endpoint.getAppInfo(it) } as? AppInfo
                        ?: error("App did not return AndroidX AppInfo")
                    val api = HostApi.negotiate(info.minCarAppApiLevel, info.latestCarAppApiLevel)
                    check(!clusterDisplay || api >= 6) { "Instrument cluster sessions require Car App API 6" }
                    log("Car app ${app.component.flattenToShortString()}: library=${info.libraryDisplayVersion}, API=$api")
                    request { endpoint.onHandshakeCompleted(Bundleable.create(HandshakeInfo(context.packageName, api)), it) }
                    request { endpoint.onAppCreate(carHost, Intent(Intent.ACTION_MAIN).setComponent(app.component), configuration, it) }
                    created = true
                    manager = request { endpoint.getManager(CarContext.APP_SERVICE, it) } as? IAppManager
                        ?: error("App did not return an AndroidX IAppManager")
                    if (app.kind == AppKind.MAP) navigation = request { endpoint.getManager(CarContext.NAVIGATION_SERVICE, it) } as? INavigationManager
                        ?: error("App did not return an AndroidX INavigationManager")
                    updateLifecycle()
                    pendingDestination?.let { destination ->
                        pendingDestination = null
                        request { endpoint.onNewIntent(destination, it) }
                    }
                }
                for (ignored in invalidations) {
                    if (!started || !visible) continue
                    val result = request { checkNotNull(manager).getTemplate(it) }
                    if (!started || !visible) continue
                    template = (result as? TemplateWrapper)?.template ?: error("App did not return a template")
                    updateTurn()
                    log("Car app template: ${template?.javaClass?.simpleName}")
                }
            }
        }
        override fun onServiceDisconnected(name: ComponentName) { fail(IllegalStateException("App service disconnected; reopen the app")) }
        override fun onBindingDied(name: ComponentName) { fail(IllegalStateException("App binding died; reopen the app")) }
        override fun onNullBinding(name: ComponentName) { fail(IllegalStateException("App refused the car service binding")) }
    }

    private fun enforceCaller() {
        val uid = Binder.getCallingUid()
        check(uid == context.applicationInfo.uid || uid == context.packageManager.getApplicationInfo(app.component.packageName, 0).uid) {
            "Caller does not own the selected car app"
        }
    }

    private fun fromApp(block: () -> Unit) {
        enforceCaller()
        launch { block() }
    }

    private val appHost = object : IAppHost.Stub() {
        override fun getInterfaceVersion() = IAppHost.VERSION
        override fun invalidate() {
            enforceCaller()
            invalidations.trySend(Unit)
        }
        override fun showToast(text: CharSequence, duration: Int) = fromApp {
            val message = text.toString().take(500)
            if (message != dismissedNotice) {
                dismissedNotice = null
                notice = message.takeIf { it.isNotBlank() }
            }
        }
        override fun setSurfaceCallback(callback: ISurfaceCallback?) = fromApp {
            val old = surfaceCallback
            val target = surface
            if (old != null && target != null) surfaceCall { request { old.onSurfaceDestroyed(Bundleable.create(target), it) } }
            surfaceCallback = callback
            if (callback != null && target != null) deliverSurface(callback, target)
        }
        override fun sendLocation(location: Location?) { enforceCaller() }
        override fun showAlert(bundle: Bundleable) = fromApp {
            val incoming = runCatching { bundle.get() as? Alert }.getOrNull() ?: return@fromApp
            if (!visible || template !is NavigationTemplate) {
                finishAlert(incoming, AlertCallback.REASON_NOT_SUPPORTED)
            } else if (dismissedAlert?.let { it.title == incoming.title && it.subtitle == incoming.subtitle &&
                    it.icon == incoming.icon && it.actions == incoming.actions } == true) {
                finishAlert(incoming, AlertCallback.REASON_USER_ACTION)
            } else if (alert?.id != incoming.id) {
                dismissedAlert = null
                dismissAlert()
                alert = incoming
                if (incoming.durationMillis > 0) alertTimer = scope.launch {
                    delay(incoming.durationMillis)
                    dismissAlert(AlertCallback.REASON_TIMEOUT)
                }
            }
        }
        override fun dismissAlert(alertId: Int) = fromApp { if (alert?.id == alertId) dismissAlert() }
        override fun openMicrophone(request: Bundleable?): Bundleable? {
            enforceCaller()
            fromApp { notice = "Car microphone is not implemented" }
            return null
        }
    }

    private val navigationHost = object : INavigationHost.Stub() {
        override fun getInterfaceVersion() = INavigationHost.VERSION
        override fun navigationStarted() = fromApp {
            if (!navigating) {
                dismissedNotice = null
                dismissedAlert = null
                onNavigationStarted()
                navigating = true
                updateTurn()
                log("Car app navigation started")
            }
        }
        override fun navigationEnded() = fromApp { navigating = false; trip = null; updateTurn(); log("Car app navigation ended") }
        override fun updateTrip(value: Bundleable?) = fromApp {
            trip = runCatching { value?.get() as? Trip }.getOrNull()
            updateTurn()
        }
    }

    private fun updateTurn() {
        val trip = trip
        val routing = (template as? NavigationTemplate)?.navigationInfo as? RoutingInfo
        val turn = when {
            !navigating -> null
            trip?.isLoading == true || routing?.isLoading == true -> ClusterTurn("", "", rerouting = true)
            trip?.steps?.isNotEmpty() == true -> {
                val estimate = trip.stepTravelEstimates.firstOrNull()
                trip.steps.first().clusterTurn(estimate?.remainingDistance, estimate?.remainingTimeSeconds ?: 0)
            }
            else -> routing?.currentStep?.clusterTurn(routing.currentDistance)
        }
        onTurn(turn)
    }
    private val constraints = object : IConstraintHost.Stub() {
        override fun getInterfaceVersion() = IConstraintHost.VERSION
        override fun getContentLimit(type: Int): Int {
            enforceCaller()
            return when (type) { 1 -> 6; 2 -> 6; 3 -> 3; 4 -> 4; else -> 6 }
        }
        override fun isAppDrivenRefreshEnabled(): Boolean { enforceCaller(); return true }
    }
    private val hardwareJobs = mutableMapOf<Int, Pair<IBinder, Job>>()
    private val hardware = object : ICarHardwareHost.Stub() {
        override fun getInterfaceVersion() = ICarHardwareHost.VERSION
        override fun getCarHardwareResult(type: Int, parameters: Bundleable?, callback: ICarHardwareResult) = fromApp {
            launch { deliverHardware(type, callback, vehicle.value) }
        }
        override fun subscribeCarHardwareResult(type: Int, parameters: Bundleable?, callback: ICarHardwareResult) = fromApp {
            val binder = callback.asBinder()
            if (hardwareJobs[type]?.first == binder) return@fromApp
            hardwareJobs.remove(type)?.second?.cancel()
            hardwareJobs[type] = binder to scope.launch {
                try { vehicle.collect { deliverHardware(type, callback, it) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { log("Car app hardware subscription ended") }
            }
        }
        override fun unsubscribeCarHardwareResult(type: Int, parameters: Bundleable?) = fromApp { hardwareJobs.remove(type)?.second?.cancel() }
    }

    private suspend fun deliverHardware(type: Int, callback: ICarHardwareResult, data: VehicleData) {
        val result = hardwareReading(type, data, carModel.value, context, app.component.packageName)
        request { callback.onCarHardwareResult(type, result != null, Bundleable.create(result ?: "unsupported"), it.asBinder()) }
    }

    private val mediaHost = object : IMediaPlaybackHost.Stub() {
        override fun getInterfaceVersion() = IMediaPlaybackHost.VERSION
        override fun registerMediaSessionToken(token: Bundleable?) = fromApp {
            val registered = token?.get() as? android.support.v4.media.session.MediaSessionCompat.Token ?: return@fromApp
            val platformToken = registered.token as? MediaSession.Token ?: return@fromApp
            val controller = MediaController(context, platformToken)
            if (controller.packageName == app.component.packageName) installMediaController(controller)
        }
    }

    private fun installMediaController(value: MediaController?) {
        mediaController?.unregisterCallback(controllerCallback)
        mediaController = value
        value?.registerCallback(controllerCallback, android.os.Handler(android.os.Looper.getMainLooper()))
        publishMedia()
    }

    private fun publishMedia() { templatedTrack = mediaController?.let(::platformNowPlaying) }

    fun mediaControl(action: Long): Boolean = mediaCommand { controller ->
        if ((controller.playbackState?.actions ?: 0L) and action == 0L) return false
        val controls = controller.transportControls
        when (action) {
            android.media.session.PlaybackState.ACTION_PLAY -> controls.play()
            android.media.session.PlaybackState.ACTION_PAUSE -> controls.pause()
            android.media.session.PlaybackState.ACTION_PLAY_PAUSE -> if (templatedTrack?.playing == true) controls.pause() else controls.play()
            android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT -> controls.skipToNext()
            android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS -> controls.skipToPrevious()
            android.media.session.PlaybackState.ACTION_REWIND -> controls.rewind()
            android.media.session.PlaybackState.ACTION_FAST_FORWARD -> controls.fastForward()
            else -> return false
        }
    }

    fun mediaSeek(position: Long): Boolean = mediaCommand {
        if (templatedTrack?.supports(android.media.session.PlaybackState.ACTION_SEEK_TO) != true) return false
        it.transportControls.seekTo(position.coerceIn(0, templatedTrack?.durationMs?.takeIf { duration -> duration > 0 } ?: Long.MAX_VALUE))
    }

    fun mediaAction(id: String): Boolean = mediaCommand { controller ->
        val action = controller.playbackState?.customActions?.firstOrNull { it.action == id } ?: return false
        controller.transportControls.sendCustomAction(id, action.extras)
    }

    fun mediaSpeed(speed: Float): Boolean = mediaCommand {
        if (!speed.isFinite() || speed !in .25f..3f ||
            templatedTrack?.supports(android.media.session.PlaybackState.ACTION_SET_PLAYBACK_SPEED) != true) return false
        it.transportControls.setPlaybackSpeed(speed)
    }

    fun mediaJumpTo(item: QueueTrack): Boolean = mediaCommand { if (!skipToQueueItem(it, item)) return false }

    private inline fun mediaCommand(action: (MediaController) -> Unit): Boolean {
        val controller = mediaController ?: return false
        return try { action(controller); true } catch (_: RuntimeException) { false }
    }

    internal suspend fun sectionItems(delegate: ListDelegate<Item>, start: Int, end: Int): List<Item> {
        val result = request { delegate.requestItemRange(start, end, it.asDoneCallback()) }
        return (result as? List<*>)?.filterIsInstance<Item>().orEmpty()
    }
    private val carHost = object : ICarHost.Stub() {
        override fun getInterfaceVersion() = ICarHost.VERSION
        override fun getHost(type: String): IBinder? {
            enforceCaller()
            if (closed) return null
            return when (type) {
                CarContext.APP_SERVICE -> appHost
                CarContext.NAVIGATION_SERVICE -> navigationHost
                CarContext.CONSTRAINT_SERVICE -> constraints
                CarContext.HARDWARE_SERVICE -> hardware
                CarContext.MEDIA_PLAYBACK_SERVICE -> mediaHost
                else -> null
            }
        }
        override fun finish() = fromApp { finish.invoke() }
        override fun startCarApp(intent: Intent) = fromApp {
            if ((intent.component?.packageName ?: intent.`package` ?: app.component.packageName) != app.component.packageName) {
                notice = "Opening another app from a car app is not implemented"
            } else launch { appCalls.withLock { request { checkNotNull(remote).onNewIntent(intent, it) } } }
        }
    }

    fun connect() {
        check(!bound && !closed)
        val intent = Intent(CarAppService.SERVICE_INTERFACE).setComponent(app.component)
        val display = if (clusterDisplay) SessionInfo.DISPLAY_TYPE_CLUSTER else SessionInfo.DISPLAY_TYPE_MAIN
        SessionInfoIntentEncoder.encode(SessionInfo(display, UUID.randomUUID().toString()), intent)
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE or
                Context.BIND_INCLUDE_CAPABILITIES or Context.BIND_ALLOW_ACTIVITY_STARTS or Context.BIND_IMPORTANT)
            check(bound) { "Could not bind to ${app.label}" }
            scope.launch { delay(10_000); if (remote == null) fail(IllegalStateException("Timed out binding to ${app.label}")) }
        } catch (failure: Exception) { fail(failure) }
    }

    fun setVisible(value: Boolean) {
        if (closed || visible == value) return
        visible = value
        if (!value) dismissAlert(AlertCallback.REASON_NOT_SUPPORTED)
        launch { lifecycle.withLock { updateLifecycle() } }
    }

    fun updateConfiguration(value: Configuration, dark: Boolean = true) {
        if (closed) return
        val updated = Configuration(value).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        if (configuration == updated) return
        configuration.setTo(updated)
        launch { lifecycle.withLock { if (created) request { checkNotNull(remote).onConfigurationChanged(updated, it) } } }
    }

    private suspend fun updateLifecycle() {
        val endpoint = remote ?: return
        if (!created) return
        if (visible) {
            if (!started) { request { endpoint.onAppStart(it) }; started = true }
            if (!resumed) { request { endpoint.onAppResume(it) }; resumed = true }
            invalidations.trySend(Unit)
        } else {
            if (resumed) { request { endpoint.onAppPause(it) }; resumed = false }
            if (started) { request { endpoint.onAppStop(it) }; started = false }
        }
    }

    fun back() {
        if (showRegisteredPlayback) { showRegisteredPlayback = false; return }
        if (closed || error != null) { home(); return }
        val endpoint = manager ?: return
        launch { appCalls.withLock { request { endpoint.onBackPressed(it) } } }
    }

    internal fun navigate(place: SavedPlace) {
        val destination = Intent(CarContext.ACTION_NAVIGATE,
            android.net.Uri.parse("geo:${place.latitude},${place.longitude}")).setComponent(app.component)
        val endpoint = remote
        if (!created || endpoint == null) pendingDestination = destination
        else launch { appCalls.withLock { request { endpoint.onNewIntent(destination, it) } } }
    }

    fun click(action: Action) {
        when (action.type) {
            Action.TYPE_BACK -> back()
            Action.TYPE_APP_ICON -> home()
            Action.TYPE_MEDIA_PLAYBACK -> {
                val callback = action.onClickDelegate
                if (callback != null) click(callback) else if (mediaController != null) showRegisteredPlayback = true
            }
            else -> click(action.onClickDelegate)
        }
    }

    fun click(delegate: OnClickDelegate?) {
        if (delegate == null) return
        event { delegate.sendClick(it) }
    }

    fun event(call: (OnDoneCallback) -> Unit) {
        launch { appCalls.withLock { request { call(it.asDoneCallback()) } } }
    }

    fun dismissNotice() {
        notice?.let { dismissedNotice = it }
        notice = null
    }

    fun stopNavigation() {
        val endpoint = navigation ?: return
        launch {
            appCalls.withLock { request { endpoint.onStopNavigation(it) } }
            navigating = false
            trip = null
            updateTurn()
        }
    }

    fun dismissAlert(reason: Int? = null, userInitiated: Boolean = reason == AlertCallback.REASON_USER_ACTION) {
        val previous = alert ?: return
        if (userInitiated) dismissedAlert = previous
        alert = null
        alertTimer?.cancel()
        finishAlert(previous, reason)
    }

    fun selectAlertAction(value: Alert, action: Action) {
        if (alert !== value) return
        action.onClickDelegate?.let { delegate ->
            alertCallbacks.trySend { request { delegate.sendClick(it.asDoneCallback()) } }
        }
        dismissAlert(userInitiated = true)
    }

    private fun finishAlert(value: Alert, reason: Int?) {
        value.callbackDelegate?.let { delegate ->
            alertCallbacks.trySend {
                try { if (reason != null) request { delegate.sendCancel(reason, it.asDoneCallback()) } }
                finally { if (currentCoroutineContext().isActive) request { delegate.sendDismiss(it.asDoneCallback()) } }
            }
        }
    }

    fun surfaceAvailable(target: SurfaceContainer) {
        ownedSurfaces.add(target)
        surface = target
        surfaceCallback?.let { deliverSurface(it, target) }
    }

    private fun deliverSurface(callback: ISurfaceCallback, target: SurfaceContainer) {
        val area = Rect(visibleArea)
        val stable = Rect(stableArea)
        surfaceCall {
            request { callback.onSurfaceAvailable(Bundleable.create(target), it) }
            request { callback.onVisibleAreaChanged(area, it) }
            request { callback.onStableAreaChanged(stable, it) }
        }
    }

    fun surfaceArea(area: Rect, stable: Rect = area) {
        if (area == visibleArea && stable == stableArea) return
        visibleArea = Rect(area)
        stableArea = Rect(stable)
        val callback = surfaceCallback ?: return
        if (surface == null) return
        surfaceCall {
            request { callback.onVisibleAreaChanged(area, it) }
            request { callback.onStableAreaChanged(stable, it) }
        }
    }

    fun surfaceDestroyed(target: SurfaceContainer) {
        if (closed) { target.surface?.release(); ownedSurfaces.remove(target); return }
        if (surface === target) surface = null
        val callback = surfaceCallback
        surfaceCall {
            try { if (callback != null) request { callback.onSurfaceDestroyed(Bundleable.create(target), it) } }
            finally { target.surface?.release(); ownedSurfaces.remove(target) }
        }
    }

    fun gesture(call: (ISurfaceCallback) -> Unit) {
        val callback = surfaceCallback ?: return
        surfaceCall { withContext(Dispatchers.IO) { call(callback) } }
    }

    private fun surfaceCall(call: suspend () -> Unit) {
        launch { surfaceCalls.withLock { call() } }
    }

    private fun launch(call: suspend () -> Unit) {
        if (closed) return
        scope.launch {
            try { if (!closed) call() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { fail(failure) }
        }
    }

    private suspend fun request(call: (IOnDoneCallback) -> Unit): Any? = try { withTimeout(8_000) {
        val result = CompletableDeferred<Any?>()
        val callback = object : IOnDoneCallback.Stub() {
            override fun getInterfaceVersion() = IOnDoneCallback.VERSION
            override fun onSuccess(response: Bundleable?) {
                if (!result.isActive) return
                try { result.complete(response?.get()) } catch (failure: Exception) { result.completeExceptionally(failure) }
            }
            override fun onFailure(response: Bundleable?) {
                if (!result.isActive) return
                val details = runCatching { (response?.get() as? FailureResponse)?.stackTrace }.getOrNull()
                result.completeExceptionally(IllegalStateException(details ?: "Car app rejected the host request"))
            }
        }
        try {
            withContext(Dispatchers.IO) { call(callback) }
            result.await()
        } finally { result.cancel() }
    } } catch (timeout: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        throw IllegalStateException("Car app did not respond within 8 seconds", timeout)
    }

    private fun IOnDoneCallback.asDoneCallback() = object : OnDoneCallback {
        override fun onSuccess(response: Bundleable?) = this@asDoneCallback.onSuccess(response)
        override fun onFailure(response: Bundleable) = this@asDoneCallback.onFailure(response)
    }

    private fun fail(failure: Exception) {
        if (closed) return
        log("Car app ${app.label}: ${failure.message ?: failure.javaClass.simpleName}")
        error = failure.message?.lineSequence()?.firstOrNull() ?: failure.javaClass.simpleName
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        installMediaController(null)
        onTurn(null)
        invalidations.cancel()
        alertCallbacks.cancel()
        alert = null
        scope.coroutineContext.cancelChildren()
        val endpoint = remote
        val appNavigation = navigation
        val callback = surfaceCallback
        val target = surface
        val wasNavigating = navigating
        navigating = false
        scope.launch {
            try { withTimeoutOrNull(2_000) {
                if (callback != null && target != null) runCatching { request { callback.onSurfaceDestroyed(Bundleable.create(target), it) } }
                if (endpoint != null && created) {
                    if (wasNavigating && appNavigation != null) runCatching { request { appNavigation.onStopNavigation(it) } }
                    if (resumed) runCatching { request { endpoint.onAppPause(it) } }
                    if (started) runCatching { request { endpoint.onAppStop(it) } }
                }
            }
            } finally {
                ownedSurfaces.forEach { it.surface?.release() }
                ownedSurfaces.clear()
                if (bound) context.unbindService(connection)
                bound = false
                scope.cancel()
            }
        }
    }
}
