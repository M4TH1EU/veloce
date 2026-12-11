package ch.broillet.veloce.protocol

data class VehicleLocation(val latitude: Double, val longitude: Double, val accuracyMeters: Float?)

data class VehicleData(
    val supported: Set<VehicleSensor> = emptySet(),
    val speedMetersPerSecond: Float? = null,
    val speedUpdatedAtNanos: Long = 0,
    val bearingDegrees: Float? = null,
    val orientations: List<Float>? = null,
    val fuelPercent: Int? = null,
    val batteryOnly: Boolean = false,
    val rangeMeters: Int? = null,
    val lowFuel: Boolean? = null,
    val night: Boolean? = null,
    val location: VehicleLocation? = null,
) {
    fun liveSpeed(nowNanos: Long): Float? = speedMetersPerSecond?.takeIf {
        nowNanos - speedUpdatedAtNanos in 0..5_000_000_000L
    }

    internal fun update(batch: Proto): VehicleData {
        var next = this
        for (sensor in supported) {
            val sample = batch.messages(sensor.id).lastOrNull() ?: continue
            next = when (sensor) {
                VehicleSensor.SPEED -> next.copy(speedMetersPerSecond = sample.reading(1, 0..150_000)?.div(1_000f),
                    speedUpdatedAtNanos = System.nanoTime())
                VehicleSensor.COMPASS -> {
                    val bearing = sample.reading(1, 0..359_999_999)?.div(1_000_000f)
                    val pitch = sample.reading(2, -180_000_000..180_000_000)?.div(1_000_000f)
                    val roll = sample.reading(3, -180_000_000..180_000_000)?.div(1_000_000f)
                    next.copy(bearingDegrees = bearing, orientations = if (bearing != null && pitch != null && roll != null)
                        listOf(bearing, pitch, roll) else null)
                }
                VehicleSensor.FUEL -> next.copy(fuelPercent = sample.reading(1, 0..100),
                    rangeMeters = sample.reading(2, 0..10_000)?.times(1_000), lowFuel = sample.flag(3))
                VehicleSensor.NIGHT -> next.copy(night = sample.flag(1))
                VehicleSensor.LOCATION -> {
                    val latitude = sample.reading(2, -900_000_000..900_000_000)
                    val longitude = sample.reading(3, -1_800_000_000..1_800_000_000)
                    next.copy(location = if (latitude == null || longitude == null) null else
                        VehicleLocation(latitude / 1e7, longitude / 1e7, sample.reading(4, 0..Int.MAX_VALUE)?.div(1_000f)))
                }
            }
        }
        return next
    }

    private fun Proto.reading(field: Int, range: IntRange): Int? =
        number(field, Long.MIN_VALUE).takeIf { it in range.first.toLong()..range.last.toLong() }?.toInt()

    private fun Proto.flag(field: Int): Boolean? = reading(field, 0..1)?.let { it != 0 }
}

enum class VehicleSensor(internal val id: Int) {
    LOCATION(1), COMPASS(2), SPEED(3), FUEL(6), NIGHT(10)
}
