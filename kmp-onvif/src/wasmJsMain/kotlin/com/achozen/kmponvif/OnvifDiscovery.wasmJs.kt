package com.achozen.kmponvif

// Browsers cannot open UDP sockets.
internal actual val isMulticastDiscoverySupported: Boolean = false

internal actual suspend fun probeAndCollect(
    multicastPayloads: List<ByteArray>,
    unicastPlan: (multicastFailed: Boolean) -> List<Pair<String, ByteArray>>,
    timeoutMillis: Long,
    onMulticastError: (String) -> Unit,
): List<ReceivedDatagram> = throw OnvifDiscoveryUnsupportedException("Wasm")

internal actual fun localIpv4Networks(): List<Ipv4Network> = emptyList()
