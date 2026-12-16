package com.achozen.kmponvif

import nl.adaptivity.xmlutil.EventType
import nl.adaptivity.xmlutil.xmlStreaming

private const val SOAP_NS = "http://www.w3.org/2003/05/soap-envelope"
private const val ADDRESSING_NS = "http://schemas.xmlsoap.org/ws/2004/08/addressing"
private const val DISCOVERY_NS = "http://schemas.xmlsoap.org/ws/2005/04/discovery"

internal fun buildProbeMessage(messageId: String, type: OnvifProbeType): String =
    """<?xml version="1.0" encoding="UTF-8"?>""" +
        """<s:Envelope xmlns:s="$SOAP_NS" xmlns:a="$ADDRESSING_NS" xmlns:d="$DISCOVERY_NS" xmlns:${type.prefix}="${type.namespace}">""" +
        "<s:Header>" +
        """<a:Action s:mustUnderstand="1">$DISCOVERY_NS/Probe</a:Action>""" +
        "<a:MessageID>$messageId</a:MessageID>" +
        "<a:ReplyTo><a:Address>$ADDRESSING_NS/role/anonymous</a:Address></a:ReplyTo>" +
        """<a:To s:mustUnderstand="1">urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>""" +
        "</s:Header>" +
        "<s:Body><d:Probe><d:Types>${type.prefix}:${type.localName}</d:Types></d:Probe></s:Body>" +
        "</s:Envelope>"

/**
 * Reads every ProbeMatch in a WS-Discovery ProbeMatches message. Matching is done on local
 * names only, because cameras use many different namespace prefixes and some use the
 * 2009 discovery namespace instead of the 2005 one.
 */
internal fun parseProbeMatches(xml: String, sourceAddress: String?): List<DiscoveredOnvifDevice> {
    val reader = xmlStreaming.newReader(xml)
    val path = ArrayList<String>()
    val text = StringBuilder()
    val result = mutableListOf<DiscoveredOnvifDevice>()

    var inMatch = false
    var address = ""
    var types = emptyList<String>()
    var scopes = emptyList<String>()
    var xAddrs = emptyList<String>()

    while (reader.hasNext()) {
        when (reader.next()) {
            EventType.START_ELEMENT -> {
                val name = reader.localName
                path.add(name)
                text.clear()
                if (name == "ProbeMatch") {
                    inMatch = true
                    address = ""
                    types = emptyList()
                    scopes = emptyList()
                    xAddrs = emptyList()
                }
            }
            EventType.TEXT, EventType.CDSECT, EventType.IGNORABLE_WHITESPACE, EventType.ENTITY_REF ->
                text.append(reader.text)
            EventType.END_ELEMENT -> {
                val name = path.removeLastOrNull()
                if (inMatch) {
                    val value = text.toString().trim()
                    when (name) {
                        "Address" -> if (path.lastOrNull() == "EndpointReference") address = value
                        "Types" -> types = value.splitWhitespace()
                        "Scopes" -> scopes = value.splitWhitespace()
                        "XAddrs" -> xAddrs = value.splitWhitespace()
                        "ProbeMatch" -> {
                            inMatch = false
                            result.add(DiscoveredOnvifDevice(address, xAddrs, types, scopes, sourceAddress))
                        }
                    }
                }
                text.clear()
            }
            else -> Unit
        }
    }
    reader.close()
    return result
}

private fun String.splitWhitespace(): List<String> = split(Regex("\\s+")).filter { it.isNotEmpty() }
