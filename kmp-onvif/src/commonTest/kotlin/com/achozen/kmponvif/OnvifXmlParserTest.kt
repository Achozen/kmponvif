package com.achozen.kmponvif

import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OnvifXmlParserTest {
    @Test
    fun parsesServicesResponse() {
        val services = parseServices(
            """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <s:Body>
                <tds:GetServicesResponse>
                  <tds:Service>
                    <tds:Namespace>http://www.onvif.org/ver10/device/wsdl</tds:Namespace>
                    <tds:XAddr>http://192.168.1.10/onvif/device_service</tds:XAddr>
                    <tds:Version>
                      <tt:Major>2</tt:Major>
                      <tt:Minor>6</tt:Minor>
                    </tds:Version>
                  </tds:Service>
                  <tds:Service>
                    <tds:Namespace>http://www.onvif.org/ver20/media/wsdl</tds:Namespace>
                    <tds:XAddr>http://192.168.1.10/onvif/media_service</tds:XAddr>
                    <tds:Version>
                      <tt:Major>2</tt:Major>
                      <tt:Minor>10</tt:Minor>
                    </tds:Version>
                  </tds:Service>
                </tds:GetServicesResponse>
              </s:Body>
            </s:Envelope>
            """.trimIndent(),
        )

        assertEquals(2, services.size)
        assertEquals("http://www.onvif.org/ver20/media/wsdl", services[1].namespace)
        assertEquals("/onvif/media_service", Url(services[1].xAddr).encodedPath)
    }

    @Test
    fun parsesProfilesResponse() {
        val profiles = parseProfiles(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <S:Body>
                <trt:GetProfilesResponse>
                  <trt:Profiles token="profile_1">
                    <tt:Name>Main stream</tt:Name>
                    <tt:VideoEncoderConfiguration token="encoder_1">
                      <tt:Encoding>H264</tt:Encoding>
                    </tt:VideoEncoderConfiguration>
                  </trt:Profiles>
                </trt:GetProfilesResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )

        assertEquals(1, profiles.size)
        assertEquals("profile_1", profiles.first().token)
        assertEquals("H264", profiles.first().videoEncoding)
    }

    @Test
    fun parsesDeviceInformationResponse() {
        val info = parseDeviceInformation(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl">
              <S:Body>
                <tds:GetDeviceInformationResponse>
                  <tds:Manufacturer>Acme</tds:Manufacturer>
                  <tds:Model>Cam 4K</tds:Model>
                  <tds:FirmwareVersion>1.2.3</tds:FirmwareVersion>
                  <tds:SerialNumber>ABC123</tds:SerialNumber>
                  <tds:HardwareId>HW-42</tds:HardwareId>
                </tds:GetDeviceInformationResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )

        assertEquals("Acme", info.manufacturer)
        assertEquals("Cam 4K", info.model)
    }

    @Test
    fun parsesMedia1ProfileEncoderDetails() {
        val profiles = parseProfiles(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <S:Body>
                <trt:GetProfilesResponse>
                  <trt:Profiles token="profile_1" fixed="true">
                    <tt:Name>Main stream</tt:Name>
                    <tt:VideoSourceConfiguration token="vs"><tt:Name>vs</tt:Name></tt:VideoSourceConfiguration>
                    <tt:VideoEncoderConfiguration token="encoder_1">
                      <tt:Name>enc</tt:Name>
                      <tt:UseCount>1</tt:UseCount>
                      <tt:Encoding>H264</tt:Encoding>
                      <tt:Resolution><tt:Width>2560</tt:Width><tt:Height>1440</tt:Height></tt:Resolution>
                      <tt:Quality>4</tt:Quality>
                      <tt:RateControl>
                        <tt:FrameRateLimit>20</tt:FrameRateLimit>
                        <tt:EncodingInterval>1</tt:EncodingInterval>
                        <tt:BitrateLimit>6144</tt:BitrateLimit>
                      </tt:RateControl>
                    </tt:VideoEncoderConfiguration>
                  </trt:Profiles>
                  <trt:Profiles token="profile_2">
                    <tt:Name>No encoder</tt:Name>
                  </trt:Profiles>
                </trt:GetProfilesResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )

        assertEquals(2, profiles.size)
        assertEquals(2560, profiles[0].width)
        assertEquals(1440, profiles[0].height)
        assertEquals(20, profiles[0].fps)
        assertEquals(6144, profiles[0].bitrateKbps)
        assertEquals(null, profiles[1].width)
        assertEquals(null, profiles[1].fps)
    }

    @Test
    fun parsesMedia2ProfilesResponse() {
        val profiles = parseProfiles2(
            """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tr2="http://www.onvif.org/ver20/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <s:Body>
                <tr2:GetProfilesResponse>
                  <tr2:Profiles token="Profile_1" fixed="true">
                    <tr2:Name>mainStream</tr2:Name>
                    <tr2:Configurations>
                      <tr2:VideoSource token="VideoSource_1"><tt:Name>VideoSource_1</tt:Name></tr2:VideoSource>
                      <tr2:VideoEncoder token="VideoEncoder_1" GovLength="50" Profile="Main">
                        <tt:Name>VideoEncoder_1</tt:Name>
                        <tt:UseCount>1</tt:UseCount>
                        <tt:Encoding>H265</tt:Encoding>
                        <tt:Resolution><tt:Width>1920</tt:Width><tt:Height>1080</tt:Height></tt:Resolution>
                        <tt:RateControl ConstantBitRate="false">
                          <tt:FrameRateLimit>25.000000</tt:FrameRateLimit>
                          <tt:BitrateLimit>4096</tt:BitrateLimit>
                        </tt:RateControl>
                        <tt:Quality>5</tt:Quality>
                      </tr2:VideoEncoder>
                      <tr2:PTZ token="PTZ_1"><tt:Name>ptz</tt:Name></tr2:PTZ>
                    </tr2:Configurations>
                  </tr2:Profiles>
                  <tr2:Profiles token="Profile_2">
                    <tr2:Name>subStream</tr2:Name>
                  </tr2:Profiles>
                </tr2:GetProfilesResponse>
              </s:Body>
            </s:Envelope>
            """.trimIndent(),
        )

        assertEquals(2, profiles.size)
        val main = profiles[0]
        assertEquals("Profile_1", main.token)
        assertEquals("mainStream", main.name)
        assertEquals("H265", main.videoEncoding)
        assertEquals(1920, main.width)
        assertEquals(1080, main.height)
        assertEquals(25, main.fps)
        assertEquals(4096, main.bitrateKbps)
        assertEquals("PTZ_1", main.ptzConfigurationToken)
        assertEquals("subStream", profiles[1].name)
        assertEquals(null, profiles[1].videoEncoding)
    }

    @Test
    fun parsesMedia1StreamUriResponse() {
        val uri = parseStreamUri1(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <S:Body>
                <trt:GetStreamUriResponse>
                  <trt:MediaUri>
                    <tt:Uri>rtsp://192.168.1.10:554/stream1</tt:Uri>
                    <tt:InvalidAfterConnect>false</tt:InvalidAfterConnect>
                    <tt:Timeout>PT0S</tt:Timeout>
                  </trt:MediaUri>
                </trt:GetStreamUriResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )

        assertEquals("rtsp://192.168.1.10:554/stream1", uri)
    }

    @Test
    fun parsesSystemDateAndTime() {
        val epoch = parseSystemDateAndTimeUtc(
            """
            <S:Envelope xmlns:S="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
              <S:Body>
                <tds:GetSystemDateAndTimeResponse>
                  <tds:SystemDateAndTime>
                    <tt:DateTimeType>NTP</tt:DateTimeType>
                    <tt:DaylightSavings>false</tt:DaylightSavings>
                    <tt:TimeZone><tt:TZ>CET-1CEST,M3.5.0,M10.5.0/3</tt:TZ></tt:TimeZone>
                    <tt:UTCDateTime>
                      <tt:Time><tt:Hour>13</tt:Hour><tt:Minute>8</tt:Minute><tt:Second>37</tt:Second></tt:Time>
                      <tt:Date><tt:Year>2026</tt:Year><tt:Month>12</tt:Month><tt:Day>16</tt:Day></tt:Date>
                    </tt:UTCDateTime>
                    <tt:LocalDateTime>
                      <tt:Time><tt:Hour>14</tt:Hour><tt:Minute>8</tt:Minute><tt:Second>37</tt:Second></tt:Time>
                      <tt:Date><tt:Year>2026</tt:Year><tt:Month>12</tt:Month><tt:Day>16</tt:Day></tt:Date>
                    </tt:LocalDateTime>
                  </tds:SystemDateAndTime>
                </tds:GetSystemDateAndTimeResponse>
              </S:Body>
            </S:Envelope>
            """.trimIndent(),
        )

        assertEquals(1_797_426_517, epoch)
    }

    @Test
    fun escapesProfileTokensInRequests() {
        assertEquals("a&amp;b&lt;c&gt;&quot;&apos;", OnvifCommands.escapeXml("a&b<c>\"'"))
        for (version in MediaServiceVersion.entries) {
            val snapshot = OnvifCommands.getSnapshotUri(version, "p<1>&")
            assertTrue("<ProfileToken>p&lt;1&gt;&amp;</ProfileToken>" in snapshot, snapshot)
            val stream = OnvifCommands.getStreamUri(version, "p<1>&", StreamProtocol.RTSP)
            assertTrue("<ProfileToken>p&lt;1&gt;&amp;</ProfileToken>" in stream, stream)
        }
    }
}
