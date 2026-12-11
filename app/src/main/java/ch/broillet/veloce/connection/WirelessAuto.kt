package ch.broillet.veloce.connection

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import androidx.annotation.RequiresApi
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class WirelessAuto(private val context: Context, private val connections: Connections) {
    private val preferences = context.getSharedPreferences("wireless_auto", Context.MODE_PRIVATE)
    private val approved = MutableStateFlow(preferences.getStringSet("cars", null)?.toSet() ?: if (preferences.getBoolean("enabled", false)) {
        setOfNotNull(preferences.getString("address", null) ?: connections.lastWireless)
    } else emptySet())
    val cars = approved.asStateFlow()
    private val mutable = MutableStateFlow(approved.value.isNotEmpty())
    val enabled = mutable.asStateFlow()
    private val manager get() = context.getSystemService(CompanionDeviceManager::class.java)
    private val lastAttempt = mutableMapOf<String, Long>()
    private var liveAddress: String? = null

    private fun save(cars: Set<String>) {
        val canonical = cars.mapTo(mutableSetOf()) { it.uppercase(Locale.ROOT) }
        preferences.edit { putStringSet("cars", canonical); remove("address"); remove("enabled") }
        approved.value = canonical
        mutable.value = canonical.isNotEmpty()
    }

    fun restore() {
        if (!enabled.value) return
        try {
            val active = associations().mapNotNull { (address, id) ->
                address.takeIf { it in approved.value }?.also { observe(address, id) }
            }
            if (active.size != approved.value.size) connections.log("A saved car needs companion approval again")
            save(active.toSet())
        } catch (error: Exception) { connections.log("Could not restore wireless auto-connect: ${error.message}") }
    }

    @Suppress("DEPRECATION")
    fun enable(address: String, approve: (IntentSender) -> Unit) {
        try {
            check(context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) { "Companion device setup is unavailable" }
            val canonical = address.uppercase(Locale.ROOT)
            val existing = associations()
            if (canonical in existing) { associated(canonical); return }
            val request = AssociationRequest.Builder().setSingleDevice(true)
                .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build()).build()
            if (Build.VERSION.SDK_INT >= 33) requestAssociation(request, approve)
            else manager.associate(request, object : CompanionDeviceManager.Callback() {
                override fun onDeviceFound(chooserLauncher: IntentSender) = approve(chooserLauncher)
                override fun onFailure(error: CharSequence?) { connections.log("Wireless auto-connect setup: $error") }
            }, Handler(Looper.getMainLooper()))
        } catch (error: Exception) { connections.log("Wireless auto-connect setup failed: ${error.message}") }
    }

    @RequiresApi(33)
    private fun requestAssociation(request: AssociationRequest, approve: (IntentSender) -> Unit) {
        manager.associate(request, context.mainExecutor, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(sender: IntentSender) = approve(sender)
            override fun onAssociationCreated(info: AssociationInfo) {
                info.deviceMacAddress?.toString()?.let(::associated)
            }
            override fun onFailure(error: CharSequence?) { connections.log("Wireless auto-connect setup: $error") }
        })
    }

    fun associated(address: String) {
        val canonical = address.uppercase(Locale.ROOT)
        try {
            if (canonical in approved.value) return
            val available = associations()
            if (canonical !in available) return
            observe(canonical, available[canonical])
            save(approved.value + canonical)
        } catch (error: Exception) { connections.log("Could not observe the wireless device: ${error.message}") }
    }

    @Suppress("DEPRECATION")
    private fun associations(): Map<String, Int?> = if (Build.VERSION.SDK_INT >= 33) {
        manager.myAssociations.mapNotNull { info -> info.deviceMacAddress?.toString()?.uppercase(Locale.ROOT)?.let { it to info.id } }.toMap()
    } else manager.associations.associate { it.uppercase(Locale.ROOT) to null }

    @Suppress("DEPRECATION")
    private fun observe(address: String, id: Int?) {
        if (Build.VERSION.SDK_INT >= 36) manager.startObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(checkNotNull(id)).build())
        else manager.startObservingDevicePresence(address)
    }

    @Suppress("DEPRECATION")
    fun disable(address: String) {
        val canonical = address.uppercase(Locale.ROOT)
        save(approved.value - canonical)
        forgetDrive(canonical)
        lastAttempt.remove(canonical)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) associations()[canonical]?.let { manager.disassociate(it) }
            else manager.disassociate(canonical)
        }.onFailure { connections.log("Could not remove companion approval") }
    }

    fun rememberDrive(address: String) {
        if (address.uppercase(Locale.ROOT) !in approved.value) return
        liveAddress = address
        preferences.edit {
            putString("live_address", address)
            putLong("live_at", SystemClock.elapsedRealtime())
            putInt("live_boot", bootCount())
        }
    }

    fun forgetDrive(address: String) {
        if (!address.equals(liveAddress, true)) return
        liveAddress = null
        clearDriveRecord()
    }

    fun recoverDrive() {
        if (!enabled.value || liveAddress != null || connections.state.value.active) return
        val previous = preferences.getString("live_address", null) ?: return
        val age = SystemClock.elapsedRealtime() - preferences.getLong("live_at", -90_001)
        val sameBoot = preferences.getInt("live_boot", -1) == bootCount()
        clearDriveRecord()
        if (!sameBoot || age !in 0..90_000 || previous.uppercase(Locale.ROOT) !in approved.value) return
        if (runCatching { previous.uppercase(Locale.ROOT) !in associations() }.getOrDefault(true)) return
        connections.log("Recovering a recently interrupted wireless projection")
        appeared(previous)
    }

    private fun clearDriveRecord() = preferences.edit {
        remove("live_address"); remove("live_at"); remove("live_boot")
    }

    private fun bootCount() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    fun appeared(address: String) {
        val canonical = address.uppercase(Locale.ROOT)
        if (canonical !in approved.value || !connections.options.value.wireless || connections.state.value.active) return
        val now = SystemClock.elapsedRealtime()
        if (lastAttempt[canonical]?.let { now - it < 10_000 } == true) return
        lastAttempt[canonical] = now
        runCatching {
            val cable = connections.preferredCable()
            if (cable != null) {
                connections.log("Cable available · using preferred connection")
                connections.usb(cable)
            } else {
                connections.log("Saved car detected · starting wireless automatically")
                connections.wireless(canonical)
            }
        }
            .onFailure { connections.log("Could not start wireless automatically: ${it.message}") }
    }
}
