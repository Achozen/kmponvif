package com.achozen.kmponvif

// Same implementation as androidMain (both use java.net). Kept as a copy to avoid adding a custom source set.

import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal actual val isMulticastDiscoverySupported: Boolean = true

// Probe answers come back as unicast to our ephemeral port, so no WifiManager.MulticastLock is
// needed (that lock only matters for receiving multicast traffic such as Hello messages).
internal actual suspend fun multicastProbe(
    payloads: List<ByteArray>,
    timeoutMillis: Long,
): List<ReceivedDatagram> = withContext(Dispatchers.IO) {
    val received = mutableListOf<ReceivedDatagram>()
    try {
        MulticastSocket().use { socket ->
            socket.timeToLive = 1
            val group = InetAddress.getByName(WS_DISCOVERY_ADDRESS)
            payloads.forEach { socket.send(DatagramPacket(it, it.size, group, WS_DISCOVERY_PORT)) }

            val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
            val buffer = ByteArray(65_535)
            while (true) {
                ensureActive()
                val remaining = -deadline.elapsedNow().inWholeMilliseconds
                if (remaining <= 0) break
                // Short slices so cancellation is noticed quickly.
                socket.soTimeout = remaining.coerceIn(1, 250).toInt()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                received.add(
                    ReceivedDatagram(
                        payload = packet.data.copyOfRange(packet.offset, packet.offset + packet.length),
                        sourceAddress = packet.address?.hostAddress,
                    ),
                )
            }
        }
    } catch (error: java.io.IOException) {
        throw OnvifDiscoveryException("WS-Discovery socket error: ${error.message}", error)
    }
    received
}
