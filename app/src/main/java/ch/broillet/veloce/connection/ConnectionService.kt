package ch.broillet.veloce.connection

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.session.MediaSession
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import ch.broillet.veloce.MainActivity
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.apps.CarApps
import ch.broillet.veloce.audio.PlaybackCapture
import ch.broillet.veloce.projection.ProjectedWindow
import ch.broillet.veloce.projection.CarButtons
import ch.broillet.veloce.projection.ScreenSpec
import ch.broillet.veloce.projection.VideoEncoder
import ch.broillet.veloce.projection.ClusterProjection
import ch.broillet.veloce.protocol.CarLink
import ch.broillet.veloce.protocol.CarSession
import ch.broillet.veloce.protocol.CarSessionEvents
import ch.broillet.veloce.protocol.DiscoveryIdentity
import ch.broillet.veloce.protocol.AudioSink
import ch.broillet.veloce.protocol.Proto
import ch.broillet.veloce.protocol.VideoMode
import ch.broillet.veloce.protocol.VehicleData
import ch.broillet.veloce.protocol.VehicleSensor
import ch.broillet.veloce.protocol.VideoPreference
import ch.broillet.veloce.protocol.VideoFrames
import ch.broillet.veloce.protocol.PhoneStatus
import ch.broillet.veloce.ui.CarLauncher
import ch.broillet.veloce.ui.CarNavigation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID

