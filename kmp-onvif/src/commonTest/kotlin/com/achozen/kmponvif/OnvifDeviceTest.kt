package com.achozen.kmponvif

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnvifDeviceTest {
    private val credentials = OnvifCredentials("admin", "secret")

    private fun envelope(body: String) =
        "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" " +
            "xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\" " +
            "xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\" " +
            "xmlns:tr2=\"http://www.onvif.org/ver20/media/wsdl\" " +
            "xmlns:tt=\"http://www.onvif.org/ver10/schema\"><s:Body>$body</s:Body></s:Envelope>"

    private fun service(namespace: String, path: String) =
        "<tds:Service><tds:Namespace>$namespace</tds:Namespace>" +
            "<tds:XAddr>http://10.0.0.5$path</tds:XAddr>" +
            "<tds:Version><tt:Major>2</tt:Major><tt:Minor>0</tt:Minor></tds:Version></tds:Service>"

    private val dateTimeResponse = envelope(
        "<tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime><tt:UTCDateTime>" +
            "<tt:Time><tt:Hour>0</tt:Hour><tt:Minute>0</tt:Minute><tt:Second>0</tt:Second></tt:Time>" +
            "<tt:Date><tt:Year>2030</tt:Year><tt:Month>1</tt:Month><tt:Day>1</tt:Day></tt:Date>" +
            "</tt:UTCDateTime></tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse>",
    )

    private class Recorded(val url: String, val body: String)

    private fun mockClient(
        mediaNamespaces: List<String>,
        recorded: MutableList<Recorded>,
        mediaResponse: (String) -> String,
    ): HttpClient = HttpClient(MockEngine { request ->
        val body = (request.body as TextContent).text
        recorded += Recorded(request.url.toString(), body)
        val response = when {
            "GetSystemDateAndTime" in body -> dateTimeResponse
            "GetServices" in body -> envelope(
                "<tds:GetServicesResponse>" +
                    service("http://www.onvif.org/ver10/device/wsdl", "/onvif/device_service") +
                    mediaNamespaces.joinToString("") { service(it, "/onvif/media") } +
                    "</tds:GetServicesResponse>",
            )
            else -> mediaResponse(body)
        }
        respond(response, HttpStatusCode.OK)
    })

    @Test
    fun usesMedia2GetProfilesAndSignsRequestsWhenDeviceAdvertisesMedia2() = runTest {
        val recorded = mutableListOf<Recorded>()
        val client = mockClient(
            mediaNamespaces = listOf(
                "http://www.onvif.org/ver10/media/wsdl",
                "http://www.onvif.org/ver20/media/wsdl",
                "http://www.onvif.org/ver20/ptz/wsdl",
            ),
            recorded = recorded,
        ) { body ->
            if ("GetProfiles" in body) {
                envelope(
                    "<tr2:GetProfilesResponse><tr2:Profiles token=\"P1\"><tr2:Name>main</tr2:Name>" +
                        "<tr2:Configurations><tr2:VideoEncoder token=\"E1\"><tt:Encoding>H264</tt:Encoding>" +
                        "<tt:Resolution><tt:Width>1280</tt:Width><tt:Height>720</tt:Height></tt:Resolution>" +
                        "<tt:RateControl><tt:FrameRateLimit>25.000000</tt:FrameRateLimit>" +
                        "<tt:BitrateLimit>2048</tt:BitrateLimit></tt:RateControl>" +
                        "</tr2:VideoEncoder><tr2:PTZ token=\"PTZ1\"/></tr2:Configurations></tr2:Profiles>" +
                        "</tr2:GetProfilesResponse>",
                )
            } else {
                envelope("<tptz:StopResponse xmlns:tptz=\"http://www.onvif.org/ver20/ptz/wsdl\"/>")
            }
        }

        val device = OnvifDevice.connect(
            baseUrl = "http://10.0.0.5/onvif/device_service",
            credentials = credentials,
            httpClient = client,
            transportConfig = OnvifTransportConfig(authMode = OnvifAuthMode.WS_USERNAME_TOKEN),
        ).device
        val profile = device.getProfiles().single()
        device.stopMove(profile)

        assertEquals(1280, profile.width)
        assertEquals(720, profile.height)
        assertEquals(25, profile.fps)
        assertEquals(2048, profile.bitrateKbps)
        assertEquals("PTZ1", profile.ptzConfigurationToken)
        // Clock probe goes first and unsigned; everything after it carries the UsernameToken.
        assertTrue("GetSystemDateAndTime" in recorded[0].body)
        assertFalse("wsse:Security" in recorded[0].body)
        assertTrue("GetServices" in recorded[1].body)
        assertTrue("wsse:Security" in recorded[1].body)
        val getProfiles = recorded[2].body
        assertTrue("<GetProfiles xmlns=\"http://www.onvif.org/ver20/media/wsdl\"><Type>All</Type>" in getProfiles)
        assertTrue("wsse:Security" in getProfiles)
        // Timestamps follow the device clock (2030), not the local one.
        assertTrue("<wsu:Created>2030-01-01T00:0" in getProfiles, getProfiles)
        // PTZ calls are signed too.
        val stop = recorded.first { "<Stop " in it.body }.body
        assertTrue("wsse:Security" in stop, stop)
    }

    @Test
    fun fallsBackToMedia1WhenOnlyMedia1IsAdvertised() = runTest {
        val recorded = mutableListOf<Recorded>()
        val client = mockClient(
            mediaNamespaces = listOf("http://www.onvif.org/ver10/media/wsdl"),
            recorded = recorded,
        ) { body ->
            if ("GetProfiles" in body) {
                envelope(
                    "<trt:GetProfilesResponse><trt:Profiles token=\"a&amp;b\"><tt:Name>main</tt:Name>" +
                        "</trt:Profiles></trt:GetProfilesResponse>",
                )
            } else {
                envelope(
                    "<trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>rtsp://192.168.0.2/live</tt:Uri>" +
                        "</trt:MediaUri></trt:GetStreamUriResponse>",
                )
            }
        }

        val device = OnvifDevice.connect(
            baseUrl = "http://10.0.0.5/onvif/device_service",
            credentials = credentials,
            httpClient = client,
        ).device
        val profile = device.getProfiles().single()
        val uri = device.getStreamUri(profile)

        assertEquals("a&b", profile.token)
        assertEquals("rtsp://10.0.0.5/live", uri)
        val getProfiles = recorded.first { "GetProfiles" in it.body }.body
        assertTrue("<GetProfiles xmlns=\"http://www.onvif.org/ver10/media/wsdl\"/>" in getProfiles)
        val getStreamUri = recorded.first { "GetStreamUri" in it.body }.body
        assertTrue("<GetStreamUri xmlns=\"http://www.onvif.org/ver10/media/wsdl\">" in getStreamUri)
        assertTrue("<ProfileToken>a&amp;b</ProfileToken>" in getStreamUri)
        // Default auth mode (HTTP auth): no clock probe and no WS-Security header.
        assertFalse(recorded.any { "wsse:Security" in it.body })
        assertFalse(recorded.any { "GetSystemDateAndTime" in it.body })
    }

    @Test
    fun mapsNotAuthorizedSoapFaultToUnauthorized() = runTest {
        val client = HttpClient(MockEngine {
            respond(
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" " +
                    "xmlns:ter=\"http://www.onvif.org/ver10/error\"><s:Body><s:Fault><s:Code>" +
                    "<s:Value>s:Sender</s:Value><s:Subcode><s:Value>ter:NotAuthorized</s:Value></s:Subcode>" +
                    "</s:Code></s:Fault></s:Body></s:Envelope>",
                HttpStatusCode.BadRequest,
            )
        })

        assertFailsWith<OnvifUnauthorizedException> {
            OnvifDevice.connect(
                baseUrl = "http://10.0.0.5/onvif/device_service",
                credentials = credentials,
                httpClient = client,
                transportConfig = OnvifTransportConfig(authMode = OnvifAuthMode.WS_USERNAME_TOKEN),
            )
        }
    }
}
