package com.achozen.kmponvif

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ipv4NetworkTest {

    private fun net(address: String, prefix: Int) = Ipv4Network(parseIpv4(address)!!, prefix)

    @Test
    fun parsesAndFormatsDottedQuads() {
        assertEquals("192.168.1.221", formatIpv4(parseIpv4("192.168.1.221")!!))
        assertNull(parseIpv4("192.168.1"))
        assertNull(parseIpv4("192.168.1.256"))
        assertNull(parseIpv4("cam.local"))
    }

    @Test
    fun slash24ListsEveryHostButOurOwn() {
        val hosts = net("192.168.1.23", 24).hostAddresses()
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertTrue("192.168.1.23" !in hosts)
    }

    @Test
    fun widerNetworksAreNarrowedToOurSlash24() {
        val hosts = net("10.0.5.9", 16).hostAddresses()
        assertEquals(253, hosts.size)
        assertTrue(hosts.all { it.startsWith("10.0.5.") })
    }

    @Test
    fun smallerNetworksStayWithinTheirPrefix() {
        // 192.168.1.128/29: hosts .129-.134, minus our own .132.
        assertEquals(
            listOf("192.168.1.129", "192.168.1.130", "192.168.1.131", "192.168.1.133", "192.168.1.134"),
            net("192.168.1.132", 29).hostAddresses(),
        )
    }

    @Test
    fun skipsLoopbackLinkLocalAndPointToPoint() {
        assertTrue(net("127.0.0.1", 8).hostAddresses().isEmpty())
        assertTrue(net("169.254.10.2", 16).hostAddresses().isEmpty())
        assertTrue(net("10.8.0.2", 32).hostAddresses().isEmpty())
    }
}
