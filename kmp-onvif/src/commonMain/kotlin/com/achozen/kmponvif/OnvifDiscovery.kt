package com.achozen.kmponvif

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * A camera (or other ONVIF device) that answered a WS-Discovery probe.
 *
 * Pass one of [xAddrs] to [OnvifDevice.connect] to talk to it.
 */
public data class DiscoveredOnvifDevice(
    /** Stable device id from the probe match, usually `urn:uuid:...`. */
    val endpointReference: String,
    /** Device service URLs, e.g. `http://192.168.1.10/onvif/device_service`. */
    val xAddrs: List<String>,
    /** WS-Discovery types, e.g. `dn:NetworkVideoTransmitter`. */
    val types: List<String>,
    /** ONVIF scopes, e.g. `onvif://www.onvif.org/name/Camera1`. */
    val scopes: List<String>,
    /** IP address the answer came from, when the platform reports it. */
    val sourceAddress: String? = null,
) {
    /** Name from the `onvif://www.onvif.org/name/` scope, if any. */
    val name: String? get() = scopeValue("name")

    /** Hardware/model from the `onvif://www.onvif.org/hardware/` scope, if any. */
    val hardware: String? get() = scopeValue("hardware")

    /** Location from the `onvif://www.onvif.org/location/` scope, if any. */
    val location: String? get() = scopeValue("location")

    /** First device service URL, preferring one whose host matches [sourceAddress]. */
    val preferredXAddr: String?
        get() = xAddrs.firstOrNull { sourceAddress != null && it.contains("//$sourceAddress") }
            ?: xAddrs.firstOrNull()

    private fun scopeValue(key: String): String? {
        val prefix = "onvif://www.onvif.org/$key/"
        return scopes.firstOrNull { it.startsWith(prefix, ignoreCase = true) }
            ?.substring(prefix.length)
            ?.let(::percentDecode)
            ?.takeIf { it.isNotBlank() }
    }
}

public data class OnvifDiscoveryConfig(
    /** How long to listen for answers after sending the probes. */
    val timeoutMillis: Long = 3_000,
    /**
     * WS-Discovery types to probe for. One probe is sent per entry. Some cameras answer only
     * `dn:NetworkVideoTransmitter`, others only `tds:Device`, so both are sent by default.
     */
    val probeTypes: List<OnvifProbeType> = listOf(OnvifProbeType.NETWORK_VIDEO_TRANSMITTER, OnvifProbeType.DEVICE),
    /** UDP is lossy: each probe is sent this many times. Answers are de-duplicated. */
    val repeatCount: Int = 2,
    /**
     * IPv4 addresses to also probe directly (unicast), e.g. cameras the app already knows.
     * Reaches them even where multicast does not, such as from an Android emulator.
     */
    val unicastHosts: List<String> = emptyList(),
    /** When to probe every address on the local IPv4 subnet by unicast. */
    val subnetScan: OnvifSubnetScan = OnvifSubnetScan.WHEN_MULTICAST_UNAVAILABLE,
)

/**
 * Unicast fallback for networks or apps that cannot multicast. The main case is iOS 14+ without
 * the `com.apple.developer.networking.multicast` entitlement: sending to 239.255.255.250 fails
 * there, but sending the same probe straight to each address on the subnet only needs the
 * Local Network permission, and cameras answer a directed probe the same way.
 *
 * Subnets wider than /24 are scanned only within the /24 around this device's own address.
 */
public enum class OnvifSubnetScan {
    NEVER,
    /** Scan only when the multicast probe could not be sent. */
    WHEN_MULTICAST_UNAVAILABLE,
    ALWAYS,
}

public enum class OnvifProbeType(internal val prefix: String, internal val namespace: String, internal val localName: String) {
    NETWORK_VIDEO_TRANSMITTER("dn", "http://www.onvif.org/ver10/network/wsdl", "NetworkVideoTransmitter"),
    DEVICE("tds", "http://www.onvif.org/ver10/device/wsdl", "Device"),
}

/**
 * Finds ONVIF devices on the local network with WS-Discovery (UDP multicast to
 * 239.255.255.250:3702).
 *
 * Supported on Android, iOS and JVM. On JS (browser and Node) and Wasm [isSupported] is false and
 * [discover] throws [OnvifDiscoveryUnsupportedException].
 */
public object OnvifDiscovery {
    public val isSupported: Boolean get() = isMulticastDiscoverySupported

