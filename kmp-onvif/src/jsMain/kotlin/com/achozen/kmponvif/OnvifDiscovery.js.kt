package com.achozen.kmponvif

// Browsers cannot open UDP sockets. Node could use the dgram module; not done in this first cut.
internal actual val isMulticastDiscoverySupported: Boolean = false

internal actual suspend fun multicastProbe(
    payloads: List<ByteArray>,
    timeoutMillis: Long,
): List<ReceivedDatagram> = throw OnvifDiscoveryUnsupportedException("JS")
