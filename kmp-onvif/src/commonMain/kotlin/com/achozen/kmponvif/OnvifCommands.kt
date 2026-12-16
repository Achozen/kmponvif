package com.achozen.kmponvif

import kotlin.time.Duration

internal object OnvifCommands {
    private const val soapHeader =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<soap:Envelope " +
            "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
            "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" " +
            "xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\">" +
            "<soap:Body>"

    private const val envelopeEnd = "</soap:Body></soap:Envelope>"

    const val getServices: String =
        soapHeader +
            "<GetServices xmlns=\"http://www.onvif.org/ver10/device/wsdl\">" +
            "<IncludeCapability>false</IncludeCapability>" +
            "</GetServices>" +
            envelopeEnd

    const val getDeviceInformation: String =
        soapHeader +
            "<GetDeviceInformation xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>" +
            envelopeEnd

    private const val media1Ns = "http://www.onvif.org/ver10/media/wsdl"
    private const val media2Ns = "http://www.onvif.org/ver20/media/wsdl"

    fun getProfiles(version: MediaServiceVersion): String =
        soapHeader +
            when (version) {
                MediaServiceVersion.MEDIA1 -> "<GetProfiles xmlns=\"$media1Ns\"/>"
                // Media2 only returns configurations for the types asked for; without <Type> the
                // profiles come back with just their name and token.
                MediaServiceVersion.MEDIA2 -> "<GetProfiles xmlns=\"$media2Ns\"><Type>All</Type></GetProfiles>"
            } +
            envelopeEnd

    const val getHostname: String =
        soapHeader +
            "<GetHostname xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>" +
            envelopeEnd

    const val getSystemDateAndTime: String =
        soapHeader +
            "<GetSystemDateAndTime xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>" +
            envelopeEnd

    fun getStreamUri(version: MediaServiceVersion, profileToken: String, protocol: StreamProtocol): String =
        soapHeader +
            when (version) {
                MediaServiceVersion.MEDIA1 ->
                    "<GetStreamUri xmlns=\"$media1Ns\">" +
                        "<StreamSetup>" +
                        "<Stream xmlns=\"$schemaNs\">RTP-Unicast</Stream>" +
                        "<Transport xmlns=\"$schemaNs\"><Protocol>${protocol.name}</Protocol></Transport>" +
                        "</StreamSetup>" +
                        "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
                        "</GetStreamUri>"

                MediaServiceVersion.MEDIA2 ->
                    "<GetStreamUri xmlns=\"$media2Ns\">" +
                        "<Protocol>${protocol.name}</Protocol>" +
                        "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
                        "</GetStreamUri>"
            } +
            envelopeEnd

    private const val ptzNs = "http://www.onvif.org/ver20/ptz/wsdl"
    private const val schemaNs = "http://www.onvif.org/ver10/schema"

    fun ptzContinuousMove(profileToken: String, velocity: PtzVector, timeout: Duration?): String =
        soapHeader +
            "<ContinuousMove xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            ptzVector("Velocity", velocity) +
            (timeout?.let { "<Timeout>${it.toIsoString()}</Timeout>" } ?: "") +
            "</ContinuousMove>" +
            envelopeEnd

    fun ptzRelativeMove(profileToken: String, translation: PtzVector, speed: PtzVector?): String =
        soapHeader +
            "<RelativeMove xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            ptzVector("Translation", translation) +
            (speed?.let { ptzVector("Speed", it) } ?: "") +
            "</RelativeMove>" +
            envelopeEnd

    fun ptzStop(profileToken: String, panTilt: Boolean, zoom: Boolean): String =
        soapHeader +
            "<Stop xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            "<PanTilt>$panTilt</PanTilt>" +
            "<Zoom>$zoom</Zoom>" +
            "</Stop>" +
            envelopeEnd

    fun ptzGetPresets(profileToken: String): String =
        soapHeader +
            "<GetPresets xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            "</GetPresets>" +
            envelopeEnd

    fun ptzGotoPreset(profileToken: String, presetToken: String, speed: PtzVector?): String =
        soapHeader +
            "<GotoPreset xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            "<PresetToken>${escapeXml(presetToken)}</PresetToken>" +
            (speed?.let { ptzVector("Speed", it) } ?: "") +
            "</GotoPreset>" +
            envelopeEnd

    fun ptzSetPreset(profileToken: String, presetName: String?, presetToken: String?): String =
        soapHeader +
            "<SetPreset xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            (presetName?.let { "<PresetName>${escapeXml(it)}</PresetName>" } ?: "") +
            (presetToken?.let { "<PresetToken>${escapeXml(it)}</PresetToken>" } ?: "") +
            "</SetPreset>" +
            envelopeEnd

    fun ptzRemovePreset(profileToken: String, presetToken: String): String =
        soapHeader +
            "<RemovePreset xmlns=\"$ptzNs\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            "<PresetToken>${escapeXml(presetToken)}</PresetToken>" +
            "</RemovePreset>" +
            envelopeEnd

    /**
     * Builds a PTZVector / PTZSpeed element. The children live in the tt schema namespace;
     * the wrapper element inherits the ptz namespace from its parent.
     */
    private fun ptzVector(elementName: String, vector: PtzVector): String {
        val panTilt = if (vector.pan != null || vector.tilt != null) {
            "<PanTilt xmlns=\"$schemaNs\" x=\"${vector.pan ?: 0f}\" y=\"${vector.tilt ?: 0f}\"/>"
        } else {
            ""
        }
        val zoom = vector.zoom?.let { "<Zoom xmlns=\"$schemaNs\" x=\"$it\"/>" } ?: ""
        return "<$elementName>$panTilt$zoom</$elementName>"
    }

    internal fun escapeXml(value: String): String =
        buildString(value.length) {
            value.forEach { char ->
                when (char) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(char)
                }
            }
        }

    fun getSnapshotUri(version: MediaServiceVersion, profileToken: String): String {
        val namespace = when (version) {
            MediaServiceVersion.MEDIA1 -> media1Ns
            MediaServiceVersion.MEDIA2 -> media2Ns
        }
        return soapHeader +
            "<GetSnapshotUri xmlns=\"$namespace\">" +
            "<ProfileToken>${escapeXml(profileToken)}</ProfileToken>" +
            "</GetSnapshotUri>" +
            envelopeEnd
    }
}

internal enum class MediaServiceVersion {
    MEDIA1,
    MEDIA2,
}
