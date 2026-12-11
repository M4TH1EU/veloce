package ch.broillet.veloce.connection

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import androidx.core.content.edit
import ch.broillet.veloce.protocol.CarLink
import ch.broillet.veloce.protocol.Proto
import java.io.Closeable
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@SuppressLint("MissingPermission")
internal class WirelessConnector(context: Context, private val address: String, private val status: (String) -> Unit,
    private val log: (String) -> Unit = {}) : Closeable {
    private val context = context.applicationContext
    private val resources = LinkResources()

    fun open(): CarLink {
        repeat(2) { attempt ->
            val connection = resources.own(WirelessAttempt(context, address, status, log))
            try { return connection.open() }
            catch (error: Exception) {
                connection.close()
                if (attempt != 0 || resources.isClosed || error is SecurityException) throw error
                log("Wireless startup did not finish; trying once more")
            }
        }
        error("No wireless connection attempts")
    }

    override fun close() = resources.close()
}

@SuppressLint("MissingPermission")
private class WirelessAttempt(context: Context, private val address: String, private val status: (String) -> Unit,
    private val log: (String) -> Unit) : Closeable {
    private val bluetooth = context.getSystemService(BluetoothManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val supports5Ghz = context.getSystemService(WifiManager::class.java).is5GHzBandSupported
    private val resources = LinkResources()
    private val ready = CompletableFuture<CarLink>()
    private val tcpLock = Any()
    private var tcpGeneration = 0
    private var pendingSocket: Socket? = null
    private val service = UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66")
    private val deviceId = context.getSharedPreferences("wireless", Context.MODE_PRIVATE).let { preferences ->
        preferences.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            preferences.edit { putString("device_id", it) }
        }
    }

    fun open(): CarLink {
        resources.own(Closeable { ready.completeExceptionally(IOException("Wireless connection closed")) })
        val device = bluetooth.adapter?.bondedDevices?.firstOrNull { it.address.equals(address, true) }
            ?: throw IOException("Pair the phone with the car in Android's Bluetooth settings first")
        status("Reaching the car over Bluetooth")
        val server = resources.own(bluetooth.adapter.listenUsingRfcommWithServiceRecord("Android Auto", service))
        val selected = CompletableFuture<BluetoothSocket>()
        val outbound = AtomicReference<BluetoothSocket?>()
        resources.own(Closeable { selected.completeExceptionally(IOException("Wireless connection cancelled")) })
        thread(name = "veloce-wireless-listen") {
            try {
                while (!selected.isDone) {
                    val incoming = resources.own(server.accept(120_000))
                    if (!incoming.remoteDevice.address.equals(address, true)) {
                        incoming.close()
                        continue
                    }
                    if (selected.complete(incoming)) outbound.get()?.close() else incoming.close()
                    break
                }
            } catch (error: IOException) {
                selected.completeExceptionally(error)
            }
        }
        thread(name = "veloce-wireless-dial") {
            val timer = Executors.newSingleThreadScheduledExecutor()
            try {
                Thread.sleep(800)
                while (!selected.isDone && !resources.isClosed) {
                    val socket = resources.own(device.createRfcommSocketToServiceRecord(service))
                    outbound.set(socket)
                    val timeout = timer.schedule({ runCatching { socket.close() } }, 5, TimeUnit.SECONDS)
                    try {
                        if (selected.isDone) { socket.close(); break }
                        socket.connect()
                        if (!selected.complete(socket)) socket.close()
                    } catch (_: IOException) { socket.close() }
                    finally { timeout.cancel(false); outbound.compareAndSet(socket, null) }
                    if (!selected.isDone) Thread.sleep(1_200)
                }
            } catch (_: IOException) {
                if (!selected.isDone) status("Waiting for the car's Bluetooth connection")
            } catch (error: SecurityException) {
                selected.completeExceptionally(error)
            } finally { timer.shutdownNow() }
        }
        val connected = try { selected.get(125, TimeUnit.SECONDS) } finally { server.close() }
        thread(name = "veloce-wireless-bootstrap") {
            try { bootstrap(connected) } catch (error: Exception) {
                if (ready.completeExceptionally(error)) resources.close()
            }
        }
        return try { ready.get(100, TimeUnit.SECONDS) } catch (error: ExecutionException) {
            close()
            throw (error.cause as? Exception ?: error)
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    private fun bootstrap(socket: BluetoothSocket) {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        fun send(id: Int, body: ByteArray) = synchronized(output) {
            output.writeShort(body.size)
            output.writeShort(id)
            output.write(body)
            output.flush()
        }
        var target: Proto? = null
        var credentials: Proto? = null
        var joining = false
        val connectionId = UUID.randomUUID().toString()
        var unknownMessages = 0
        val joined = AtomicReference<Pair<Network, String>?>()
        fun connect(network: Network, phoneIp: String, endpoint: Proto, replace: Boolean) {
            val generation = synchronized(tcpLock) {
                if (ready.isDone || resources.isClosed || replace && (pendingSocket?.isConnected != true || tcpGeneration >= 3)) return
                runCatching { pendingSocket?.close() }
                ++tcpGeneration
            }
            thread(name = "veloce-wireless-tcp") {
                try {
                    reportWifiReady({ id, payload -> send(id, payload) }, phoneIp, log)
                    val link = tcp(network, endpoint, generation)
                    synchronized(tcpLock) {
                        if (generation == tcpGeneration && !ready.isDone) ready.complete(link)
                    }
                } catch (error: Exception) {
                    val failed = synchronized(tcpLock) { generation == tcpGeneration && ready.completeExceptionally(error) }
                    if (failed) resources.close()
                }
            }
        }
        while (true) {
            val id: Int
            val body: ByteArray
            try {
                val size = input.readUnsignedShort()
                id = input.readUnsignedShort()
                body = ByteArray(size).also(input::readFully)
            } catch (error: IOException) {
                if (joining) return
                throw error
            }
            when (id) {
                4 -> {
                    val version = Proto(body)
                    send(5, wirelessVersionReply(version, deviceId, connectionId, supports5Ghz))
                }
                1 -> {
                    val endpoint = Proto(body)
                    target = endpoint
                    send(2, ByteArray(0))
                    joined.get()?.let { (network, phoneIp) -> connect(network, phoneIp, endpoint, replace = true) }
                }
                3 -> credentials = Proto(body)
                8 -> send(9, body)
                11 -> if (unknownMessages++ < 10) log(bundledStartSummary(Proto(body)))
                else -> if (unknownMessages++ < 10) log("Wireless bootstrap: message=$id, bytes=${body.size}")
            }
            val endpoint = target
            val wifi = credentials
            if (!joining && endpoint != null && wifi != null) {
                joining = true
                thread(name = "veloce-wireless-network") {
                    try {
                        val (network, phoneIp) = join(wifi)
                        joined.set(network to phoneIp)
                        connect(network, phoneIp, endpoint, replace = false)
                    } catch (error: Exception) {
                        ready.completeExceptionally(error)
                        resources.close()
                    }
                }
            }
        }
    }

    private fun join(wifi: Proto): Pair<Network, String> {
        status("Joining the car's Wi-Fi · accept Android's connection prompt")
        val specifier = carWifiSpecifier(wifi)
        if (wifi.number(4) == 8L) status("Wi-Fi mode 8 · trying WPA2-Personal adapter compatibility")
        val available = CompletableFuture<Pair<Network, String>>()
        resources.own(Closeable { available.completeExceptionally(IOException("Wi-Fi request cancelled")) })
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                properties.linkAddresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress?.let {
                    available.complete(network to it)
                }
            }
            override fun onUnavailable() { available.completeExceptionally(IOException("Android could not join the car's Wi-Fi")) }
            override fun onLost(network: Network) { resources.close() }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(specifier).build()
        connectivity.requestNetwork(request, callback, 60_000)
        resources.own(Closeable { connectivity.unregisterNetworkCallback(callback) })
        return available.get(65, TimeUnit.SECONDS)
    }

    private fun tcp(network: Network, endpoint: Proto, generation: Int): CarLink {
        val ip = endpoint.text(1)
        val port = endpoint.number(2).toInt()
        if (ip.split('.').size != 4 || ip.split('.').any { it.toIntOrNull() !in 0..255 } || port !in 1..65535) {
            throw IOException("The car supplied an invalid projection address")
        }
        status("Opening wireless projection")
        var failure: IOException? = null
        repeat(4) {
            if (resources.isClosed) throw IOException("Wireless connection cancelled")
            val socket = resources.own(network.socketFactory.createSocket())
            synchronized(tcpLock) {
                if (generation != tcpGeneration) { socket.close(); throw IOException("Car restarted wireless setup") }
                pendingSocket = socket
            }
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = 8_000
                val target = InetAddress.getByAddress(ip.split('.').map { it.toInt().toByte() }.toByteArray())
                socket.connect(InetSocketAddress(target, port), 4000)
                val stream = socket.getInputStream()
                val first = stream.read()
                if (first < 0) throw IOException("Car closed the socket before projection started")
                socket.soTimeout = 30_000
                return object : CarLink {
                    override val input: InputStream = SequenceInputStream(ByteArrayInputStream(byteArrayOf(first.toByte())), stream)
                    override val output: OutputStream = socket.getOutputStream()
                    override fun close() = resources.close()
                }
            } catch (error: IOException) {
                socket.close()
                if (resources.isClosed) throw IOException("Wireless connection cancelled", error)
                if (synchronized(tcpLock) { generation != tcpGeneration }) throw IOException("Car restarted wireless setup")
                failure = error
                Thread.sleep(1000)
            }
        }
        if (connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            throw IOException("Could not reach the car while a VPN is active; allow local traffic in the VPN and retry")
        }
        throw IOException("The car's projection port did not become available", failure)
    }

    override fun close() = resources.close()
}

