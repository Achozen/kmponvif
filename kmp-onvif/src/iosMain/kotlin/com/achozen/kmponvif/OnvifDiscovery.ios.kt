package com.achozen.kmponvif

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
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
// NSLocalNetworkUsageDescription in Info.plist. Without the entitlement sendto() fails and
// discover() throws OnvifDiscoveryException.
@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun multicastProbe(
    payloads: List<ByteArray>,
    timeoutMillis: Long,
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
            target.sin_addr.s_addr = inet_addr(WS_DISCOVERY_ADDRESS)

            payloads.forEach { payload ->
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
                if (sent < 0) {
                    throw OnvifDiscoveryException("WS-Discovery sendto() failed: ${errnoMessage()}")
                }
            }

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

// iOS devices are little-endian, so swap to network (big-endian) byte order.
private fun Int.toNetworkOrder(): UShort = (((this and 0xFF) shl 8) or ((this shr 8) and 0xFF)).toUShort()

@OptIn(ExperimentalForeignApi::class)
private fun errnoMessage(): String = "errno=$errno (${strerror(errno)?.toKString()})"

