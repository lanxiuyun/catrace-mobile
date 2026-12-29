package com.catrace.mobile.core

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.serialization.Serializable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException

@Serializable
data class DiscoveryResponse(
    val service: String = "",
    val version: Int? = null,
    val name: String = "",
    val port: Int = 0,
    val pairing: Boolean = false,
)

data class DiscoveredDesktop(
    val name: String,
    val host: String,
    val port: Int,
) {
    val url: String get() = "http://$host:$port"
    val key: String get() = "$host:$port"
}

/** UDP broadcast discovery: phones find Catrace desktops on the same LAN without typing an IP. */
object Discovery {
    const val PORT = 26528
    private const val REQUEST = """{"service":"catrace-mobile-discover","version":1}"""

    fun parseResponse(raw: String, senderHost: String, fallbackName: String = "Catrace"): DiscoveredDesktop? {
        val parsed = runCatching {
            CatraceJson.decodeFromString(DiscoveryResponse.serializer(), raw)
        }.getOrNull() ?: return null
        if (parsed.service != "catrace-mobile-bridge") return null
        if (parsed.port !in 1..65535) return null
        return DiscoveredDesktop(
            name = parsed.name.trim().ifBlank { fallbackName },
            host = senderHost,
            port = parsed.port,
        )
    }

    fun discover(timeoutMs: Long = 2500): List<DiscoveredDesktop> {
        val found = LinkedHashMap<String, DiscoveredDesktop>()
        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return emptyList()
        try {
            socket.broadcast = true
            socket.soTimeout = 250
            val payload = REQUEST.toByteArray(Charsets.UTF_8)
            val targets = broadcastAddresses()
            val deadline = System.currentTimeMillis() + timeoutMs
            var nextSend = 0L
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now >= nextSend) {
                    for (address in targets) {
                        runCatching { socket.send(DatagramPacket(payload, payload.size, address, PORT)) }
                    }
                    nextSend = now + 500
                }
                val buffer = ByteArray(1024)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val host = packet.address?.hostAddress ?: continue
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val desktop = parseResponse(text, host) ?: continue
                    found.putIfAbsent(desktop.key, desktop)
                } catch (_: SocketTimeoutException) {
                    // keep broadcasting until the deadline
                } catch (_: SocketException) {
                    break
                }
            }
        } finally {
            runCatching { socket.close() }
        }
        return found.values.toList()
    }

    /** Holds a multicast lock so some Wi-Fi drivers deliver broadcast replies reliably. */
    fun discoverWithContext(context: Context, timeoutMs: Long = 2500): List<DiscoveredDesktop> {
        val wifi = runCatching {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        }.getOrNull()
        val lock = runCatching {
            wifi?.createMulticastLock("catrace-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        return try {
            discover(timeoutMs)
        } finally {
            runCatching { lock?.release() }
        }
    }

    private fun broadcastAddresses(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        runCatching { out.add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (address in iface.interfaceAddresses) {
                    address.broadcast?.let { out.add(it) }
                }
            }
        }
        return out.toList()
    }
}

@Serializable
data class PhoneAnnounce(
    val service: String,
    val version: Int,
    val deviceId: String,
    val deviceName: String,
    val pairing: Boolean = true,
)

/** Answers desktop "find phones" broadcasts while the pair screen is open. */
class PhoneAnnouncer(
    private val deviceId: String,
    private val deviceName: String,
) {
    @Volatile
    private var running = false
    private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        val worker = Thread({ serve() }, "catrace-phone-announcer").apply { isDaemon = true }
        thread = worker
        worker.start()
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        thread?.interrupt()
        thread = null
        socket = null
    }

    private fun serve() {
        val sock = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 300
                bind(java.net.InetSocketAddress(Discovery.PORT))
            }
        }.getOrNull() ?: return
        socket = sock
        val payload = CatraceJson.encodeToString(
            PhoneAnnounce.serializer(),
            PhoneAnnounce(
                service = "catrace-mobile-app",
                version = 1,
                deviceId = deviceId,
                deviceName = deviceName,
            ),
        ).toByteArray(Charsets.UTF_8)
        val buffer = ByteArray(1024)
        while (running) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                sock.receive(packet)
                val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (!text.contains("catrace-phone-discover")) continue
                sock.send(DatagramPacket(payload, payload.size, packet.address, packet.port))
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                if (!running) break
            }
        }
        runCatching { sock.close() }
    }
}
