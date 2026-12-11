@file:Suppress("RestrictedApi")

package ch.broillet.veloce.hosting

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import androidx.car.app.hardware.ICarHardwareResultTypes.*
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.protocol.VehicleData
import ch.broillet.veloce.protocol.VehicleSensor

internal fun hardwareReading(type: Int, data: VehicleData, model: List<String>, context: Context, packageName: String): Any? {
    fun permitted(permission: String) = context.packageManager.checkPermission(permission, packageName) == PackageManager.PERMISSION_GRANTED
    fun <T> value(reading: T?, available: Boolean = true): CarValue<T> = CarValue(reading, SystemClock.elapsedRealtime(),
        when {
            !available -> CarValue.STATUS_UNIMPLEMENTED
            reading == null -> CarValue.STATUS_UNAVAILABLE
            else -> CarValue.STATUS_SUCCESS
        })
    return when (type) {
        TYPE_INFO_MODEL -> Model.Builder()
            .setManufacturer(value(model.getOrNull(0)?.takeIf(String::isNotBlank)))
            .setName(value(model.getOrNull(1)?.takeIf(String::isNotBlank)))
            .setYear(value(model.getOrNull(2)?.toIntOrNull())).build()
        TYPE_INFO_SPEED -> Speed.Builder().setRawSpeedMetersPerSecond(value(data.liveSpeed(System.nanoTime())
            .takeIf { permitted("com.google.android.gms.permission.CAR_SPEED") }, VehicleSensor.SPEED in data.supported)).build()
        TYPE_INFO_ENERGY_LEVEL -> {
            val visible = permitted("com.google.android.gms.permission.CAR_FUEL")
            val offered = VehicleSensor.FUEL in data.supported
            val level = value(data.fuelPercent?.toFloat().takeIf { visible }, offered)
            EnergyLevel.Builder().apply {
                if (data.batteryOnly) setBatteryPercent(level) else setFuelPercent(level)
            }
                .setRangeRemainingMeters(value(data.rangeMeters?.toFloat().takeIf { visible }, offered))
                .setEnergyIsLow(value(data.lowFuel.takeIf { visible }, offered)).build()
        }
        TYPE_SENSOR_COMPASS -> Compass(value(data.orientations, VehicleSensor.COMPASS in data.supported))
        TYPE_SENSOR_CAR_LOCATION -> {
            val enabled = (context as? VeloceApplication)?.settings?.state?.value?.vehicleGps == true
            val location = data.location?.takeIf {
                enabled && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                    permitted(Manifest.permission.ACCESS_FINE_LOCATION)
            }?.let {
                Location("car").apply {
                    latitude = it.latitude
                    longitude = it.longitude
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                    it.accuracyMeters?.let { measured -> accuracy = measured }
                }
            }
            CarHardwareLocation(value(location, enabled && VehicleSensor.LOCATION in data.supported))
        }
        else -> null
    }
}
