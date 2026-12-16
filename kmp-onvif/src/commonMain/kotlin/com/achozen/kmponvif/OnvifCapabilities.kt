package com.achozen.kmponvif

/** One ONVIF service the camera offers, with the capabilities it reports for it. */
public data class OnvifServiceCapabilities(
    val service: OnvifService,
    /** Friendly name such as "Media2" or "Events"; the namespace when the service is unknown. */
    val name: String,
    /**
     * Capabilities flattened to `key -> value`, e.g. `MaximumNumberOfProfiles -> 6`,
     * `Network.IPFilter -> false`, `WSPullPointSupport -> true`.
     */
    val capabilities: Map<String, String>,
)

public data class OnvifVideoSource(
    val token: String,
    val framerate: Float?,
    val width: Int?,
    val height: Int?,
)

public data class OnvifImagingInfo(
    val videoSourceToken: String,
    /** Imaging settings flattened to `key -> value`, e.g. `Brightness -> 50`, `IrCutFilter -> AUTO`. */
    val settings: Map<String, String>,
)

public data class OnvifPtzNode(
    val token: String,
    val name: String?,
    /** Node properties flattened to `key -> value` (supported spaces, MaximumNumberOfPresets, HomeSupported...). */
    val properties: Map<String, String>,
)

/**
 * Everything the camera reports about itself over ONVIF. Each part is read independently, so a
 * part the camera doesn't support or refuses is left empty and its error is kept in [errors].
 */
public data class OnvifCapabilityReport(
    val deviceInformation: OnvifDeviceInformation?,
    val hostname: String?,
    /** ONVIF scopes, e.g. `onvif://www.onvif.org/name/Camera`, `onvif://www.onvif.org/Profile/Streaming`. */
    val scopes: List<String>,
    val services: List<OnvifServiceCapabilities>,
    val profiles: List<MediaProfile>,
    val videoSources: List<OnvifVideoSource>,
    val imaging: List<OnvifImagingInfo>,
    val ptzNodes: List<OnvifPtzNode>,
    val eventProperties: OnvifEventProperties?,
    /** Part name ("Scopes", "Imaging", "Events"...) -> why it could not be read. */
    val errors: Map<String, String>,
)

internal object OnvifCapabilityCommands {
    private const val DEVICE_NS = "http://www.onvif.org/ver10/device/wsdl"
    const val MEDIA1_NS = "http://www.onvif.org/ver10/media/wsdl"
    const val MEDIA2_NS = "http://www.onvif.org/ver20/media/wsdl"
    const val IMAGING_NS = "http://www.onvif.org/ver20/imaging/wsdl"
    private const val PTZ_NS = "http://www.onvif.org/ver20/ptz/wsdl"

    private const val start =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\"><soap:Body>"
    private const val end = "</soap:Body></soap:Envelope>"

    const val getServicesWithCapabilities: String =
        start + "<GetServices xmlns=\"$DEVICE_NS\"><IncludeCapability>true</IncludeCapability></GetServices>" + end
    const val getScopes: String = start + "<GetScopes xmlns=\"$DEVICE_NS\"/>" + end
    const val getVideoSources: String = start + "<GetVideoSources xmlns=\"$MEDIA1_NS\"/>" + end
    const val getVideoSourceConfigurations2: String = start + "<GetVideoSourceConfigurations xmlns=\"$MEDIA2_NS\"/>" + end
    const val getPtzNodes: String = start + "<GetNodes xmlns=\"$PTZ_NS\"/>" + end

    fun getImagingSettings(videoSourceToken: String): String =
        start +
            "<GetImagingSettings xmlns=\"$IMAGING_NS\">" +
            "<VideoSourceToken>${OnvifCommands.escapeXml(videoSourceToken)}</VideoSourceToken>" +
            "</GetImagingSettings>" +
            end
}

internal fun parseServicesWithCapabilities(xml: String): List<OnvifServiceCapabilities> =
    parseXmlTree(xml).soapBodyContent().childrenNamed("Service").map { node ->
        val namespace = node.childText("Namespace").orEmpty()
        val version = node.child("Version")
        OnvifServiceCapabilities(
            service = OnvifService(
                namespace = namespace,
                xAddr = node.childText("XAddr").orEmpty(),
                version = OnvifVersion(
                    major = version?.childText("Major")?.toIntOrNull() ?: 0,
                    minor = version?.childText("Minor")?.toIntOrNull() ?: 0,
                ),
            ),
            name = onvifServiceName(namespace),
            // tds:Capabilities wraps the service's own Capabilities element.
            capabilities = node.child("Capabilities")?.let { wrapper ->
                (wrapper.children.singleOrNull() ?: wrapper).flatten()
            }.orEmpty(),
        )
    }

