package ch.broillet.veloce.connection

import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import ch.broillet.veloce.VeloceApplication
import androidx.annotation.RequiresApi

class CarPresenceService : CompanionDeviceService() {
    override fun onCreate() {
        super.onCreate()
        (application as VeloceApplication).wirelessAuto.recoverDrive()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        (application as VeloceApplication).wirelessAuto.appeared(address)
    }

    @RequiresApi(33)
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(info: AssociationInfo) {
        info.deviceMacAddress?.toString()?.let { (application as VeloceApplication).wirelessAuto.appeared(it) }
    }

    @RequiresApi(36)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (event.event != DevicePresenceEvent.EVENT_BT_CONNECTED && event.event != DevicePresenceEvent.EVENT_BLE_APPEARED) return
        val info = getSystemService(CompanionDeviceManager::class.java).myAssociations.firstOrNull { it.id == event.associationId } ?: return
        info.deviceMacAddress?.toString()?.let { (application as VeloceApplication).wirelessAuto.appeared(it) }
    }
}
