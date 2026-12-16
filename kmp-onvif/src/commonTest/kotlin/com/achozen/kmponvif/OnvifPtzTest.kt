package com.achozen.kmponvif

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class OnvifPtzTest {
    private val profile = MediaProfile(token = "profile_1", name = "Main", videoEncoding = "H264")

    @Test
    fun parsesPresetsResponse() {
        val presets = parsePtzPresets(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <S:Body>
                <tptz:GetPresetsResponse>
                  <tptz:Preset token="1">
                    <tt:Name>Door</tt:Name>
                    <tt:PTZPosition>
                      <tt:PanTilt x="0.25" y="-0.5" space="http://www.onvif.org/ver10/tptz/PanTiltSpaces/PositionGenericSpace"/>
                      <tt:Zoom x="0.1" space="http://www.onvif.org/ver10/tptz/ZoomSpaces/PositionGenericSpace"/>
                    </tt:PTZPosition>
                  </tptz:Preset>
                  <tptz:Preset token="2">
                    <tt:Name>Garden</tt:Name>
                  </tptz:Preset>
                </tptz:GetPresetsResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )

        assertEquals(2, presets.size)
        assertEquals("1", presets[0].token)
        assertEquals("Door", presets[0].name)
        assertEquals(0.25f, presets[0].position?.pan)
        assertEquals(-0.5f, presets[0].position?.tilt)
        assertEquals(0.1f, presets[0].position?.zoom)
        assertEquals("Garden", presets[1].name)
        assertNull(presets[1].position)
    }

    @Test
    fun parsesEmptyPresetsResponse() {
        val presets = parsePtzPresets(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
              <S:Body><tptz:GetPresetsResponse/></S:Body>
            </S:Envelope>
            """.trimIndent(),
        )
        assertTrue(presets.isEmpty())
    }

    @Test
    fun parsesSetPresetResponse() {
        val token = parseSetPresetToken(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
              <S:Body>
                <tptz:SetPresetResponse><tptz:PresetToken>7</tptz:PresetToken></tptz:SetPresetResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )
        assertEquals("7", token)
    }

    @Test
    fun parsesPtzConfigurationTokenFromProfiles() {
        val profiles = parseProfiles(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <S:Body>
                <trt:GetProfilesResponse>
                  <trt:Profiles token="ptz_profile">
                    <tt:Name>PTZ</tt:Name>
                    <tt:PTZConfiguration token="ptz_cfg"><tt:Name>cfg</tt:Name></tt:PTZConfiguration>
                  </trt:Profiles>
                  <trt:Profiles token="fixed_profile">
                    <tt:Name>Fixed</tt:Name>
                  </trt:Profiles>
                </trt:GetProfilesResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )
        assertEquals("ptz_cfg", profiles[0].ptzConfigurationToken)
        assertTrue(profiles[0].canPtz())
        assertFalse(profiles[1].canPtz())
    }

    @Test
    fun buildsContinuousMoveRequest() {
        val body = OnvifCommands.ptzContinuousMove(
            "profile_1",
            PtzVector(pan = 0.5f, tilt = -0.5f, zoom = 0.25f),
            timeout = 2.seconds,
        )
        assertContains(body, "<ContinuousMove xmlns=\"http://www.onvif.org/ver20/ptz/wsdl\">")
        assertContains(body, "<ProfileToken>profile_1</ProfileToken>")
        assertContains(body, "<PanTilt xmlns=\"http://www.onvif.org/ver10/schema\" x=\"0.5\" y=\"-0.5\"/>")
        assertContains(body, "<Zoom xmlns=\"http://www.onvif.org/ver10/schema\" x=\"0.25\"/>")
        assertContains(body, "<Timeout>PT2S</Timeout>")
    }

    @Test
    fun zoomOnlyMoveOmitsPanTilt() {
        val body = OnvifCommands.ptzContinuousMove("p", PtzVector(zoom = -1f), timeout = null)
        assertFalse(body.contains("PanTilt"))
        assertFalse(body.contains("Timeout"))
        assertContains(body, "<Velocity><Zoom ")
    }

    @Test
    fun escapesPresetName() {
        val body = OnvifCommands.ptzSetPreset("p", presetName = "Front & <back>", presetToken = null)
        assertContains(body, "<PresetName>Front &amp; &lt;back&gt;</PresetName>")
        assertFalse(body.contains("<PresetToken>"))
    }

    @Test
    fun sendsPtzCommandsToPtzEndpoint() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val client = HttpClient(MockEngine) {
            engine {
                addHandler { request ->
                    requests += request
                    val body = (request.body as TextContent).text
                    val response = when {
                        body.contains("GetServices") -> servicesResponse
                        body.contains("SetPreset") -> setPresetResponse
                        else -> emptyResponse
                    }
                    respond(response, HttpStatusCode.OK)
                }
            }
        }

        val device = OnvifDevice.connect(
            baseUrl = "http://10.0.0.5/onvif/device_service",
            httpClient = client,
        ).device

        assertTrue(device.supportsPtz)
        device.continuousMove(profile, PtzVector(pan = 1f))
        device.stopMove(profile)
        val token = device.setPreset(profile, name = "Gate")

        assertEquals("42", token)
        val ptzRequests = requests.drop(1)
        assertEquals(3, ptzRequests.size)
        ptzRequests.forEach { assertEquals("/onvif/ptz_service", it.url.encodedPath) }
        assertContains((ptzRequests[1].body as TextContent).text, "<PanTilt>true</PanTilt><Zoom>true</Zoom>")
    }

    @Test
    fun ptzRequestsCarryWsSecurityCredentials() = runTest {
        val bodies = mutableListOf<String>()
        val client = HttpClient(MockEngine) {
            engine {
                addHandler { request ->
                    val body = (request.body as TextContent).text
                    bodies += body
                    respond(if (body.contains("GetServices")) servicesResponse else emptyResponse, HttpStatusCode.OK)
                }
            }
        }
        val device = OnvifDevice.connect(
            baseUrl = "http://10.0.0.5/onvif/device_service",
            credentials = OnvifCredentials("admin", "secret"),
            httpClient = client,
            transportConfig = OnvifTransportConfig(authMode = OnvifAuthMode.WS_USERNAME_TOKEN),
        ).device

        device.stopMove(profile)

        val stopBody = bodies.last { it.contains("<Stop ") }
        assertContains(stopBody, "UsernameToken")
    }

    @Test
    fun ptzFailsWhenServiceMissing() = runTest {
        val client = HttpClient(MockEngine) {
            engine {
                addHandler { respond(servicesResponse.replace(ptzServiceXml, ""), HttpStatusCode.OK) }
            }
        }
        val device = OnvifDevice.connect("http://10.0.0.5/onvif/device_service", httpClient = client).device

        assertFalse(device.supportsPtz)
        assertFailsWith<OnvifServiceUnavailableException> { device.stopMove(profile) }
    }

    private fun assertContains(text: String, expected: String) {
        assertTrue(text.contains(expected), "Expected <$expected> in:\n$text")
    }

    private companion object {
        val ptzServiceXml = """
            <tds:Service>
              <tds:Namespace>http://www.onvif.org/ver20/ptz/wsdl</tds:Namespace>
              <tds:XAddr>http://192.168.1.10/onvif/ptz_service</tds:XAddr>
              <tds:Version><tt:Major>2</tt:Major><tt:Minor>5</tt:Minor></tds:Version>
            </tds:Service>
        """.trimIndent()

        val servicesResponse = """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <s:Body>
                <tds:GetServicesResponse>
                  <tds:Service>
                    <tds:Namespace>http://www.onvif.org/ver10/device/wsdl</tds:Namespace>
                    <tds:XAddr>http://192.168.1.10/onvif/device_service</tds:XAddr>
                    <tds:Version><tt:Major>2</tt:Major><tt:Minor>6</tt:Minor></tds:Version>
                  </tds:Service>
                  $ptzServiceXml
                </tds:GetServicesResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        const val setPresetResponse = """<S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"><S:Body><tptz:SetPresetResponse><tptz:PresetToken>42</tptz:PresetToken></tptz:SetPresetResponse></S:Body></S:Envelope>"""

        const val emptyResponse = """<S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope"><S:Body/></S:Envelope>"""
    }
}
