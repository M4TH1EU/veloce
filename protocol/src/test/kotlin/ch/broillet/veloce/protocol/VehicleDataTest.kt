package ch.broillet.veloce.protocol

import org.junit.Assert.*
import org.junit.Test

class VehicleDataTest {
    @Test fun `only requested sensors are accepted and zero readings remain valid`() {
        val offered = setOf(VehicleSensor.SPEED, VehicleSensor.NIGHT, VehicleSensor.FUEL)
        val sample = Proto(Proto.build {
            bytes(1, Proto.build { number(2, -328_800_000); number(3, 1512_090_000) })
            bytes(3, Proto.build { number(1, 23_000) })
            bytes(3, Proto.build { number(1, 0) })
            bytes(6, Proto.build { number(1, 0); number(2, 120); number(3, 1) })
            bytes(10, Proto.build { number(1, 0) })
        })
        val data = VehicleData(supported = offered).update(sample)
        assertEquals(0f, data.speedMetersPerSecond)
        assertEquals(0, data.fuelPercent)
        assertEquals(120_000, data.rangeMeters)
        assertEquals(true, data.lowFuel)
        assertEquals(false, data.night)
        assertNull(data.location)
        assertNull(data.bearingDegrees)
    }

    @Test fun `vehicle GPS handles signed coordinates and invalid readings`() {
        val vehicle = VehicleData(supported = setOf(VehicleSensor.LOCATION, VehicleSensor.SPEED, VehicleSensor.FUEL))
        val data = vehicle.update(Proto(Proto.build {
            bytes(1, Proto.build { number(2, -338_688_000); number(3, 1_512_093_000); number(4, 2_500) })
            bytes(3, Proto.build { number(1, -1) })
            bytes(6, Proto.build { number(1, -1) })
        }))
        assertEquals(VehicleLocation(-33.8688, 151.2093, 2.5f), data.location)
        assertNull(data.speedMetersPerSecond)
        assertNull(data.fuelPercent)
        assertNull(data.rangeMeters)
        assertNull(data.update(Proto(Proto.build { bytes(1, Proto.build { number(2, Int.MAX_VALUE.toLong()); number(3, 0) }) })).location)
    }
}
