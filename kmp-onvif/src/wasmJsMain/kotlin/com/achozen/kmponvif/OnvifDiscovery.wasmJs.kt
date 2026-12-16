package com.achozen.kmponvif

// Browsers cannot open UDP sockets.
internal actual val isMulticastDiscoverySupported: Boolean = false

internal actual suspend fun multicastProbe(
    payloads: List<ByteArray>,
    timeoutMillis: Long,
): List<ReceivedDatagram> = throw OnvifDiscoveryUnsupportedException("Wasm")
