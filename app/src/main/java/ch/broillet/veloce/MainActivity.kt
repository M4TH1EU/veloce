package ch.broillet.veloce

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.net.Uri
import android.net.wifi.WifiManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.connection.ConnectionSetupActivity
import ch.broillet.veloce.connection.ConnectionService
import ch.broillet.veloce.connection.ConnectionPriority
import ch.broillet.veloce.audio.AudioRoutes
import ch.broillet.veloce.ui.VeloceApp
import ch.broillet.veloce.ui.VeloceTheme
import ch.broillet.veloce.ui.PairedCar
import ch.broillet.veloce.ui.PairedCarSheet

class MainActivity : ComponentActivity() {
    private val model by viewModels<HomeModel>()
    private val usb get() = getSystemService(UsbManager::class.java)
    private val usbPermissionAction get() = "$packageName.USB_PERMISSION"
    private var audioRoutes: AudioRoutes? = null
    private var wirelessCars by mutableStateOf<List<PairedCar>?>(null)
    private var managingCars by mutableStateOf(false)
    private var pendingApproval: String? = null
    private val companionApproval = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == RESULT_OK) pendingApproval?.let(model.wirelessAuto::associated)
        pendingApproval = null
    }
    private val wirelessPermissions get() = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        else add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (wirelessPermissions.all { permission -> checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }) chooseCar()
        else {
            if (model.connections.state.value.active) model.connections.log("Wireless permission not granted")
            else model.connections.update("Wireless needs Bluetooth, nearby Wi-Fi, and local network access", false, true)
            if (wirelessPermissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED &&
                    !shouldShowRequestPermissionRationale(it) }) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
        }
    }
    private val usbEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == usbPermissionAction) {
                val accessory = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                if (accessory != null && attachedCar(accessory) && usb.hasPermission(accessory)) model.connections.usb(accessory)
                else if (!model.connections.state.value.active) {
                    model.connections.update("USB accessory permission denied or accessory disconnected", false, true)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingApproval = savedInstanceState?.getString("pending_car_approval")
        managingCars = savedInstanceState?.getBoolean("manage_cars") ?: false
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        ContextCompat.registerReceiver(this, usbEvents, IntentFilter(usbPermissionAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (savedInstanceState == null) handleAccessory(intent)
        setContent {
            val settings by model.settings.state.collectAsStateWithLifecycle()
            VeloceTheme(settings) {
                val light = MaterialTheme.colorScheme.background.luminance() > .5f
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = light
                        isAppearanceLightNavigationBars = light
                    }
                }
                VeloceApp(model, ::connectUsb, ::connectWireless, ::openMediaAccess, ::shareDiagnostics,
                    ::requestAudio, { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, { connectWireless(manage = true) })
                wirelessCars?.let { cars ->
                    val approved by model.wirelessAuto.cars.collectAsStateWithLifecycle()
                    PairedCarSheet(cars, { wirelessCars = null }, approved.takeIf { managingCars }) { car ->
                        if (managingCars) {
                            if (approved.any { it.equals(car.address, true) }) model.wirelessAuto.disable(car.address)
                            else model.wirelessAuto.enable(car.address) {
                                pendingApproval = car.address
                                companionApproval.launch(IntentSenderRequest.Builder(it).build())
                            }
                        } else {
                            wirelessCars = null
                            model.connections.wireless(car.address)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAccessory(intent)
    }

    private fun handleAccessory(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED) {
            val accessory = runCatching { IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java) }.getOrNull()
            accessory?.let {
                val options = model.connections.options.value
                val wireless = model.connections.lastWireless
                val approved = model.wirelessAuto.cars.value
                if (options.wireless && options.priority == ConnectionPriority.WIRELESS && wireless in approved &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                    isCarConnected(wireless)) model.wirelessAuto.appeared(checkNotNull(wireless))
                else requestUsb(it)
            }
        }
    }

    private fun connectUsb() {
        val accessory = usb.accessoryList?.firstOrNull(::carAccessory)
        if (accessory != null) requestUsb(accessory)
        else if (!model.connections.state.value.active) {
            model.connections.update("Plug into the car's Android Auto USB port and select Veloce in Android's accessory chooser", false)
        }
    }

    private fun carAccessory(accessory: UsbAccessory) = accessory.manufacturer == "Android" &&
        accessory.model in listOf("Android Auto", "Android Open Automotive Protocol")

    private fun attachedCar(accessory: UsbAccessory) = carAccessory(accessory) && usb.accessoryList?.contains(accessory) == true

    private fun requestUsb(accessory: UsbAccessory) {
        if (!model.connections.options.value.cable || !attachedCar(accessory)) return
        if (!model.connections.state.value.identityReady) {
            model.connections.update("Set up the certificate, then reconnect the USB cable", false)
        } else if (usb.hasPermission(accessory)) model.connections.usb(accessory)
        else usb.requestPermission(accessory, PendingIntent.getBroadcast(this, 0,
            Intent(usbPermissionAction).setPackage(packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    private fun connectWireless() = connectWireless(manage = false)

    private fun connectWireless(manage: Boolean) {
        if (!model.connections.options.value.wireless) return
        managingCars = manage
        val optional = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            else add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        permissions.launch((wirelessPermissions + optional).toTypedArray())
    }

    @SuppressLint("MissingPermission")
    private fun isCarConnected(address: String?): Boolean = runCatching {
        val manager = getSystemService(BluetoothManager::class.java)
        manager.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT).any { it.address.equals(address, true) } ||
            getSystemService(android.media.AudioManager::class.java).getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                .any { it.address.equals(address, true) && it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
    }.getOrDefault(false)

    private fun requestAudio() {
        val state = model.connections.state.value
        val session = state.audioRequest ?: return
        if (!state.active || state.audioCapturing) return
        startActivity(ConnectionSetupActivity.intent(this, session))
    }

    @SuppressLint("MissingPermission")
    private fun chooseCar() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        if (adapter?.isEnabled != true) {
            if (!model.connections.state.value.active) model.connections.update("Turn on Bluetooth before connecting", false, true)
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return
        }
        if (!managingCars && !getSystemService(WifiManager::class.java).isWifiEnabled) {
            if (!model.connections.state.value.active) model.connections.update("Turn on Wi-Fi, then retry wireless projection", false, true)
            startActivity(Intent(Settings.Panel.ACTION_WIFI))
            return
        }
        val cars = adapter.bondedDevices.map { PairedCar(it.alias ?: it.name ?: "Paired car", it.address) }.sortedBy { it.name }
        if (cars.isEmpty()) {
            model.connections.update("Pair the phone with your car in Android's Bluetooth settings first", false)
            return
        }
        wirelessCars = cars
    }

    private fun openMediaAccess() {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
            putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, model.media.listener.flattenToString())
        })
    }

    private fun shareDiagnostics() {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, model.connections.diagnostics()), getString(R.string.share_diagnostics)))
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
        (application as VeloceApplication).carCalls.refreshPermissions()
        model.connections.state.value.sessionId?.let { session ->
            startService(Intent(this, ConnectionService::class.java).setAction("prepare").putExtra("session", session))
        }
        audioRoutes = AudioRoutes(this, model.connections::audioRoute)
    }
    override fun onPause() { audioRoutes?.close(); audioRoutes = null; super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pending_car_approval", pendingApproval)
        outState.putBoolean("manage_cars", managingCars)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() { unregisterReceiver(usbEvents); super.onDestroy() }
}
