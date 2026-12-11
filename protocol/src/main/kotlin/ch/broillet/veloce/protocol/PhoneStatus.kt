package ch.broillet.veloce.protocol

data class PhoneStatus(val state: Int, val seconds: Long, val number: String?, val name: String?)

internal fun List<PhoneStatus>.payload() = Proto.build {
    take(8).forEach { call ->
        bytes(1, Proto.build {
            number(1, call.state.toLong())
            number(2, call.seconds.coerceIn(0, 0xffffffffL))
            call.number?.let { text(3, it.take(64)) }
            call.name?.let { text(4, it.take(80)) }
        })
    }
}
