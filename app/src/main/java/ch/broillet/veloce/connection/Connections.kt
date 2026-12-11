package ch.broillet.veloce.connection

import android.content.Context
import android.content.Intent
import android.bluetooth.BluetoothAdapter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import android.util.AtomicFile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.security.MessageDigest

enum class ConnectionPriority { CABLE, WIRELESS }

data class ConnectionOptions(val cable: Boolean = true, val wireless: Boolean = true, val priority: ConnectionPriority = ConnectionPriority.CABLE)

data class ConnectionState(
    val active: Boolean = false,
    val sessionId: String? = null,
    val projecting: Boolean = false,
    val detail: String = "Plug in or go wireless. Your launcher is ready for the road.",
    val identityReady: Boolean = false,
    val preparing: Boolean = false,
    val error: Boolean = false,
    val audioDetail: String = "Audio through the car connection",
    val audioRequest: String? = null,
    val audioCapturing: Boolean = false,
    val audioRoute: String = "",
    val forwarding: Boolean = true,
    val route: String? = null,
    val lastCarKey: String? = null,
    val carAudioOverride: Boolean? = null,
)

class Connections(private val context: Context) {
    val identity = IdentityStore(context)
    private val preferences = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(ConnectionState(identityReady = identity.exists,
        lastCarKey = preferences.getString("last_car", null), carAudioOverride = carAudio(preferences.getString("last_car", null))))
    val state = mutable.asStateFlow()
    private val audioMode = MutableStateFlow(preferences.getBoolean("forward_audio", true))
    val forwardAudio = audioMode.asStateFlow()
    private val optionsState = MutableStateFlow(ConnectionOptions(preferences.getBoolean("cable_enabled", true),
        preferences.getBoolean("wireless_enabled", true),
        if (preferences.getBoolean("prefer_wireless", false)) ConnectionPriority.WIRELESS else ConnectionPriority.CABLE))
    val options = optionsState.asStateFlow()
    private val keepLogs = MutableStateFlow(preferences.getBoolean("persist_logs", true))
    val persistLogs = keepLogs.asStateFlow()
    private val lines = ArrayDeque<String>()
    private val logTime = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val logFile = AtomicFile(context.noBackupFilesDir.resolve("connection-log.txt"))
    private var previousLog: String? = null
    private val logWriter by lazy { Executors.newSingleThreadScheduledExecutor() }
    private var logPending = false

    fun update(detail: String, active: Boolean, error: Boolean = false) {
        log(detail)
        mutable.update { it.copy(detail = detail, active = active, sessionId = it.sessionId.takeIf { active },
            projecting = active && it.projecting, error = error) }
    }

    fun begin(sessionId: String, usb: UsbAccessory? = null, address: String? = null): Boolean = synchronized(identityChangeLock) {
        if (state.value.preparing) return false
        val key = carKey(usb, address)
        val override = carAudio(key)
        preferences.edit { putString("last_car", key) }
        mutable.update { it.copy(active = true, sessionId = sessionId, projecting = false, error = false,
            audioRequest = null, audioCapturing = false, route = if (usb != null) "USB" else "Bluetooth → Wi-Fi",
            lastCarKey = key, carAudioOverride = override, forwarding = override ?: forwardAudio.value) }
        true
    }

    fun projecting() { mutable.update { it.copy(projecting = true) } }

    fun prepare() = changeIdentity("Default car certificate installed") { identity.installDefault() }

    fun importIdentity(uri: Uri, password: CharArray) = changeIdentity("Personal projection identity installed") {
        identity.importPkcs12(uri, password)
    }

    fun importIdentity(url: String, password: CharArray) = changeIdentity("Personal projection identity installed") {
        identity.importHttps(url, password)
    }

    fun importIdentity(certificate: Uri, key: Uri) = changeIdentity("Personal projection identity installed") {
        identity.importCertificate(certificate, key)
    }

    fun removeIdentity() = changeIdentity("Projection identity removed") { identity.remove() }

    private fun changeIdentity(success: String, action: () -> Unit) {
        synchronized(identityChangeLock) {
            if (state.value.active || state.value.preparing) return
            mutable.update { it.copy(preparing = true, error = false) }
        }
        try {
            action()
            mutable.update { it.copy(identityReady = identity.exists, preparing = false, detail = success) }
            log(success)
        } catch (error: Exception) {
            mutable.update { it.copy(preparing = false, error = true,
                detail = "Could not change the projection identity. Check the file, password, or HTTPS address and try again.") }
            log("Certificate setup failed: ${error.javaClass.simpleName}")
        }
    }

    private val identityChangeLock = Any()
    fun usb(accessory: UsbAccessory) {
        if (options.value.cable) start(Intent(context, ConnectionService::class.java).putExtra("usb", accessory))
    }
    val lastWireless: String? get() = preferences.getString("wireless", null)
    val phoneBluetoothAddress: String? get() = preferences.getString("phone_bluetooth_address", null)

    fun savePhoneBluetoothAddress(value: String): Boolean {
        val address = value.trim().uppercase(Locale.ROOT)
        if (address.isNotEmpty() && (!BluetoothAdapter.checkBluetoothAddress(address) ||
                address in setOf("00:00:00:00:00:00", "02:00:00:00:00:00", "FF:FF:FF:FF:FF:FF"))) return false
        preferences.edit { putString("phone_bluetooth_address", address.ifEmpty { null }) }
        return true
    }

