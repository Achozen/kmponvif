package com.achozen.kmponvif

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.pointed
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_UP
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import platform.posix.AF_INET
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.EWOULDBLOCK
import platform.posix.IPPROTO_IP
import platform.posix.IPPROTO_UDP
import platform.posix.IP_MULTICAST_TTL
import platform.posix.SOCK_DGRAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.close
import platform.posix.errno
import platform.darwin.inet_addr
import platform.darwin.inet_ntoa
import platform.posix.recvfrom
import platform.posix.sendto
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.strerror
import platform.posix.timeval
import kotlinx.cinterop.UByteVar

internal actual val isMulticastDiscoverySupported: Boolean = true

// NOTE: on iOS 14+ an app must hold the com.apple.developer.networking.multicast entitlement
// (requested from Apple) to send multicast with BSD sockets, and must declare
// NSLocalNetworkUsageDescription in Info.plist. Without the entitlement the multicast sendto()
// fails with EHOSTUNREACH; discovery then falls back to unicast probes (see OnvifSubnetScan),
// which only need the Local Network permission.
@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun probeAndCollect(
    multicastPayloads: List<ByteArray>,
    unicastPlan: (multicastFailed: Boolean) -> List<Pair<String, ByteArray>>,
    timeoutMillis: Long,
    onMulticastError: (String) -> Unit,
): List<ReceivedDatagram> = withContext(Dispatchers.IO) {
    val fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
    if (fd < 0) throw OnvifDiscoveryException("WS-Discovery socket() failed: ${errnoMessage()}")

    val received = mutableListOf<ReceivedDatagram>()
    try {
        memScoped {
            // Short receive timeout slices so cancellation is noticed quickly.
            val tv = alloc<timeval>()
            tv.tv_sec = 0
            tv.tv_usec = 250_000
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())

            val ttl = alloc<UByteVar>()
            ttl.value = 1u
            setsockopt(fd, IPPROTO_IP, IP_MULTICAST_TTL, ttl.ptr, sizeOf<UByteVar>().convert())

            val target = alloc<sockaddr_in>()
            target.sin_len = sizeOf<sockaddr_in>().convert()
            target.sin_family = AF_INET.convert()
            target.sin_port = WS_DISCOVERY_PORT.toNetworkOrder()

            fun sendTo(address: String, payload: ByteArray): Boolean {
                target.sin_addr.s_addr = inet_addr(address)
                val sent = payload.usePinned { pinned ->
                    sendto(
                        fd,
                        pinned.addressOf(0),
                        payload.size.convert(),
                        0,
                        target.ptr.reinterpret(),
                        sizeOf<sockaddr_in>().convert(),
                    )
                }
                return sent >= 0
            }

            var multicastError: String? = null
            for (payload in multicastPayloads) {
                if (!sendTo(WS_DISCOVERY_ADDRESS, payload)) {
                    multicastError = errnoMessage()
                    break
                }
            }
            if (multicastError != null) onMulticastError(multicastError)

            val unicast = unicastPlan(multicastError != null)
            if (multicastError != null && unicast.isEmpty()) {
                throw OnvifDiscoveryException("WS-Discovery sendto() failed: $multicastError")
            }
            // A host that can't be reached just fails its own sendto; the sweep goes on.
            unicast.forEach { (host, payload) -> sendTo(host, payload) }

            val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
            val buffer = ByteArray(65_535)
            val from = alloc<sockaddr_in>()
            val fromLength = alloc<socklen_tVar>()
            while (deadline.hasNotPassedNow()) {
                ensureActive()
                fromLength.value = sizeOf<sockaddr_in>().convert()
                val length = buffer.usePinned { pinned ->
                    recvfrom(fd, pinned.addressOf(0), buffer.size.convert(), 0, from.ptr.reinterpret(), fromLength.ptr)
                }
                if (length < 0) {
                    val error = errno
                    if (error == EAGAIN || error == EWOULDBLOCK || error == EINTR) continue
                    throw OnvifDiscoveryException("WS-Discovery recvfrom() failed: ${errnoMessage()}")
                }
                received.add(
                    ReceivedDatagram(
                        payload = buffer.copyOf(length.toInt()),
                        sourceAddress = inet_ntoa(from.sin_addr.readValue())?.toKString(),
                    ),
                )
            }
        }
    } finally {
        close(fd)
    }
    received
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun localIpv4Networks(): List<Ipv4Network> = memScoped {
    val list = alloc<CPointerVar<ifaddrs>>()
    if (getifaddrs(list.ptr) != 0) return@memScoped emptyList()
    val networks = mutableListOf<Ipv4Network>()
    try {
        var current: CPointer<ifaddrs>? = list.value
        while (current != null) {
            val entry = current.pointed
            val flags = entry.ifa_flags.toInt()
            val addr = entry.ifa_addr
            val mask = entry.ifa_netmask
            if (addr != null && mask != null &&
                addr.pointed.sa_family.toInt() == AF_INET &&
                flags and IFF_UP != 0 && flags and IFF_LOOPBACK == 0
            ) {
                val ip = swapBytes(addr.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr)
                val netmask = swapBytes(mask.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr)
                networks.add(Ipv4Network(ip, netmask.countOneBits()))
            }
            current = entry.ifa_next
        }
    } finally {
        freeifaddrs(list.value)
    }
    networks
}

// s_addr is in network order; iOS devices are little-endian.
private fun swapBytes(value: UInt): UInt =
    ((value and 0xFFu) shl 24) or ((value and 0xFF00u) shl 8) or
        ((value shr 8) and 0xFF00u) or ((value shr 24) and 0xFFu)

// iOS devices are little-endian, so swap to network (big-endian) byte order.
private fun Int.toNetworkOrder(): UShort = (((this and 0xFF) shl 8) or ((this shr 8) and 0xFF)).toUShort()

@OptIn(ExperimentalForeignApi::class)
private fun errnoMessage(): String = "errno=$errno (${strerror(errno)?.toKString()})"