internal fun parseScopes(xml: String): List<String> =
    parseXmlTree(xml).soapBodyContent().childrenNamed("Scopes").mapNotNull { it.childText("ScopeItem") }

internal fun parseVideoSources(xml: String): List<OnvifVideoSource> =
    parseXmlTree(xml).soapBodyContent().childrenNamed("VideoSources").mapNotNull { node ->
        val token = node.attribute("token") ?: return@mapNotNull null
        OnvifVideoSource(
            token = token,
            framerate = node.childText("Framerate")?.toFloatOrNull(),
            width = node.child("Resolution")?.childText("Width")?.toIntOrNull(),
            height = node.child("Resolution")?.childText("Height")?.toIntOrNull(),
        )
    }

/** Media2 has no GetVideoSources; the source tokens come from the video source configurations. */
internal fun parseVideoSourceConfigurations2(xml: String): List<OnvifVideoSource> =
    parseXmlTree(xml).soapBodyContent().childrenNamed("Configurations").mapNotNull { node ->
        val token = node.childText("SourceToken") ?: return@mapNotNull null
        val bounds = node.child("Bounds")
        OnvifVideoSource(
            token = token,
            framerate = null,
            width = bounds?.attribute("width")?.toIntOrNull(),
            height = bounds?.attribute("height")?.toIntOrNull(),
        )
    }.distinctBy { it.token }

internal fun parseImagingSettings(xml: String): Map<String, String> =
    parseXmlTree(xml).soapBodyContent().child("ImagingSettings")?.flatten().orEmpty()

internal fun parsePtzNodes(xml: String): List<OnvifPtzNode> =
    parseXmlTree(xml).soapBodyContent().childrenNamed("PTZNode").map { node ->
        OnvifPtzNode(
            token = node.attribute("token").orEmpty(),
            name = node.childText("Name"),
            properties = node.flatten().filterKeys { it != "token" && it != "Name" },
        )
    }

internal fun onvifServiceName(namespace: String): String = when (namespace) {
    "http://www.onvif.org/ver10/device/wsdl" -> "Device"
    "http://www.onvif.org/ver10/media/wsdl" -> "Media"
    "http://www.onvif.org/ver20/media/wsdl" -> "Media2"
    "http://www.onvif.org/ver10/events/wsdl" -> "Events"
    "http://www.onvif.org/ver20/ptz/wsdl" -> "PTZ"
    "http://www.onvif.org/ver20/imaging/wsdl" -> "Imaging"
    "http://www.onvif.org/ver20/analytics/wsdl" -> "Analytics"
    "http://www.onvif.org/ver10/deviceIO/wsdl" -> "Device IO"
    "http://www.onvif.org/ver10/recording/wsdl" -> "Recording"
    "http://www.onvif.org/ver10/search/wsdl" -> "Search"
    "http://www.onvif.org/ver10/replay/wsdl" -> "Replay"
    "http://www.onvif.org/ver10/receiver/wsdl" -> "Receiver"
    "http://www.onvif.org/ver10/display/wsdl" -> "Display"
    "http://www.onvif.org/ver10/thermal/wsdl" -> "Thermal"
    "http://www.onvif.org/ver10/accesscontrol/wsdl" -> "Access Control"
    "http://www.onvif.org/ver10/doorcontrol/wsdl" -> "Door Control"
    "http://www.onvif.org/ver10/accessrules/wsdl" -> "Access Rules"
    "http://www.onvif.org/ver10/credential/wsdl" -> "Credential"
    "http://www.onvif.org/ver10/schedule/wsdl" -> "Schedule"
    "http://www.onvif.org/ver10/advancedsecurity/wsdl" -> "Advanced Security"
    "http://www.onvif.org/ver10/provisioning/wsdl" -> "Provisioning"
    "http://www.onvif.org/ver10/uplink/wsdl" -> "Uplink"
    "http://www.onvif.org/ver10/appmgmt/wsdl" -> "App Management"
    else -> namespace
}