// LIVI's public wireless setup schema documents the fields omitted by the pinned aasdk version.
internal fun wirelessVersionReply(version: Proto, deviceId: String, connectionId: String, supports5Ghz: Boolean): ByteArray {
    val band = when (version.number(3, -1)) {
        0L -> if (supports5Ghz) 0L else 3L
        1L -> 1L
        2L -> if (supports5Ghz) 2L else 1L
        3L -> 3L
        else -> null
    }
    return Proto.build {
        number(1, version.number(1, 1)); number(2, version.number(2))
        text(3, deviceId)
        number(4, if (band == 3L) -8 else 0)
        band?.let { number(5, it) }
        bytes(6, Proto.build { text(1, deviceId); text(2, connectionId) })
    }
}

private fun bundledStartSummary(bundle: Proto): String {
    val accessPoint = bundle.bytes(5)?.let(::Proto)
    val endpoint = bundle.bytes(4)?.let(::Proto)
    return "Bundled wireless start is not supported: version=${bundle.number(1)}.${bundle.number(2)}, " +
        "endpoint=${endpoint != null}, port=${endpoint?.number(2)}, accessPoint=${accessPoint != null}, security=${accessPoint?.number(4)}"
}

internal fun reportWifiReady(send: (Int, ByteArray) -> Unit, phoneIp: String, log: (String) -> Unit) {
    try {
        send(7, Proto.build { text(1, phoneIp); number(3, 0) })
        send(6, Proto.build { number(1, 0) })
    } catch (_: IOException) {
        log("Bluetooth bootstrap ended after Wi-Fi setup; continuing over TCP")
    }
}
