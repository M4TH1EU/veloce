package ch.broillet.veloce.protocol

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import kotlin.concurrent.thread

interface CarLink : Closeable {
    val input: InputStream
    val output: OutputStream
}

interface CarSessionEvents {
    fun status(detail: String)
    fun video(mode: VideoMode)
    fun focus(projected: Boolean, inputEnabled: Boolean)
    fun input(report: Proto)
    fun backgroundInput(report: Proto) {}
    fun failure(error: Exception)
    fun diagnostic(detail: String) {}
    fun audio(sink: AudioSink) {}
    fun audioFocus(state: Int) {}
    fun audioError(detail: String) {}
    fun discoveryUnanswered() {}
    fun videoRefresh(mode: VideoMode) {}
    fun headUnit(make: String, model: String, year: String, headUnitModel: String) {}
    fun pairedPhoneAddress(carAddress: String): String? = null
    fun vehicleData(data: VehicleData) {}
    fun phoneButton() {}
    fun carBluetoothAddress(address: String) {}
    fun clusterDisplay(mode: VideoMode?, frames: VideoFrames) {}
}

data class DiscoveryIdentity(val model: String, val icons: List<ByteArray>)

class CarSession(private val link: CarLink, private val tls: TlsEngine, private val events: CarSessionEvents,
    private val forwardAudio: Boolean = true, private val discoveryIdentity: DiscoveryIdentity? = null,
    private val recoverStaleCable: Boolean = false, private val pauseVideoOnFocusLoss: () -> Boolean = { false },
    private val allowVehicleLocation: () -> Boolean = { false },
    private val videoPreference: VideoPreference = VideoPreference.AUTO,
) : Closeable, VideoFrames {
    private enum class Stage { VERSION, TLS, AUTH, DISCOVERY, CHANNELS }
    private data class Outgoing(val channel: Int, val id: Int, val body: ByteArray, val encrypted: Boolean,
        val control: Boolean, val sent: CountDownLatch? = null, val videoEpoch: Int? = null, val audioEpoch: Int? = null,
        val clusterEpoch: Int? = null)
    private val stopped = AtomicBoolean(false)
    private val writes = ArrayBlockingQueue<Outgoing>(24)
    private val videoWrites = ArrayBlockingQueue<Outgoing>(8)
    private val clusterWrites = ArrayBlockingQueue<Outgoing>(3)
    private val pendingWrites = Semaphore(0)
    private val assembler = MessageAssembler()
    private val window = AckWindow()
    @Volatile private var stage = Stage.VERSION
    private val goodbye = CountDownLatch(1)
    private var offer: VideoOffer? = null
    private var dormantAudio: AudioOffer? = null
    private data class BluetoothOffer(val channel: Int, val address: String, val methods: List<Int>)
    private var bluetooth: BluetoothOffer? = null
    private var sensorChannel: Int? = null
    private var sensorsStarted = false
    private var vehicle = VehicleData()
    @Volatile private var cluster: ClusterChannel? = null
    @Volatile private var clusterTurn: ClusterTurn? = null
    @Volatile private var clusterVideo: ClusterVideo? = null
    @Volatile private var clusterWanted = false
    private var phoneChannel: Int? = null
    private var phoneOpened = false
    private var phoneStatus = emptyList<PhoneStatus>()
    private val phoneLock = Any()
    private val auxiliaryChannels = ConcurrentHashMap<Int, String>()
    @Volatile private var audioChannel: Int? = null
    @Volatile private var audio: AudioSink? = null
    private var mode: VideoMode? = null
    @Volatile private var videoStarted = false
    @Volatile private var focusRetryAt = 0L
    private var pingsAnswered = 0
    private var inputEnabled = false
    private val videoLock = Any()
    private var needsKeyFrame = true
    private var needsVideoConfig = true
    @Volatile private var projected = false
    @Volatile private var codecConfig: ByteArray? = null
    @Volatile private var videoEpoch = 0
    @Volatile private var focusFallbackAt = 0L
    @Volatile private var focusRestartAt = 0L
    @Volatile private var videoHoldSince = 0L
    private var tlsStarted = false
    private var discoveryNotes = 0
    private var staleGoodbyeSent = false

    val awaitingDiscovery: Boolean get() = stage == Stage.DISCOVERY
    val recentlyRestartedVideo: Boolean get() =
        focusRestartAt != 0L && System.nanoTime() - focusRestartAt < TimeUnit.SECONDS.toNanos(2)

    fun run() {
        val writer = thread(name = "veloce-car-writer") {
            try {
                while (!stopped.get()) {
                    pendingWrites.acquire()
                    val outgoing = writes.poll() ?: videoWrites.poll() ?: clusterWrites.poll() ?: continue
                    write(outgoing)
                    outgoing.sent?.countDown()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                if (!stopped.get()) events.failure(error)
                close()
            }
        }
        val maintenance = thread(name = "veloce-car-keepalive") {
            try {
                while (!goodbye.await(1, TimeUnit.SECONDS)) {
                    if (stage != Stage.CHANNELS) continue
                    send(0, 11, Proto.build { number(1, System.nanoTime() / 1_000) })
                    audio?.checkSetup()
                    cluster?.publish()
                    clusterVideo?.releaseIfStalled()
                    val held = videoHoldSince
                    if (projected && held != 0L && window.full(videoEpoch) && System.nanoTime() - held >= TimeUnit.SECONDS.toNanos(8)) {
                        throw IOException("The car stopped acknowledging video")
                    }
                    val retryAt = focusRetryAt
                    if (retryAt != 0L && System.nanoTime() >= retryAt) {
                        focusRetryAt = 0
                        if (!videoStarted) {
                            events.diagnostic("Car withheld display focus; retrying with the display channel")
                            requestDisplayFocus(withDisplay = true)
                        }
                    }
                    val fallbackAt = focusFallbackAt
                    if (fallbackAt != 0L && System.nanoTime() >= fallbackAt) {
                        focusFallbackAt = 0
                        if (!videoStarted) {
                            dormantAudio?.let { media ->
                                audioChannel = media.channel
                                open(media.channel)
                                events.diagnostic("Display still withheld; opening the media channel without asking for audio focus")
                            }
                            bluetooth?.let { openAuxiliary(it.channel, "Bluetooth") }
                            requestDisplayFocus(withDisplay = true)
                        }
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                if (!stopped.get()) events.failure(error)
                close()
            }
        }
        try {
            events.status("Waiting for the car's protocol version")
            val decoder = FrameDecoder()
            val bytes = ByteArray(16 * 1024)
            while (!stopped.get()) {
                val count = link.input.read(bytes)
                if (count < 0) {
                    decoder.endOfInput()
                    assembler.endOfInput()
                    throw IOException("The car closed the connection during ${stage.name.lowercase()}")
                }
                decoder.feed(bytes, 0, count) { frame ->
                    if (stopped.get()) return@feed
                    if (stage == Stage.VERSION && frame.encrypted && recoverStaleCable) {
                        if (!staleGoodbyeSent) {
                            staleGoodbyeSent = true
                            events.diagnostic("Ending a stale cable session before version negotiation")
                            send(0, 15, Proto.build { number(1, 1) }, encrypted = false)
                        }
                        return@feed
                    }
                    val plain = if (frame.encrypted) tls.decrypt(frame.payload) else frame.payload
                    val message = assembler.accept(frame, plain) ?: return@feed
                    if (message.size < 2) throw IOException("Missing protocol message ID")
                    val id = ((message[0].toInt() and 255) shl 8) or (message[1].toInt() and 255)
                    val ping = frame.channel == 0 && id in 11..12
                    if (stage >= Stage.DISCOVERY && !frame.encrypted && !ping) {
                        throw IOException("Unencrypted message after authentication")
                    }
                    if (stage < Stage.DISCOVERY && !ping && (frame.channel != 0 || id !in listOf(1, 3, 4, 15, 255, 65535))) {
                        throw IOException("Unexpected message before authentication")
                    }
                    receive(frame.channel, id, message.copyOfRange(2, message.size), frame.encrypted)
                }
            }
        } catch (error: IOException) {
            if (!stopped.get()) {
                if (awaitingDiscovery) events.discoveryUnanswered()
                throw error
            }
        } finally {
            close()
            writer.interrupt()
            maintenance.interrupt()
            try { writer.join(1500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }

    private fun receive(channel: Int, id: Int, body: ByteArray, encrypted: Boolean) {
        if (awaitingDiscovery && (channel != 0 || id != 6) && discoveryNotes++ < 12) {
            events.diagnostic("While waiting for discovery: channel=$channel, message=$id, bytes=${body.size}")
        }
        if (channel == 0) {
            when (id) {
                1 -> {
                    if ((stage != Stage.VERSION && !(stage == Stage.TLS && !tlsStarted)) ||
                        body.size < 4 || body[0] == 0.toByte() && body[1] == 0.toByte()) {
                        throw IOException("Unexpected or unsupported protocol version")
                    }
                    send(0, 2, byteArrayOf(0, 1, 0, 7, 0, 0), encrypted = false)
                    stage = Stage.TLS
                    events.status("Securing the car connection")
                }
                3 -> {
                    if (stage != Stage.TLS) throw IOException("Unexpected TLS handshake")
                    tlsStarted = true
                    tls.handshake(body).forEach { send(0, 3, it, encrypted = false) }
                    if (tls.ready) stage = Stage.AUTH
                }
                4 -> {
                    val status = Proto(body).number(1, -1)
                    if (status != 0L) throw IOException(tls.authenticationError(status))
                    if (stage != Stage.AUTH) throw IOException("Unexpected authentication result")
                    stage = Stage.DISCOVERY
                    events.status("Authenticated · discovering the car display")
                    send(0, 5, Proto.build {
                        discoveryIdentity?.icons?.take(3)?.forEachIndexed { index, icon -> bytes(index + 1, icon) }
                        text(4, "Veloce")
                        text(5, discoveryIdentity?.model ?: "Veloce")
                        if (discoveryIdentity != null) bytes(6, Proto.build { text(1, UUID.randomUUID().toString()) })
                    })
                }
                6 -> {
                    if (stage != Stage.DISCOVERY) throw IOException("Unexpected service discovery")
                    val services = Proto(body)
                    val discovery = VideoOffer(services)
                    offer = discovery
                    val unit = services.bytes(17)?.let(::Proto)
                    val make = unit?.text(1).orEmpty().ifBlank { services.text(2) }.take(64)
                    val modelName = unit?.text(2).orEmpty().ifBlank { services.text(3) }.take(64)
                    val year = unit?.text(3).orEmpty().ifBlank { services.text(4) }.take(16)
                    val headUnitModel = unit?.text(6).orEmpty().ifBlank { services.text(8) }.take(64)
                    events.headUnit(make, modelName, year, headUnitModel)
                    stage = Stage.CHANNELS
                    events.status("Opening video and input channels")
                    open(discovery.channel)
                    discovery.inputChannel?.let(::open)
                    services.messages(1).forEach { service ->
                        service.bytes(3)?.let { bytes ->
                            val sink = Proto(bytes)
                            if (sink.messages(3).isNotEmpty()) events.diagnostic("Audio offer: channel=${service.number(1)}, type=${sink.number(2)}, codec=${sink.number(1, 1)}, configs=" +
                                sink.messages(3).joinToString { "${it.number(1)}Hz/${it.number(2)}bit/${it.number(3)}ch" })
                        }
                    }
                    val media = AudioOffer.find(services)?.takeIf { it.channel != discovery.channel && it.channel != discovery.inputChannel }
                    val otherServices = services.messages(1).filter {
                        val serviceId = it.number(1)
                        serviceId in 1..255 && serviceId.toInt() !in listOf(discovery.channel, discovery.inputChannel, media?.channel)
                    }
                    bluetooth = otherServices.firstNotNullOfOrNull { descriptor ->
                        descriptor.bytes(6)?.let(::Proto)?.let { configuration ->
                            BluetoothOffer(descriptor.number(1).toInt(), configuration.text(1), configuration.integers(2))
                        }
                    }
                    bluetooth?.address?.takeIf { it.isNotBlank() }?.let(events::carBluetoothAddress)
                    otherServices.firstOrNull { it.bytes(2) != null && it.number(1).toInt() != bluetooth?.channel }?.let { descriptor ->
                        val source = Proto(checkNotNull(descriptor.bytes(2)))
                        val types = source.messages(1).map { it.number(1).toInt() }
                        val supported = VehicleSensor.entries.filterTo(linkedSetOf()) {
                            it.id in types && (it != VehicleSensor.LOCATION || allowVehicleLocation())
                        }
                        if (supported.isNotEmpty()) {
                            vehicle = VehicleData(supported = supported, batteryOnly = source.integers(3).filter { it > 0 }.toSet() == setOf(10))
                            events.vehicleData(vehicle)
                            sensorChannel = descriptor.number(1).toInt()
                            open(checkNotNull(sensorChannel))
                        }
                    }
                    otherServices.firstOrNull { it.bytes(8) != null && it.number(1).toInt() !in listOf(sensorChannel, bluetooth?.channel) }
                        ?.let { descriptor ->
                            val channel = descriptor.number(1).toInt()
                            val interval = Proto(checkNotNull(descriptor.bytes(8))).number(1)
                            cluster = ClusterChannel(channel, interval) { message, data -> send(channel, message, data) }
                                .also { it.desired = clusterTurn }
                            open(channel)
                        }
                    otherServices.firstOrNull { it.bytes(10) != null && it.number(1).toInt() !in listOf(sensorChannel, bluetooth?.channel, cluster?.channel) }
                        ?.let { descriptor ->
                            phoneChannel = descriptor.number(1).toInt()
                            open(checkNotNull(phoneChannel))
                        }
                    otherServices.firstNotNullOfOrNull { descriptor ->
                        val channel = descriptor.number(1).toInt()
                        if (channel in listOf(sensorChannel, bluetooth?.channel, cluster?.channel, phoneChannel)) return@firstNotNullOfOrNull null
                        val sink = descriptor.bytes(3)?.let(::Proto) ?: return@firstNotNullOfOrNull null
                        if (sink.number(1) != 3L || sink.number(7) != 1L) return@firstNotNullOfOrNull null
                        val modes = readVideoModes(sink)
                        if (modes.isEmpty()) return@firstNotNullOfOrNull null
                        ClusterVideo(channel, modes, { message, payload -> send(channel, message, payload) }, { message, payload, epoch ->
                            !stopped.get() && clusterWrites.offer(Outgoing(channel, message, payload, encrypted = true, control = false,
                                clusterEpoch = epoch)).also { if (it) pendingWrites.release() }
                        }, events::clusterDisplay)
                    }?.let {
                        clusterVideo = it
                        if (clusterWanted) wantClusterVideo(true)
                    }
                    if (forwardAudio) {
                        if (media == null) events.audioError("The car offered no supported media audio sink")
                        else {
                            audioChannel = media.channel
                            audio = AudioSink(media,
                                { id, payload, epoch -> send(media.channel, id, payload, audioEpoch = epoch) },
                                { id, payload -> send(0, id, payload) }, events)
                            open(media.channel)
                        }
                    } else dormantAudio = media
                    if (make.equals("Chevrolet", ignoreCase = true) && modelName.contains("Bolt", ignoreCase = true)) {
                        bluetooth?.let { openAuxiliary(it.channel, "Bluetooth") }
                        otherServices.firstOrNull { it.bytes(14) != null }?.let { openAuxiliary(it.number(1).toInt(), "Wi-Fi projection") }
                    }
                }
                11 -> {
                    val ping = Proto(body)
                    send(0, 12, Proto.build {
                        number(1, ping.number(1))
                        ping.bytes(3)?.let { bytes(2, it) }
                    }, encrypted = encrypted)
                }
                12 -> {
                    pingsAnswered++
                    if (pingsAnswered == 1 || pingsAnswered % 60 == 0) events.diagnostic("Car keepalive replies: $pingsAnswered")
                }
                13 -> send(0, 14, Proto.build { number(1, 1) })
                15 -> {
                    if (stage == Stage.VERSION && staleGoodbyeSent) {
                        send(0, 16, ByteArray(0), encrypted = false)
                        return
                    }
                    if (awaitingDiscovery) events.discoveryUnanswered()
                    val sent = CountDownLatch(1)
                    send(0, 16, ByteArray(0), encrypted = tls.ready, sent = sent)
                    sent.await(750, TimeUnit.MILLISECONDS)
                    val reason = Proto(body).number(1).toInt()
                    if (reason in listOf(1, 2, 7, 8)) close()
                    else throw IOException("The car ended projection (reason $reason)")
                }
                16 -> if (stage != Stage.VERSION || !staleGoodbyeSent) close()
                19 -> audio?.focus(Proto(body).number(1).toInt())
                255, 65535 -> throw IOException("The car reported protocol error $id")
            }
            return
        }
        val discovery = offer ?: throw IOException("Channel message before service discovery")
        when {
            id == 7 -> {
                send(channel, 8, Proto.build {
                number(1, if (channel == discovery.channel || channel == discovery.inputChannel || channel == audioChannel ||
                    channel == sensorChannel || channel == cluster?.channel || channel == phoneChannel ||
                    (clusterWanted && channel == clusterVideo?.channel) || auxiliaryChannels.containsKey(channel)) 0 else -1)
                }, control = true)
                if (channel == sensorChannel) startSensors(channel)
                if (channel == cluster?.channel) cluster?.receive(id, body)
                if (channel == phoneChannel) openPhone(channel)
                if (clusterWanted && channel == clusterVideo?.channel) clusterVideo?.receive(id, body)
            }
            channel == cluster?.channel -> cluster?.receive(id, body)
            channel == phoneChannel -> when (id) {
                8 -> if (Proto(body).number(1, -1) == 0L) openPhone(channel)
                0x8002 -> if (Proto(body).bytes(1)?.let(::Proto)?.number(1) == 7L) events.phoneButton()
            }
            channel == clusterVideo?.channel -> runCatching { clusterVideo?.receive(id, body) }
                .onFailure { events.diagnostic("Ignoring a cluster-display message that could not be handled") }
            channel == audioChannel -> audio?.receive(id, body)
            channel == sensorChannel -> when (id) {
                8 -> if (Proto(body).number(1, -1) == 0L) startSensors(channel)
                0x8003 -> {
                    if (!allowVehicleLocation() && VehicleSensor.LOCATION in vehicle.supported) {
                        vehicle = vehicle.copy(supported = vehicle.supported - VehicleSensor.LOCATION, location = null)
                    }
                    vehicle = try { vehicle.update(Proto(body)) } catch (_: IOException) {
                        events.diagnostic("Ignored a malformed vehicle sensor batch")
                        return
                    }
                    events.vehicleData(vehicle)
                }
            }
            auxiliaryChannels.containsKey(channel) -> {
                val name = auxiliaryChannels[channel]
                events.diagnostic("$name channel: message=$id, bytes=${body.size}")
                if (channel == bluetooth?.channel && id == 8 && Proto(body).number(1, -1) == 0L) {
                    val pairing = bluetooth ?: return
                    val method = pairing.methods.firstOrNull { it == 2 || it == 4 } ?: return
                    val address = events.pairedPhoneAddress(pairing.address) ?: return
                    send(channel, 0x8001, Proto.build { text(1, address); number(2, method.toLong()) })
                } else if (channel == bluetooth?.channel && id == 0x8002 && !videoStarted) {
                    if (Proto(body).number(1, -1) == 0L) requestDisplayFocus(withDisplay = true)
                }
            }
            channel == discovery.channel -> when (id) {
                8 -> {
                    requireSuccess(body, "video channel")
                    send(channel, 0x8000, Proto.build { number(1, 3) })
                }
                0x8003 -> {
                    val config = Proto(body)
                    if (config.number(1) == 1L) return
                    if (config.number(1) != 2L) throw IOException("Video decoder is not ready")
                    val indices = config.integers(3).ifEmpty { discovery.modes.map { it.index } }
                    window.limit = config.number(2, 1).coerceIn(1, 8).toInt()
                    mode?.let { current ->
                        if (current.index !in indices) throw IOException("The car no longer accepts the active video format")
                        refreshVideo(current)
                        return
                    }
                    mode = discovery.choose(indices, videoPreference)
                    requestDisplayFocus()
                    focusRetryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    focusFallbackAt = focusRetryAt + TimeUnit.SECONDS.toNanos(2)
                    events.status("Waiting for display focus")
                }
                0x8008 -> {
                    val focus = Proto(body).number(1).toInt()
                    val visible = focus == 1 || focus == 4
                    if (focus !in 1..4) throw IOException("Invalid video focus")
                    inputEnabled = focus == 1
                    synchronized(videoLock) {
                        if (visible != projected) {
                            projected = visible
                            videoHoldSince = 0L
                            needsKeyFrame = true
                            needsVideoConfig = true
                            if (videoStarted && pauseVideoOnFocusLoss()) {
                                if (!visible) {
                                    val unsent = mutableListOf<Outgoing>()
                                    videoWrites.drainTo(unsent)
                                    window.acknowledge(videoEpoch, unsent.count { it.videoEpoch == videoEpoch })
                                }
                            } else {
                                videoEpoch++
                                window.reset(videoEpoch)
                                if (visible) {
                                    val selected = mode ?: throw IOException("Video focus before configuration")
                                    if (videoStarted) focusRestartAt = System.nanoTime()
                                    send(channel, 0x8001, Proto.build { number(1, videoEpoch.toLong()); number(2, selected.index.toLong()) })
                                } else send(channel, 0x8002, ByteArray(0))
                            }
                        }
                    }
                    if (projected && !videoStarted) {
                        videoStarted = true
                        events.video(checkNotNull(mode))
                    }
                    events.focus(projected, inputEnabled)
                }
                0x8004 -> {
                    val ack = Proto(body)
                    val stream = ack.number(1, -1).toInt()
                    val count = ack.number(2, 1).coerceIn(0, 8).toInt()
                    if (stream == videoEpoch && count > 0) videoHoldSince = 0L
                    window.acknowledge(stream, count)
                }
                0x800D -> {
                    val current = mode ?: return
                    val updated = Proto(body).bytes(1)?.let { discovery.updateUi(current, Proto(it)) } ?: current
                    mode = updated
                    refreshVideo(updated)
                }
            }
            channel == discovery.inputChannel -> when (id) {
                8 -> {
                    requireSuccess(body, "input channel")
                    send(channel, 0x8002, Proto.build {
                        discovery.keys.forEach { number(1, it.toLong()) }
                    })
                }
                0x8001 -> if (inputEnabled) events.input(Proto(body)) else events.backgroundInput(Proto(body))
                0x8003 -> requireSuccess(body, "input binding")
            }
        }
    }

    private fun refreshVideo(mode: VideoMode) {
        synchronized(videoLock) { needsVideoConfig = true; needsKeyFrame = true }
        events.videoRefresh(mode)
    }

    override fun videoConfig(bytes: ByteArray) = synchronized(videoLock) {
        if (!bytes.contentEquals(codecConfig)) {
            needsKeyFrame = true
            needsVideoConfig = true
        }
        codecConfig = bytes
    }

    override fun videoFrame(bytes: ByteArray, timestampUs: Long, keyFrame: Boolean, waitForCredit: Boolean): Boolean {
        if (!projected || stopped.get()) return false
        val epoch: Int
        val config: ByteArray?
        synchronized(videoLock) {
            epoch = videoEpoch
            if (needsKeyFrame && !keyFrame) return false
            config = if (needsVideoConfig) codecConfig ?: return false else null
        }
        if (config != null) {
            if (!sendVideo(1, config, epoch, waitForCredit)) return false
            synchronized(videoLock) { if (videoEpoch == epoch) needsVideoConfig = false }
        }
        val data = ByteBuffer.allocate(8 + bytes.size).putLong(timestampUs).put(bytes).array()
        val sent = sendVideo(0, data, epoch, waitForCredit)
        synchronized(videoLock) { if (videoEpoch == epoch) needsKeyFrame = !sent }
        return sent
    }

    override fun wantsVideoKeyFrame(): Boolean = synchronized(videoLock) {
        projected && needsKeyFrame && !window.full(videoEpoch)
    }

    private fun sendVideo(id: Int, bytes: ByteArray, epoch: Int, waitForCredit: Boolean): Boolean {
        if (!window.acquire(epoch, if (waitForCredit) 8_000 else 8, failOnTimeout = waitForCredit)) {
            if (projected && window.full(epoch) && videoHoldSince == 0L) videoHoldSince = System.nanoTime()
            return false
        }
        videoHoldSince = 0L
        synchronized(videoLock) {
            if (!projected || epoch != videoEpoch || stopped.get()) {
                window.acknowledge(epoch, 1)
                return false
            }
            send(checkNotNull(offer).channel, id, bytes, videoEpoch = epoch)
        }
        return true
    }

    fun exitToCar() {
        offer?.let { send(it.channel, 0x8007, Proto.build { number(1, it.channel.toLong()); number(2, 2); number(3, 2) }) }
    }

    private fun requestDisplayFocus(withDisplay: Boolean = false) {
        val channel = offer?.channel ?: return
        send(channel, 0x8007, Proto.build {
            if (withDisplay) number(1, channel.toLong())
            number(2, 1)
            number(3, 0)
        })
    }

    fun disconnect() {
        try {
            if (stage == Stage.CHANNELS && !stopped.get()) {
                val sent = CountDownLatch(1)
                send(0, 15, Proto.build { number(1, 1) }, sent = sent)
                if (sent.await(250, TimeUnit.MILLISECONDS)) goodbye.await(250, TimeUnit.MILLISECONDS)
            }
        } finally { close() }
    }

    private fun startSensors(channel: Int) {
        if (sensorsStarted) return
        sensorsStarted = true
        vehicle.supported.forEach { sensor ->
            send(channel, 0x8001, Proto.build { number(1, sensor.id.toLong()); number(2, 0) })
        }
    }

    fun updateCluster(turn: ClusterTurn?) {
        clusterTurn = turn
        cluster?.let {
            it.desired = turn
            it.publish()
        }
    }

    private var clusterOpenRequested = false

    @Synchronized fun wantClusterVideo(wanted: Boolean) {
        clusterWanted = wanted
        clusterVideo?.let { stream ->
            if (wanted && !clusterOpenRequested) {
                open(stream.channel)
                clusterOpenRequested = true
            }
            stream.want(wanted)
        }
    }

    private fun openPhone(channel: Int) = synchronized(phoneLock) {
        if (!phoneOpened) {
            phoneOpened = true
            send(channel, 0x8001, phoneStatus.payload())
        }
    }

    fun updatePhoneStatus(calls: List<PhoneStatus>) = synchronized(phoneLock) {
        if (calls == phoneStatus) return@synchronized
        phoneStatus = calls
        if (phoneOpened) phoneChannel?.let { send(it, 0x8001, calls.payload()) }
    }

    private fun open(channel: Int) = send(channel, 7, Proto.build { number(1, 0); number(2, channel.toLong()) }, control = true)

    private fun openAuxiliary(channel: Int, name: String) {
        if (auxiliaryChannels.putIfAbsent(channel, name) == null) open(channel)
    }

    private fun requireSuccess(body: ByteArray, operation: String) {
        if (Proto(body).number(1, -1) != 0L) throw IOException("The car refused the $operation")
    }

    private fun send(channel: Int, id: Int, body: ByteArray, encrypted: Boolean = true, control: Boolean = false,
        sent: CountDownLatch? = null, videoEpoch: Int? = null, audioEpoch: Int? = null) {
        if (stopped.get()) return
        val queue = if (videoEpoch == null) writes else videoWrites
        if (!queue.offer(Outgoing(channel, id, body, encrypted, control, sent, videoEpoch, audioEpoch))) throw IOException("Car write queue stalled")
        pendingWrites.release()
    }

    private fun write(message: Outgoing) {
        if (message.videoEpoch != null && (message.videoEpoch != videoEpoch || !projected)) return
        if (message.audioEpoch != null && audio?.accepts(message.audioEpoch) != true) return
        if (message.clusterEpoch != null && clusterVideo?.accepts(message.clusterEpoch) != true) return
        val plain = byteArrayOf((message.id ushr 8).toByte(), message.id.toByte()) + message.body
        var offset = 0
        while (offset < plain.size) {
            val length = minOf(12 * 1024, plain.size - offset)
            val last = offset + length == plain.size
            val fragment = if (offset == 0) {
                if (last) Fragment.COMPLETE else Fragment.FIRST
            } else if (last) Fragment.LAST else Fragment.CONTINUATION
            val part = plain.copyOfRange(offset, offset + length)
            val payload = if (message.encrypted) tls.encrypt(part) else part
            link.output.write(Frame(message.channel, fragment, message.encrypted, message.control, payload,
                if (fragment == Fragment.FIRST) plain.size.toLong() else null).encode())
            offset += length
        }
        link.output.flush()
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        goodbye.countDown()
        window.close()
        runCatching { audio?.close() }
        pendingWrites.release()
        runCatching { link.close() }
    }
}

internal class AckWindow(private val timeoutMs: Long = 8_000, private val stream: String = "video") : Closeable {
    @Volatile
    var limit = 1
        set(value) = synchronized(lock) { field = value; lock.notifyAll() }
    private var inFlight = 0
    private var closed = false
    private var epoch = 0
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()

    fun full(expectedEpoch: Int): Boolean = synchronized(lock) { !closed && epoch == expectedEpoch && inFlight >= limit }

    fun acquire(expectedEpoch: Int, waitMs: Long = timeoutMs, failOnTimeout: Boolean = true): Boolean = synchronized(lock) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (inFlight >= limit && !closed && epoch == expectedEpoch) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) {
                if (failOnTimeout) throw IOException("The car stopped acknowledging $stream")
                return false
            }
            TimeUnit.NANOSECONDS.timedWait(lock, remaining)
        }
        if (closed || epoch != expectedEpoch) return false
        inFlight++
        true
    }

    fun acknowledge(sessionId: Int, count: Int): Unit = synchronized(lock) {
        if (sessionId != epoch || count <= 0) return
        inFlight = (inFlight - count).coerceAtLeast(0)
        lock.notifyAll()
    }

    fun reset(sessionId: Int) = synchronized(lock) { epoch = sessionId; inFlight = 0; lock.notifyAll() }

    override fun close() = synchronized(lock) { closed = true; lock.notifyAll() }
}
