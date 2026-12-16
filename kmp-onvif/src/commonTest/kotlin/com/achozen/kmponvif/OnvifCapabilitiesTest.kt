package com.achozen.kmponvif

import kotlin.test.Test
import kotlin.test.assertEquals

class OnvifCapabilitiesTest {
    private fun envelope(body: String) =
        "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\" " +
            "xmlns:tt=\"http://www.onvif.org/ver10/schema\" xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\" " +
            "xmlns:tev=\"http://www.onvif.org/ver10/events/wsdl\" xmlns:timg=\"http://www.onvif.org/ver20/imaging/wsdl\" " +
            "xmlns:tptz=\"http://www.onvif.org/ver20/ptz/wsdl\"><s:Body>$body</s:Body></s:Envelope>"

    @Test
    fun parsesServicesWithFlattenedCapabilities() {
        val services = parseServicesWithCapabilities(
            envelope(
                "<tds:GetServicesResponse>" +
                    "<tds:Service><tds:Namespace>http://www.onvif.org/ver10/device/wsdl</tds:Namespace>" +
                    "<tds:XAddr>http://cam/onvif/device_service</tds:XAddr>" +
                    "<tds:Capabilities><tds:Capabilities>" +
                    "<tds:Network IPFilter=\"false\" ZeroConfiguration=\"true\"/>" +
                    "<tds:System DiscoveryResolve=\"true\" FirmwareUpgrade=\"true\"/>" +
                    "</tds:Capabilities></tds:Capabilities>" +
                    "<tds:Version><tt:Major>2</tt:Major><tt:Minor>60</tt:Minor></tds:Version></tds:Service>" +
                    "<tds:Service><tds:Namespace>http://www.onvif.org/ver10/events/wsdl</tds:Namespace>" +
                    "<tds:XAddr>http://cam/onvif/event_service</tds:XAddr>" +
                    "<tds:Capabilities><tev:Capabilities WSSubscriptionPolicySupport=\"false\" " +
                    "WSPullPointSupport=\"true\" MaxPullPoints=\"10\"/></tds:Capabilities>" +
                    "<tds:Version><tt:Major>2</tt:Major><tt:Minor>60</tt:Minor></tds:Version></tds:Service>" +
                    "</tds:GetServicesResponse>",
            ),
        )

        assertEquals(listOf("Device", "Events"), services.map { it.name })
        assertEquals(OnvifVersion(2, 60), services[0].service.version)
        assertEquals(
            mapOf(
                "Network.IPFilter" to "false",
                "Network.ZeroConfiguration" to "true",
                "System.DiscoveryResolve" to "true",
                "System.FirmwareUpgrade" to "true",
            ),
            services[0].capabilities,
        )
        assertEquals("true", services[1].capabilities["WSPullPointSupport"])
        assertEquals("10", services[1].capabilities["MaxPullPoints"])
    }

    @Test
    fun parsesScopesVideoSourcesImagingAndPtzNodes() {
        assertEquals(
            listOf("onvif://www.onvif.org/name/Dahua", "onvif://www.onvif.org/Profile/Streaming"),
            parseScopes(
                envelope(
                    "<tds:GetScopesResponse>" +
                        "<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>onvif://www.onvif.org/name/Dahua</tt:ScopeItem></tds:Scopes>" +
                        "<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>onvif://www.onvif.org/Profile/Streaming</tt:ScopeItem></tds:Scopes>" +
                        "</tds:GetScopesResponse>",
                ),
            ),
        )

        assertEquals(
            listOf(OnvifVideoSource("000", 25f, 2688, 1520)),
            parseVideoSources(
                envelope(
                    "<trt:GetVideoSourcesResponse><trt:VideoSources token=\"000\"><tt:Framerate>25.000000</tt:Framerate>" +
                        "<tt:Resolution><tt:Width>2688</tt:Width><tt:Height>1520</tt:Height></tt:Resolution>" +
                        "</trt:VideoSources></trt:GetVideoSourcesResponse>",
                ),
            ),
        )

        assertEquals(
            mapOf("Brightness" to "50", "IrCutFilter" to "AUTO", "WideDynamicRange.Mode" to "OFF"),
            parseImagingSettings(
                envelope(
                    "<timg:GetImagingSettingsResponse><timg:ImagingSettings>" +
                        "<tt:Brightness>50</tt:Brightness><tt:IrCutFilter>AUTO</tt:IrCutFilter>" +
                        "<tt:WideDynamicRange><tt:Mode>OFF</tt:Mode></tt:WideDynamicRange>" +
                        "</timg:ImagingSettings></timg:GetImagingSettingsResponse>",
                ),
            ),
        )

        val nodes = parsePtzNodes(
            envelope(
                "<tptz:GetNodesResponse><tptz:PTZNode token=\"PTZ1\" FixedHomePosition=\"false\">" +
                    "<tt:Name>Node</tt:Name><tt:MaximumNumberOfPresets>255</tt:MaximumNumberOfPresets>" +
                    "<tt:HomeSupported>true</tt:HomeSupported></tptz:PTZNode></tptz:GetNodesResponse>",
            ),
        )
        assertEquals("PTZ1", nodes.single().token)
        assertEquals("Node", nodes.single().name)
        assertEquals(
            mapOf("FixedHomePosition" to "false", "MaximumNumberOfPresets" to "255", "HomeSupported" to "true"),
            nodes.single().properties,
        )
    }
}
