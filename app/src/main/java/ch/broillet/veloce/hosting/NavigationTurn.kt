package ch.broillet.veloce.hosting

import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import ch.broillet.veloce.protocol.ClusterTurn
import kotlin.math.roundToInt

internal fun Step.clusterTurn(distance: Distance?, seconds: Long = 0): ClusterTurn {
    val type = maneuver?.type ?: Maneuver.TYPE_UNKNOWN
    val wireType = when (type) {
        in 0..29, in 32..42 -> type
        Maneuver.TYPE_ROUNDABOUT_ENTER_CW, Maneuver.TYPE_ROUNDABOUT_ENTER_CCW -> 30
        Maneuver.TYPE_ROUNDABOUT_EXIT_CW, Maneuver.TYPE_ROUNDABOUT_EXIT_CCW -> 31
        Maneuver.TYPE_FERRY_BOAT_LEFT, Maneuver.TYPE_FERRY_BOAT_RIGHT -> 37
        Maneuver.TYPE_FERRY_TRAIN_LEFT, Maneuver.TYPE_FERRY_TRAIN_RIGHT -> 38
        else -> 0
    }
    val event = when (wireType) {
        1, 2 -> wireType
        3, 4, 25, 26 -> 9
        5, 6 -> 3
        7, 8 -> 4
        9, 10 -> 5
        11, 12 -> 6
        in 13..20 -> 7
        in 21..24 -> 8
        in 27..29 -> 10
        30 -> 11
        31 -> 12
        in 32..35 -> 13
        36 -> 14
        37 -> 16
        38 -> 17
        in 39..42 -> 19
        else -> 0
    }
    val side = when {
        wireType in 3..28 -> if (wireType % 2 == 1) 1 else 2
        wireType == 41 -> 1
        wireType == 42 -> 2
        else -> 3
    }
    return ClusterTurn(road.text(), cue.text(), wireType, event, side, maneuver?.roundaboutExitNumber ?: 0,
        maneuver?.roundaboutExitAngle ?: 0, distance?.meters(), seconds)
}

internal fun Distance.meters(): Int {
    val ratio = when (displayUnit) {
        Distance.UNIT_KILOMETERS, Distance.UNIT_KILOMETERS_P1 -> 1_000.0
        Distance.UNIT_MILES, Distance.UNIT_MILES_P1 -> 1_609.344
        Distance.UNIT_FEET -> .3048
        Distance.UNIT_YARDS -> .9144
        else -> 1.0
    }
    return (displayDistance * ratio).takeIf { it.isFinite() }?.coerceIn(0.0, 10_000_000.0)?.roundToInt() ?: 0
}