    fun wireless(address: String) {
        if (!options.value.wireless) return
        val canonical = address.uppercase(Locale.ROOT)
        preferences.edit { putString("wireless", canonical) }
        start(Intent(context, ConnectionService::class.java).putExtra("wireless", canonical))
    }
    fun disconnect() { context.startService(Intent(context, ConnectionService::class.java).setAction("disconnect")) }
    fun stopAudio() { context.startService(Intent(context, ConnectionService::class.java).setAction("audio-stop")) }

    fun setForwardAudio(value: Boolean) {
        if (state.value.active) return
        audioMode.value = value
        preferences.edit { putBoolean("forward_audio", value) }
    }

    private fun carAudio(key: String?): Boolean? = key?.let {
        val name = "audio.$it"
        if (preferences.contains(name)) preferences.getBoolean(name, true) else null
    }

    fun setCarAudio(value: Boolean?) {
        val key = state.value.lastCarKey ?: return
        if (state.value.active) return
        preferences.edit { if (value == null) remove("audio.$key") else putBoolean("audio.$key", value) }
        mutable.update { it.copy(carAudioOverride = value, forwarding = value ?: forwardAudio.value) }
    }

    fun resetAudioModes() {
        if (state.value.active) return
        preferences.edit { preferences.all.keys.filter { it.startsWith("audio.") }.forEach { remove(it) } }
        setForwardAudio(true)
        mutable.update { it.copy(carAudioOverride = null, forwarding = true) }
    }

    fun updateOptions(transform: (ConnectionOptions) -> ConnectionOptions) {
        val next = transform(options.value)
        preferences.edit {
            putBoolean("cable_enabled", next.cable)
            putBoolean("wireless_enabled", next.wireless)
            putBoolean("prefer_wireless", next.priority == ConnectionPriority.WIRELESS)
        }
        optionsState.value = next
    }

    fun preferredCable(): UsbAccessory? {
        if (!options.value.cable || options.value.priority != ConnectionPriority.CABLE) return null
        val usb = context.getSystemService(UsbManager::class.java)
        return usb.accessoryList?.firstOrNull { usb.hasPermission(it) && it.manufacturer == "Android" &&
            it.model in listOf("Android Auto", "Android Open Automotive Protocol") }
    }

    private fun carKey(usb: UsbAccessory?, address: String?): String? {
        val id = address?.let { "wifi:$it" } ?: runCatching {
            usb?.serial?.takeIf(String::isNotBlank)?.let { "usb:$it" }
        }.getOrNull()
        return id?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte -> "%02x".format(byte) } }
    }

    fun audio(detail: String, request: String? = state.value.audioRequest, capturing: Boolean = state.value.audioCapturing) {
        log(detail)
        mutable.update { it.copy(audioDetail = detail, audioRequest = request, audioCapturing = capturing) }
    }

    fun audioRoute(detail: String) {
        if (state.value.audioRoute == detail) return
        log(detail)
        mutable.update { it.copy(audioRoute = detail) }
    }

    private fun start(intent: Intent) {
        if (state.value.active || state.value.preparing) return
        if (!identity.exists) { update("Set up the car certificate before connecting", false, true); return }
        context.startForegroundService(intent)
    }

    @Synchronized fun log(message: String) {
        val safe = redact(message.lineSequence().firstOrNull().orEmpty()).take(480)
        Log.i("Veloce", safe)
        if (lines.size == 200) lines.removeFirst()
        lines.addLast("${LocalTime.now().format(logTime)} $safe")
        if (keepLogs.value && !logPending) {
            logPending = true
            logWriter.schedule(::saveLog, 1, TimeUnit.SECONDS)
        }
    }

    @Synchronized private fun saveLog() {
        logPending = false
        if (!keepLogs.value) return
        readPreviousLog()
        val snapshot = lines.joinToString("\n")
        runCatching {
            val stream = logFile.startWrite()
            try {
                stream.write(snapshot.toByteArray())
                logFile.finishWrite(stream)
            } catch (error: Exception) {
                logFile.failWrite(stream)
                throw error
            }
        }
    }

    @Synchronized fun diagnostics(): String = buildString {
        val previous = readPreviousLog()
        if (previous.isNotBlank()) appendLine("Previous run:\n$previous\n")
        if (lines.isNotEmpty()) append("Current run:\n${lines.joinToString("\n")}")
    }.ifBlank { "No connection attempts yet." }

    private fun readPreviousLog(): String = previousLog ?: runCatching {
        logFile.openRead().bufferedReader().use { redact(it.readText()) }
    }.getOrDefault("").also { previousLog = it }

    @Synchronized fun clearLogs() {
        lines.clear()
        previousLog = ""
        logFile.delete()
    }

    @Synchronized fun setPersistLogs(value: Boolean) {
        preferences.edit { putBoolean("persist_logs", value) }
        keepLogs.value = value
        if (!value) {
            previousLog = ""
            logFile.delete()
        }
    }

    private fun redact(message: String) = PRIVATE_NETWORK_ID.replace(message, "[network address]")

    private companion object {
        val PRIVATE_NETWORK_ID = Regex("(?i)(?:\\b[0-9a-f]{2}:){5}[0-9a-f]{2}\\b|\\b(?:[0-9]{1,3}\\.){3}[0-9]{1,3}\\b")
    }
}
