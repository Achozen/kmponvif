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
)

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
        val payloads = buildList {
            repeat(config.repeatCount.coerceAtLeast(1)) { probes.forEach { add(it.encodeToByteArray()) } }
        }
        logger?.debug("discover: sending ${payloads.size} probes, listening ${config.timeoutMillis} ms")

        val datagrams = multicastProbe(payloads, config.timeoutMillis)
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
 * Sends every payload to [WS_DISCOVERY_ADDRESS]:[WS_DISCOVERY_PORT] from one ephemeral UDP socket
 * and returns every datagram that arrives on that socket within [timeoutMillis].
 */
internal expect suspend fun multicastProbe(payloads: List<ByteArray>, timeoutMillis: Long): List<ReceivedDatagram>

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
