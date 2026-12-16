package com.achozen.kmponvif

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OnvifDiscoveryTest {
    private val probeMatches = """
        <?xml version="1.0" encoding="UTF-8"?>
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope"
            xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing"
            xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"
            xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
          <SOAP-ENV:Header>
            <wsa:MessageID>uuid:1419d68a-1dd2-11b2-a105-000000000001</wsa:MessageID>
            <wsa:RelatesTo>urn:uuid:aaaa</wsa:RelatesTo>
            <wsa:To SOAP-ENV:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</wsa:To>
            <wsa:Action SOAP-ENV:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/ProbeMatches</wsa:Action>
          </SOAP-ENV:Header>
          <SOAP-ENV:Body>
            <d:ProbeMatches>
              <d:ProbeMatch>
                <wsa:EndpointReference>
                  <wsa:Address>urn:uuid:2419d68a-2dd2-21b2-a205-ABCDEF123456</wsa:Address>
                </wsa:EndpointReference>
                <d:Types>dn:NetworkVideoTransmitter tds:Device</d:Types>
                <d:Scopes>onvif://www.onvif.org/type/video_encoder onvif://www.onvif.org/name/Front%20Door onvif://www.onvif.org/hardware/IPC-HDW1230 onvif://www.onvif.org/location/country/poland</d:Scopes>
                <d:XAddrs>http://192.168.1.10/onvif/device_service http://[fe80::1]/onvif/device_service</d:XAddrs>
                <d:MetadataVersion>1</d:MetadataVersion>
              </d:ProbeMatch>
            </d:ProbeMatches>
          </SOAP-ENV:Body>
        </SOAP-ENV:Envelope>
    """.trimIndent()

    @Test
    fun parsesProbeMatch() {
        val devices = parseProbeMatches(probeMatches, "192.168.1.10")

        assertEquals(1, devices.size)
        val device = devices.single()
        assertEquals("urn:uuid:2419d68a-2dd2-21b2-a205-ABCDEF123456", device.endpointReference)
        assertEquals(listOf("dn:NetworkVideoTransmitter", "tds:Device"), device.types)
        assertEquals(2, device.xAddrs.size)
        assertEquals("http://192.168.1.10/onvif/device_service", device.preferredXAddr)
        assertEquals("Front Door", device.name)
        assertEquals("IPC-HDW1230", device.hardware)
        assertEquals("country/poland", device.location)
        assertEquals("192.168.1.10", device.sourceAddress)
    }

    @Test
    fun parsesDiscovery2009NamespaceWithoutPrefixes() {
        val xml = """
            <Envelope xmlns="http://www.w3.org/2003/05/soap-envelope">
              <Body>
                <ProbeMatches xmlns="http://docs.oasis-open.org/ws-dd/ns/discovery/2009/01">
                  <ProbeMatch>
                    <EndpointReference xmlns="http://www.w3.org/2005/08/addressing"><Address>urn:uuid:cam-2</Address></EndpointReference>
                    <Types>tds:Device</Types>
                    <XAddrs>http://10.0.0.5:8000/onvif/device_service</XAddrs>
                  </ProbeMatch>
                </ProbeMatches>
              </Body>
            </Envelope>
        """.trimIndent()

        val device = parseProbeMatches(xml, null).single()
        assertEquals("urn:uuid:cam-2", device.endpointReference)
        assertEquals(listOf("http://10.0.0.5:8000/onvif/device_service"), device.xAddrs)
        assertEquals(null, device.name)
    }

    @Test
    fun mergesDuplicateAnswers() {
        val first = parseProbeMatches(probeMatches, "192.168.1.10")
        val second = listOf(first.single().copy(xAddrs = listOf("http://192.168.1.10:8080/onvif/device_service")))
        val noXAddrs = listOf(DiscoveredOnvifDevice("urn:uuid:empty", emptyList(), emptyList(), emptyList()))

        val merged = mergeDiscoveredDevices(first + first + second + noXAddrs)

        assertEquals(1, merged.size)
        assertEquals(3, merged.single().xAddrs.size)
    }

    @Test
    fun buildsProbeForEachType() {
        val nvt = buildProbeMessage("urn:uuid:1", OnvifProbeType.NETWORK_VIDEO_TRANSMITTER)
        val device = buildProbeMessage("urn:uuid:2", OnvifProbeType.DEVICE)

        assertTrue(nvt.contains("<d:Types>dn:NetworkVideoTransmitter</d:Types>"))
        assertTrue(nvt.contains("xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\""))
        assertTrue(nvt.contains("<a:MessageID>urn:uuid:1</a:MessageID>"))
        assertTrue(device.contains("<d:Types>tds:Device</d:Types>"))
        assertTrue(device.contains("xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\""))
    }
}