    /**
     * Sends probes and collects answers until [OnvifDiscoveryConfig.timeoutMillis] has passed.
     * Devices are de-duplicated by endpoint reference.
     */
    @OptIn(ExperimentalUuidApi::class)
    public suspend fun discover(
        config: OnvifDiscoveryConfig = OnvifDiscoveryConfig(),
        logger: OnvifLogger? = null,
    ): List<DiscoveredOnvifDevice> {
        val probes = config.probeTypes.map { type ->
            buildProbeMessage(messageId = "urn:uuid:${Uuid.random()}", type = type)
        }
        val probeBytes = probes.map { it.encodeToByteArray() }
        val repeats = config.repeatCount.coerceAtLeast(1)
        val payloads = buildList { repeat(repeats) { addAll(probeBytes) } }
        logger?.debug("discover: sending ${payloads.size} probes, listening ${config.timeoutMillis} ms")

        val datagrams = probeAndCollect(
            multicastPayloads = payloads,
            unicastPlan = { multicastFailed ->
                val scan = when (config.subnetScan) {
                    OnvifSubnetScan.NEVER -> false
                    OnvifSubnetScan.WHEN_MULTICAST_UNAVAILABLE -> multicastFailed
                    OnvifSubnetScan.ALWAYS -> true
                }
                val known = config.unicastHosts.filter { parseIpv4(it) != null }.distinct()
                val subnet = if (scan) localIpv4Networks().flatMap { it.hostAddresses() } else emptyList()
                val subnetOnly = (subnet - known.toSet()).distinct()
                logger?.debug("discover: unicast to ${known.size} known hosts and ${subnetOnly.size} subnet hosts")
                buildList {
                    // Known hosts get the same repeats as multicast; a subnet sweep sends each probe once.
                    known.forEach { host -> repeat(repeats) { probeBytes.forEach { add(host to it) } } }
                    subnetOnly.forEach { host -> probeBytes.forEach { add(host to it) } }
                }
            },
            timeoutMillis = config.timeoutMillis,
            onMulticastError = { logger?.debug("discover: multicast unavailable: $it") },
        )
        logger?.debug("discover: received ${datagrams.size} datagrams")

        val matches = datagrams.flatMap { datagram ->
            try {
                parseProbeMatches(datagram.payload.decodeToString(), datagram.sourceAddress)
            } catch (error: Throwable) {
                logger?.debug("discover: ignoring unparsable answer from ${datagram.sourceAddress}: ${error.message}")
                emptyList()
            }
        }
        return mergeDiscoveredDevices(matches).also {
            logger?.debug("discover: found ${it.size} devices")
        }
    }
}

internal class ReceivedDatagram(val payload: ByteArray, val sourceAddress: String?)

internal const val WS_DISCOVERY_ADDRESS: String = "239.255.255.250"
internal const val WS_DISCOVERY_PORT: Int = 3702

internal expect val isMulticastDiscoverySupported: Boolean

/**
 * From one ephemeral UDP socket: sends every [multicastPayloads] entry to
 * [WS_DISCOVERY_ADDRESS]:[WS_DISCOVERY_PORT], then every (host, payload) pair that [unicastPlan]
 * returns to host:[WS_DISCOVERY_PORT], and returns every datagram that arrives within
 * [timeoutMillis].
 *
 * If the multicast send fails, [onMulticastError] is told why and [unicastPlan] gets `true`.
 * It throws [OnvifDiscoveryException] only when multicast failed and there is nothing to unicast.
 * A unicast send that fails (host unreachable) is skipped.
 */
internal expect suspend fun probeAndCollect(
    multicastPayloads: List<ByteArray>,
    unicastPlan: (multicastFailed: Boolean) -> List<Pair<String, ByteArray>>,
    timeoutMillis: Long,
    onMulticastError: (String) -> Unit,
): List<ReceivedDatagram>

/** IPv4 networks of the device's active, non-loopback interfaces. */
internal expect fun localIpv4Networks(): List<Ipv4Network>

/** An interface address plus its prefix length, e.g. 192.168.1.23/24. */
internal data class Ipv4Network(val address: UInt, val prefixLength: Int) {
    /**
     * Every usable host address on this network except our own. Wider than /24 is narrowed to the
     * /24 around [address] so a sweep stays at most 253 probes.
     */
    fun hostAddresses(): List<String> {
        if (isLinkLocalOrLoopback(address)) return emptyList()
        val prefix = prefixLength.coerceAtLeast(24)
        if (prefix >= 31) return emptyList()
        val mask = (0xFFFFFFFFu shl (32 - prefix))
        val network = address and mask
        val broadcast = network or mask.inv()
        return ((network + 1u) until broadcast).filter { it != address }.map(::formatIpv4)
    }
}

internal fun parseIpv4(value: String): UInt? {
    val parts = value.trim().split('.')
    if (parts.size != 4) return null
    var result = 0u
    for (part in parts) {
        val octet = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        result = (result shl 8) or octet.toUInt()
    }
    return result
}

internal fun formatIpv4(value: UInt): String =
    "${(value shr 24) and 0xFFu}.${(value shr 16) and 0xFFu}.${(value shr 8) and 0xFFu}.${value and 0xFFu}"

private fun isLinkLocalOrLoopback(address: UInt): Boolean {
    val first = address shr 24
    val second = (address shr 16) and 0xFFu
    return first == 127u || (first == 169u && second == 254u)
}

internal fun mergeDiscoveredDevices(matches: List<DiscoveredOnvifDevice>): List<DiscoveredOnvifDevice> =
    matches
        .groupBy { it.endpointReference.ifBlank { it.xAddrs.firstOrNull().orEmpty() } }
        .values
        .map { group ->
            val first = group.first()
            first.copy(
                xAddrs = group.flatMap { it.xAddrs }.distinct(),
                types = group.flatMap { it.types }.distinct(),
                scopes = group.flatMap { it.scopes }.distinct(),
                sourceAddress = group.firstNotNullOfOrNull { it.sourceAddress },
            )
        }
        .filter { it.xAddrs.isNotEmpty() }

private fun percentDecode(value: String): String {
    if (!value.contains('%')) return value
    val bytes = ArrayList<Byte>(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%' && i + 2 <= value.lastIndex) {
            val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
            if (hex != null) {
                bytes.add(hex.toByte())
                i += 3
                continue
            }
        }
        c.toString().encodeToByteArray().forEach { bytes.add(it) }
        i++
    }
    return bytes.toByteArray().decodeToString()
}
