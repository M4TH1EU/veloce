package ch.broillet.veloce.protocol

data class ClusterTurn(
    val road: String,
    val cue: String,
    val maneuver: Int = 0,
    val legacyEvent: Int = 0,
    val legacySide: Int = 3,
    val roundaboutExit: Int = 0,
    val roundaboutAngle: Int = 0,
    val meters: Int? = null,
    val seconds: Long = 0,
    val rerouting: Boolean = false,
)

internal class ClusterChannel(val channel: Int, minimumInterval: Long, private val send: (Int, ByteArray) -> Unit) {
    private val interval = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(minimumInterval.coerceIn(250, 10_000))
    @Volatile var desired: ClusterTurn? = null
    private var opened = false
    private var running = true
    private var lastUpdate = 0L
    private var status = -1
    private var lastTurn: ClusterTurn? = null

    @Synchronized fun receive(id: Int, body: ByteArray) {
        when (id) {
            7 -> opened = true
            8 -> opened = Proto(body).number(1, -1) == 0L
            0x8001 -> { running = true; status = -1; lastTurn = null; lastUpdate = 0L }
            0x8002 -> running = false
        }
        publish()
    }

    @Synchronized fun publish() {
        val now = System.nanoTime()
        if (!opened || !running || lastUpdate != 0L && now - lastUpdate < interval) return
        val turn = desired
        val nextStatus = if (turn == null) 2 else if (turn.rerouting) 3 else 1
        if (nextStatus == status && turn == lastTurn) return
        lastUpdate = now
        if (nextStatus != status) send(0x8003, Proto.build { number(1, nextStatus.toLong()) })
        status = nextStatus
        if (turn != null && !turn.rerouting) {
            val road = turn.road.ifBlank { turn.cue }.take(200)
            send(0x8006, Proto.build {
                bytes(1, Proto.build {
                    bytes(1, Proto.build {
                        number(1, turn.maneuver.toLong())
                        if (turn.roundaboutExit > 0) number(2, turn.roundaboutExit.toLong())
                        if (turn.roundaboutAngle > 0) number(3, turn.roundaboutAngle.toLong())
                    })
                    if (road.isNotBlank()) bytes(2, Proto.build { text(1, road) })
                    if (turn.cue.isNotBlank()) bytes(4, Proto.build { text(1, turn.cue.take(200)) })
                })
            })
            if (lastTurn?.copy(meters = turn.meters, seconds = turn.seconds) != turn) send(0x8004, Proto.build {
                text(1, road)
                number(2, turn.legacySide.toLong())
                number(3, turn.legacyEvent.toLong())
                if (turn.roundaboutExit > 0) number(5, turn.roundaboutExit.toLong())
                if (turn.roundaboutAngle > 0) number(6, turn.roundaboutAngle.toLong())
            })
            turn.meters?.let { meters ->
                send(0x8005, Proto.build {
                    number(1, meters.toLong()); number(2, turn.seconds.coerceIn(0, Int.MAX_VALUE.toLong()))
                    number(3, meters.toLong() * 1_000); number(4, 1)
                })
            }
        }
        lastTurn = turn
    }
}