class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as VeloceApplication
    private var current: Attempt? = null
    private val usbDetached = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_ACCESSORY_DETACHED) return
            val accessory = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java) ?: return
            current?.accessoryDetached(accessory)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, usbDetached, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED), ContextCompat.RECEIVER_NOT_EXPORTED)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("car_connection", getString(R.string.connection_channel), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "prepare" -> { current?.prepare(intent); if (current == null) stopSelf(); return START_NOT_STICKY }
            "audio" -> { current?.startAudio(intent) ?: stopSelf(); return START_NOT_STICKY }
            "audio-stop" -> { current?.stopAudio() ?: stopSelf(); return START_NOT_STICKY }
        }
        if (intent?.action == "disconnect") {
            val attempt = current
            scope.launch {
                attempt?.disconnect()
                if (current == null || current === attempt) {
                    app.connections.update("Disconnected", false)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            return START_NOT_STICKY
        }
        if (current?.finished == false) return START_NOT_STICKY
        startForeground(1, notification(getString(R.string.connecting)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val usb = intent?.let { IntentCompat.getParcelableExtra(it, "usb", UsbAccessory::class.java) }
        val address = intent?.getStringExtra("wireless")
        if (usb == null && address == null) { stopSelf(); return START_NOT_STICKY }
        val options = app.connections.options.value
        if ((usb != null && !options.cable) || (usb == null && !options.wireless) || app.connections.state.value.preparing) {
            stopSelf()
            return START_NOT_STICKY
        }
        val attempt = Attempt(usb, address)
        if (!app.connections.begin(attempt.id, usb, address)) {
            stopSelf()
            return START_NOT_STICKY
        }
        current = attempt
        attempt.prepare()
        requestSetup(attempt.id, audio = false)
        scope.launch {
            attempt.execute()
            if (current === attempt) {
                if (app.connections.state.value.active) app.connections.update("Disconnected", false)
                current = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(detail: String, sharing: Boolean = app.connections.state.value.audioCapturing): Notification {
        val state = app.connections.state.value
        val target = state.audioRequest?.takeIf { !sharing && state.forwarding }
            ?.let { ConnectionSetupActivity.intent(this, it) } ?: Intent(this, MainActivity::class.java)
        val open = PendingIntent.getActivity(this, 0, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction("disconnect"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "car_connection").setSmallIcon(R.drawable.ic_veloce_mark)
            .setContentTitle(getString(R.string.app_name)).setContentText(detail).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), stop).build()).build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun requestSetup(id: String, audio: Boolean) {
        runCatching { startActivity(ConnectionSetupActivity.intent(this, id, audio)) }
            .onFailure { app.connections.log("Connection setup needs a notification tap: ${it.message}") }
    }

    override fun onDestroy() {
        unregisterReceiver(usbDetached)
        current?.stop()
        if (app.connections.state.value.active) app.connections.update("Disconnected", false)
        scope.cancel()
        super.onDestroy()
    }

    private inner class Attempt(private val usb: UsbAccessory?, private val address: String?) : CarSessionEvents {
        private val closed = AtomicBoolean(false)
        val finished: Boolean get() = closed.get()
        private val failed = AtomicBoolean(false)
        private val usbConnector = usb?.let { UsbConnector(this@ConnectionService, it) }
        private val wireless = address?.let { WirelessConnector(this@ConnectionService, it, ::status, app.connections::log) }
        @Volatile private var link: CarLink? = null
        @Volatile private var session: CarSession? = null
        @Volatile private var encoder: VideoEncoder? = null
        @Volatile private var startedVideo = false
        @Volatile private var progress = SystemClock.elapsedRealtime()
        private var window: ProjectedWindow? = null
        @Volatile private var renderJob: Job? = null
        private val navigation = CarNavigation(realCar = true)
        private val clusterProjection = ClusterProjection(this@ConnectionService, scope, navigation) {
            runCatching { session?.wantClusterVideo(false) }
        }
        private var clusterDisplayMode: VideoMode? = null
        private var clusterDisplayFrames: VideoFrames? = null
        private val displaySettings = app.settings.state.value.carDisplay
        private var autoplayAttempted = false
        private var autoplayFocusRequested = false
        private var captureReady = false
        private var callObserver: Closeable? = null
        @Volatile private var carBluetooth: String? = address
        private var autoplayWatch: Job? = null
        private var audioDeviceWatcher: AudioDeviceCallback? = null
        private val buttons = CarButtons({ code -> navigation.mediaKey?.invoke(code) ?: app.media.key(code) }, {
            app.connections.log("Assistant button received (not implemented)")
        }, call = ::callKey, rotary = { navigation.rotary?.invoke(it) == true })
        val id = UUID.randomUUID().toString()
        private var audioSink: AudioSink? = null
        private var capture: PlaybackCapture? = null
        private var mediaWatch: Job? = null
        private var interruptedMedia: MediaSession.Token? = null
        private var driveHeartbeat: Job? = null
        private var pausedOnDisconnect = false
        private var userDisconnected = false
        private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
        private val compatibility = getSharedPreferences("head_unit_compatibility", MODE_PRIVATE)
        private val carKey = (address ?: runCatching { usb?.serial }.getOrNull())?.takeIf { it.isNotBlank() }?.let(::fingerprint)
        @Volatile private var videoCompatibilityKey = carKey
        private val discoveryKey = "full_discovery.${carKey ?: "usb_without_serial"}"
        private val fullDiscovery = compatibility.getBoolean(discoveryKey, false)
        private val discoveryRecorded = AtomicBoolean(false)
        private var audioGeneration = 0
        private var locationEnabled = false
        private val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Veloce:car-connection")

        fun prepare(intent: Intent? = null) {
            if (closed.get() || (intent != null && intent.getStringExtra("session") != id) || locationEnabled) return
            if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
            try {
                foreground(app.connections.state.value.detail, location = true)
                locationEnabled = true
                app.connections.log("Navigation location capability enabled for this drive")
            } catch (error: Exception) {
                app.connections.log("Navigation location could not start; open connection setup or allow background location: ${error.message}")
            }
        }

        private fun foreground(detail: String, sharing: Boolean = capture != null, location: Boolean = locationEnabled) {
            val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                (if (sharing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0) or
                (if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            startForeground(1, notification(detail, sharing), types)
        }

        @SuppressLint("WakelockTimeout")
        suspend fun execute() {
            status(if (usbConnector != null) "Opening USB projection" else "Starting wireless projection")
            try {
                callObserver = app.carCalls.observe()
                wakeLock.acquire()
                val tls = withContext(Dispatchers.IO) { app.connections.identity.tls() }
                withContext(Dispatchers.IO) {
                    val opened = usbConnector?.open() ?: checkNotNull(wireless).open()
                    link = opened
                    if (closed.get()) { opened.close(); return@withContext }
                    val forwarding = app.connections.state.value.forwarding
                    val active = CarSession(opened, tls, this@Attempt, forwarding,
                        discoveryIdentity = if (fullDiscovery) discoveryIdentity() else null,
                        recoverStaleCable = usbConnector != null,
                        pauseVideoOnFocusLoss = { videoCompatibilityKey?.let { compatibility.getBoolean("pause_video.$it", false) } == true },
                        allowVehicleLocation = ::vehicleLocationEnabled, videoPreference = displaySettings.quality)
                    session = active
                    phoneJob = scope.launch(Dispatchers.IO) {
                        combine(app.calls.active, app.calls.muted) { calls, muted ->
                            calls.map { call ->
                                val state = when {
                                    call.ringing -> 4
                                    call.state == android.telecom.Call.STATE_HOLDING -> 2
                                    muted && call.state == android.telecom.Call.STATE_ACTIVE -> 6
                                    call.state == android.telecom.Call.STATE_ACTIVE -> 1
                                    else -> 0
                                }
                                PhoneStatus(state, if (call.connectedAt > 0) (System.currentTimeMillis() - call.connectedAt).coerceAtLeast(0) / 1_000
                                    else 0, call.number, call.name)
                            }
                        }.collect { calls -> runCatching { active.updatePhoneStatus(calls) } }
                    }
                    clusterJob = scope.launch(Dispatchers.IO) {
                        combine(navigation.clusterTurn, app.notifications.navigation, app.settings.state) { turn, notice, settings ->
                            turn ?: notice?.takeIf { settings.phoneNavigation && it.title.isNotBlank() }?.let {
                                ch.broillet.veloce.protocol.ClusterTurn(it.title, it.text)
                            }
                        }.distinctUntilChanged().collect { turn ->
                            runCatching { active.updateCluster(turn) }.onFailure { app.connections.log("Could not publish a cluster update") }
                        }
                    }
                    clusterMapJob = scope.launch {
                        combine(navigation.clusterApp, app.settings.state) { map, settings -> map.takeIf { settings.clusterMaps } }
                            .distinctUntilChanged().collect { map ->
                                val frames = clusterDisplayFrames
                                if (frames != null && map != null) clusterProjection.display(clusterDisplayMode, frames, map)
                                if (map == null) {
                                    clusterDisplayMode = null
                                    clusterDisplayFrames = null
                                    clusterProjection.close()
                                }
                                withContext(Dispatchers.IO) { runCatching { active.wantClusterVideo(map != null) } }
                            }
                    }
                    app.connections.audio(if (forwarding) "Negotiating car audio" else "Bluetooth audio · select the real car in Android's media output settings", request = null, capturing = false)
                    if (closed.get()) { active.close(); return@withContext }
                    scope.launch {
                        while (isActive && !closed.get() && !startedVideo) {
                            delay(1000)
                            if (SystemClock.elapsedRealtime() - progress > 20_000) {
                                failure(IOException("Car setup timed out: ${app.connections.state.value.detail}"))
                                break
                            }
                        }
                    }
                    active.run()
                    if (!closed.get() && !pausedOnDisconnect && active.recentlyRestartedVideo) rememberVideoResumeFailure()
                }
            } catch (_: CancellationException) {
                // Service shutdown closes the transport before cancelling its coroutine.
            } catch (error: Exception) {
                failure(error)
            } finally {
                stop()
            }
        }

        override fun status(detail: String) {
            progress = SystemClock.elapsedRealtime()
            scope.launch {
                if (closed.get() || current !== this@Attempt) return@launch
                app.connections.update(detail, true)
                getSystemService(NotificationManager::class.java).notify(1, notification(detail))
            }
        }

        override fun diagnostic(detail: String) = app.connections.log(detail)

        override fun carBluetoothAddress(address: String) { carBluetooth = address }

        private fun vehicleLocationEnabled() = app.settings.state.value.vehicleGps &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        override fun vehicleData(data: VehicleData) {
            navigation.vehicle.value = if (vehicleLocationEnabled()) data else
                data.copy(supported = data.supported - VehicleSensor.LOCATION, location = null)
        }

        override fun headUnit(make: String, model: String, year: String, headUnitModel: String) {
            navigation.carModel.value = listOf(make, model, year)
            if (make.isBlank() && model.isBlank() && headUnitModel.isBlank()) return
            val description = listOf(make, model, year, headUnitModel).filter { it.isNotBlank() }.joinToString(" · ")
            if (videoCompatibilityKey == null) videoCompatibilityKey = fingerprint(description)
            app.connections.log("Head unit: $description")
        }

        @SuppressLint("MissingPermission")
        override fun pairedPhoneAddress(carAddress: String): String? {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                app.connections.log("Car Bluetooth identification requires Nearby devices access")
                return null
            }
            val bonded = runCatching {
                getSystemService(BluetoothManager::class.java).adapter?.bondedDevices?.any { it.address.equals(carAddress, true) }
            }.getOrNull() == true
            if (!bonded) {
                app.connections.log("If the car keeps its own screen, pair it with the phone over Bluetooth first")
                return null
            }
            return app.connections.phoneBluetoothAddress?.also { app.connections.log("Identifying the already-paired phone to the car") }
                ?: run { app.connections.log("Car may need the phone's Bluetooth address from Settings"); null }
        }

        private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { byte -> "%02x".format(byte) }

        override fun discoveryUnanswered() {
            if (!discoveryRecorded.compareAndSet(false, true) || closed.get()) return
            compatibility.edit().putBoolean(discoveryKey, !fullDiscovery).apply()
            app.connections.log("No reply to service discovery; the next connection will try the alternate request")
        }

        private fun discoveryIdentity(): DiscoveryIdentity {
            val icon = getDrawable(R.drawable.ic_veloce_mark) ?: return DiscoveryIdentity(Build.MODEL, emptyList())
            val images = listOf(48, 96, 144).map { size ->
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                try {
                    icon.setBounds(0, 0, size, size)
                    icon.draw(Canvas(bitmap))
                    ByteArrayOutputStream().use { output ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                        output.toByteArray()
                    }
                } finally { bitmap.recycle() }
            }
            return DiscoveryIdentity(Build.MODEL, images)
        }

        override fun audio(sink: AudioSink) { scope.launch {
            if (closed.get()) return@launch
            audioSink = sink
            app.connections.audio("Allow audio sharing to send media to the car · ${sink.mode.description}", request = id, capturing = false)
            getSystemService(NotificationManager::class.java).notify(1, notification("Tap to enable car audio"))
            requestSetup(id, audio = true)
        } }

        override fun audioFocus(state: Int) { scope.launch {
            if (closed.get() || capture == null) return@launch
            when (state) {
                3 -> { interruptedMedia = null; pauseMedia() }
                5 -> if (interruptedMedia == null) interruptedMedia = runCatching { app.media.pauseForCar() }.getOrNull()
                1, 2, 6 -> {
                    interruptedMedia?.let(app.media::resumeAfterCarInterruption)
                    interruptedMedia = null
                    maybeAutoplay()
                }
            }
            app.connections.audio(when (state) {
                1, 2, 6 -> "Forwarding media to the car"
                3 -> "Car audio interrupted · media paused"
                5 -> "Car audio temporarily interrupted"
                else -> "Car media audio ducked"
            })
        } }

        override fun audioError(detail: String) { scope.launch {
            if (closed.get()) return@launch
            stopAudio()
            audioSink = null
            app.connections.audio(detail, request = null, capturing = false)
        } }

        fun startAudio(intent: Intent) {
            if (closed.get() || intent.getStringExtra("session") != id || capture != null) return
            val sink = audioSink ?: return
            val result = IntentCompat.getParcelableExtra(intent, "consent", Intent::class.java) ?: return
            val generation = ++audioGeneration
            try {
                foreground("Sharing audio with the car", sharing = true)
                val sharing = PlaybackCapture(this@ConnectionService, sink,
                    { detail -> scope.launch { if (!closed.get() && audioGeneration == generation && capture != null) app.connections.audio(detail) } },
                    app.connections::log,
                    { owner, detail -> scope.launch { if (capture === owner) { stopAudio(); app.connections.audio(detail) } } },
                    ready = { scope.launch {
                        if (!closed.get() && audioGeneration == generation && capture != null) {
                            captureReady = true
                            maybeAutoplay()
                        }
                    } })
                capture = sharing
                app.connections.audio("Starting playback capture", capturing = true)
                sharing.start(intent.getIntExtra("result", 0), result)
                mediaWatch = scope.launch {
                    var playing = app.media.nowPlaying.value?.playing == true
                    app.media.nowPlaying.collect { track ->
                        val active = track?.playing == true
                        if (active && !playing) sink.resumeAfterSourceLoss()
                        playing = active
                    }
                }
            } catch (error: Exception) {
                stopAudio()
                app.connections.audio("Could not start audio: ${error.message}", capturing = false)
            }
        }

        fun stopAudio() {
            audioGeneration++
            captureReady = false
            autoplayFocusRequested = false
            mediaWatch?.cancel()
            mediaWatch = null
            interruptedMedia = null
            capture?.close()
            capture = null
            if (!closed.get()) {
                foreground(app.connections.state.value.detail, sharing = false)
                app.connections.audio("Audio sharing stopped", capturing = false)
            }
        }

        suspend fun disconnect() {
            userDisconnected = true
            pauseAtEndOfDrive()
            stopAudio()
            withContext(Dispatchers.IO) { runCatching { session?.disconnect() } }
            stop()
        }

        fun accessoryDetached(accessory: UsbAccessory) {
            if (usb == accessory) stop()
        }

        override fun video(mode: VideoMode) {
            renderJob = scope.launch {
                if (closed.get()) return@launch
                var unowned: VideoEncoder? = null
                try {
                    status("Preparing ${mode.width} × ${mode.height} car launcher")
                    val catalog = CarApps(this@ConnectionService)
                    val apps = kotlinx.coroutines.flow.MutableStateFlow(catalog.discover(
                        app.media.tracks.value.map { it.packageName }.toSet(), app.settings.state.value.manualApps))
                    withContext(Dispatchers.IO) {
                        unowned = VideoEncoder(mode, address != null, checkNotNull(session), ::failure,
                            { scope.launch { if (!closed.get() && navigation.projected) window?.redraw() } },
                            lowLoad = displaySettings.quality == VideoPreference.LOW_LOAD)
                    }
                    if (closed.get()) return@launch
                    val prepared = checkNotNull(unowned)
                    encoder = prepared
                    unowned = null
                    val power = getSystemService(PowerManager::class.java)
                    val listener = PowerManager.OnThermalStatusChangedListener { thermal ->
                        prepared.reduceBitrate(thermal >= PowerManager.THERMAL_STATUS_SEVERE)
                    }
                    runCatching {
                        power.addThermalStatusListener(mainExecutor, listener)
                        thermalListener = listener
                        listener.onThermalStatusChanged(power.currentThermalStatus)
                    }
                    app.connections.log("Video encoder: ${prepared.description}; density=${mode.density}, crop=${mode.cropX}x${mode.cropY}")
                    val spec = displaySettings.screen(mode)
                    window = ProjectedWindow(this@ConnectionService, prepared.surface, spec,
                        { navigation.back(::exit) }, navigation::home, buttons) { screen ->
                         val entries by apps.collectAsStateWithLifecycle()
                         CarLauncher(screen, entries, navigation, app.media, ::exit)
                    }
                    catalogJob = scope.launch {
                        combine(app.media.tracks, app.settings.state) { tracks, settings ->
                            tracks.map { it.packageName }.toSet() to settings.manualApps
                        }.distinctUntilChanged().collect { (packages, registered) -> apps.value = catalog.discover(packages, registered) }
                    }
                    prepared.start()
                    startedVideo = true
                    app.connections.projecting()
                    watchAutoplay()
                    if (address != null) driveHeartbeat = scope.launch {
                        while (isActive && !closed.get()) {
                            app.wirelessAuto.rememberDrive(address)
                            delay(30_000)
                        }
                    }
                    status("Projecting launcher · ${mode.width} × ${mode.height}")
                } catch (_: CancellationException) {
                    // A disconnect may arrive while the encoder is being prepared.
                } catch (error: Exception) { failure(error) }
                finally { withContext(NonCancellable + Dispatchers.IO) { unowned?.close() } }
            }
        }

        override fun focus(projected: Boolean, inputEnabled: Boolean) {
            scope.launch {
                if (closed.get()) return@launch
                navigation.projected = projected
                if (!inputEnabled) window?.cancelInput()
                if (projected) { encoder?.keyFrame(); window?.redraw() }
                status(if (projected) "Car display focus granted" else "Car display returned to native interface")
            }
        }

        private var catalogJob: Job? = null
        private var clusterJob: Job? = null
        private var clusterMapJob: Job? = null
        private var phoneJob: Job? = null

        override fun phoneButton() { scope.launch { if (!closed.get()) callKey(KeyEvent.KEYCODE_CALL) } }

        override fun clusterDisplay(mode: VideoMode?, frames: VideoFrames) { scope.launch {
            if (closed.get()) return@launch
            clusterDisplayMode = mode
            clusterDisplayFrames = frames.takeIf { mode != null }
            clusterProjection.display(mode, frames, navigation.clusterApp.value.takeIf { app.settings.state.value.clusterMaps })
        } }

        private fun callKey(code: Int) {
            navigation.callKey(code, app.carCalls) { navigation.mediaKey?.invoke(it) ?: app.media.key(it) }
        }

        override fun videoRefresh(mode: VideoMode) { scope.launch {
            if (closed.get()) return@launch
            window?.updateScreen(displaySettings.screen(mode))
            encoder?.keyFrame()
            window?.redraw()
        } }

        override fun input(report: Proto) { scope.launch {
            if (!closed.get()) try { window?.input(report) } catch (error: Exception) { failure(error) }
        } }

        override fun backgroundInput(report: Proto) { scope.launch {
            if (!closed.get()) try { buttons.backgroundInput(report) } catch (error: Exception) { failure(error) }
        } }

        private fun exit() {
            try { session?.exitToCar() } catch (error: Exception) { failure(error) }
        }

        override fun failure(error: Exception) {
            if (closed.get() || !failed.compareAndSet(false, true)) return
            if (session?.awaitingDiscovery == true) discoveryUnanswered()
            if (session?.recentlyRestartedVideo == true && error is IOException) rememberVideoResumeFailure()
            session?.close()
            scope.launch {
                if (current === this@Attempt) {
                    var cause: Throwable = error
                    while (cause.cause != null && cause.cause !== cause) cause = checkNotNull(cause.cause)
                    app.connections.update("Connection failed: ${cause.message ?: cause.javaClass.simpleName}", false, true)
                }
                stop()
            }
        }

        fun stop() {
            if (!closed.compareAndSet(false, true)) return
            driveHeartbeat?.cancel()
            address?.let(app.wirelessAuto::forgetDrive)
            pauseAtEndOfDrive()
            stopAudio()
            thermalListener?.let { getSystemService(PowerManager::class.java).removeThermalStatusListener(it) }
            thermalListener = null
            buttons.cancel()
            app.connections.audio("Audio disconnected", request = null, capturing = false)
            renderJob?.cancel()
            autoplayWatch?.cancel()
            audioDeviceWatcher?.let { getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }
            audioDeviceWatcher = null
            catalogJob?.cancel()
            clusterJob?.cancel()
            clusterMapJob?.cancel()
            phoneJob?.cancel()
            callObserver?.close()
            callObserver = null
            clusterProjection.close()
            session?.close()
            runCatching { link?.close() }
            usbConnector?.close()
            wireless?.close()
            runCatching { window?.close() }
            window = null
            runCatching { encoder?.close() }
            encoder = null
            if (wakeLock.isHeld) wakeLock.release()
        }

        private fun rememberVideoResumeFailure() {
            val key = videoCompatibilityKey ?: return
            if (compatibility.getBoolean("pause_video.$key", false)) return
            compatibility.edit().putBoolean("pause_video.$key", true).apply()
            app.connections.log("Car ended projection just after video resumed; next drive will keep the video stream open across focus changes")
        }

        private fun watchAutoplay() {
            if (!app.settings.state.value.autoplay) return
            autoplayWatch = scope.launch {
                combine(app.media.nowPlaying, app.carCalls.calls) { track, calls -> track to calls.isNotEmpty() }
                    .distinctUntilChanged().collect { maybeAutoplay() }
            }
            if (!app.connections.state.value.forwarding) {
                val callback = object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) = maybeAutoplay()
                }
                getSystemService(AudioManager::class.java).registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
                audioDeviceWatcher = callback
            }
        }

        private fun maybeAutoplay() {
            if (closed.get() || autoplayAttempted || !startedVideo || !app.settings.state.value.autoplay ||
                app.calls.active.value.isNotEmpty() || app.carCalls.calls.value.isNotEmpty()) return
            val active = app.media.nowPlaying.value
            if (active?.playing == true) { autoplayAttempted = true; return }
            val playAction = android.media.session.PlaybackState.ACTION_PLAY
            val controlsPlayback = active?.supports(playAction) == true
            if (app.connections.state.value.forwarding) {
                val sink = audioSink ?: return
                if (!captureReady) return
                if (controlsPlayback && !sink.readyForMedia) {
                    if (!autoplayFocusRequested) {
                        autoplayFocusRequested = true
                        runCatching { sink.playing(true) }.onFailure { app.connections.log("Could not request audio focus for autoplay") }
                    }
                    return
                }
            } else if (!carIsMediaOutput()) return
            autoplayAttempted = true
            if (controlsPlayback && app.media.control(playAction, active?.packageName)) return
            if (autoplayFocusRequested) {
                autoplayFocusRequested = false
                runCatching { audioSink?.playing(false) }
            }
            runCatching { app.media.resumeLast() }.onFailure {
                app.connections.log("Could not resume Android’s last audio app: ${it.javaClass.simpleName}")
            }
        }

        private fun carIsMediaOutput(): Boolean {
            val address = carBluetooth ?: return false
            if (Build.VERSION.SDK_INT < 33) return false
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            return getSystemService(AudioManager::class.java).getAudioDevicesForAttributes(attributes).any { device ->
                device.address.equals(address, true) && device.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)
            }
        }

        private fun pauseAtEndOfDrive() {
            if (pausedOnDisconnect || (!startedVideo && capture == null)) return
            pausedOnDisconnect = true
            val player = pauseMedia()
            if (!userDisconnected && player != null) {
                val connections = app.connections
                app.media.pauseIfPlaybackReturns(player) { !connections.state.value.active }
            }
        }

        private fun pauseMedia(): MediaSession.Token? = runCatching {
            val player = app.media.pauseForCar()
            if (player == null && !app.media.isConnected.value) {
                val manager = getSystemService(AudioManager::class.java)
                if (manager.isMusicActive) {
                    manager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                    manager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
                }
            }
            player
        }.onFailure { app.connections.log("Could not pause media after car audio ended") }.getOrNull()
    }
}
