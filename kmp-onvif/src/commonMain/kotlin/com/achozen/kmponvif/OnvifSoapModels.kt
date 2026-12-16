package com.achozen.kmponvif

import kotlinx.serialization.Polymorphic
import kotlinx.serialization.Serializable
import nl.adaptivity.xmlutil.serialization.XmlElement
import nl.adaptivity.xmlutil.serialization.XmlSerialName

@Serializable
@XmlSerialName("Envelope", "http://www.w3.org/2003/05/soap-envelope", "S")
internal class SoapEnvelope<T> private constructor(
    private val body: SoapBody<T>,
) {
    constructor(data: T) : this(SoapBody(data))

    val data: T
        get() = body.data
}

@Serializable
@XmlSerialName("Body", "http://www.w3.org/2003/05/soap-envelope", "S")
internal data class SoapBody<T>(
    @Polymorphic val data: T,
)

@Serializable
@XmlSerialName("GetServicesResponse", "http://www.onvif.org/ver10/device/wsdl", "tds")
internal data class GetServicesResponse(
    @XmlElement(true)
    val services: List<SoapService>,
)

@Serializable
@XmlSerialName("Service", "http://www.onvif.org/ver10/device/wsdl", "tds")
internal data class SoapService(
    @XmlElement(true)
    @XmlSerialName("Namespace", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val namespace: String,
    @XmlElement(true)
    @XmlSerialName("XAddr", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val xAddr: String,
    val version: SoapVersion,
)

@Serializable
@XmlSerialName("Version", "http://www.onvif.org/ver10/device/wsdl", "tds")
internal data class SoapVersion(
    @XmlElement(true)
    @XmlSerialName("Major", "http://www.onvif.org/ver10/schema", "tt")
    val major: Int,
    @XmlElement(true)
    @XmlSerialName("Minor", "http://www.onvif.org/ver10/schema", "tt")
    val minor: Int,
)

@Serializable
@XmlSerialName("GetDeviceInformationResponse", "http://www.onvif.org/ver10/device/wsdl", "tds")
internal data class GetDeviceInformationResponse(
    @XmlElement(true)
    @XmlSerialName("Manufacturer", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val manufacturer: String,
    @XmlElement(true)
    @XmlSerialName("Model", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val model: String,
    @XmlElement(true)
    @XmlSerialName("FirmwareVersion", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val firmwareVersion: String,
    @XmlElement(true)
    @XmlSerialName("SerialNumber", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val serialNumber: String,
    @XmlElement(true)
    @XmlSerialName("HardwareId", "http://www.onvif.org/ver10/device/wsdl", "tds")
    val hardwareId: String,
)

@Serializable
@XmlSerialName("GetProfilesResponse", "http://www.onvif.org/ver10/media/wsdl", "trt")
internal data class GetProfilesResponse(
    val profiles: List<SoapProfile>,
)

@Serializable
@XmlSerialName("Profiles", "http://www.onvif.org/ver10/media/wsdl", "trt")
internal data class SoapProfile(
    @XmlElement(false)
    val token: String,
    @XmlElement(true)
    @XmlSerialName("Name", "http://www.onvif.org/ver10/schema", "tt")
    val name: String? = null,
    @XmlSerialName("VideoEncoderConfiguration", "http://www.onvif.org/ver10/schema", "tt")
    val videoEncoderConfiguration: SoapVideoEncoderConfiguration? = null,
    @XmlSerialName("PTZConfiguration", "http://www.onvif.org/ver10/schema", "tt")
    val ptzConfiguration: SoapPtzConfiguration? = null,
)

@Serializable
@XmlSerialName("PTZConfiguration", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapPtzConfiguration(
    @XmlElement(false)
    val token: String? = null,
)

@Serializable
@XmlSerialName("VideoEncoderConfiguration", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapVideoEncoderConfiguration(
    @XmlElement(false)
    val token: String? = null,
    @XmlElement(true)
    @XmlSerialName("Encoding", "http://www.onvif.org/ver10/schema", "tt")
    val encoding: String? = null,
    @XmlSerialName("Resolution", "http://www.onvif.org/ver10/schema", "tt")
    val resolution: SoapResolution? = null,
    @XmlSerialName("RateControl", "http://www.onvif.org/ver10/schema", "tt")
    val rateControl: SoapRateControl? = null,
)

@Serializable
@XmlSerialName("Resolution", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapResolution(
    @XmlElement(true)
    @XmlSerialName("Width", "http://www.onvif.org/ver10/schema", "tt")
    val width: Int? = null,
    @XmlElement(true)
    @XmlSerialName("Height", "http://www.onvif.org/ver10/schema", "tt")
    val height: Int? = null,
)

@Serializable
@XmlSerialName("RateControl", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapRateControl(
    @XmlElement(true)
    @XmlSerialName("FrameRateLimit", "http://www.onvif.org/ver10/schema", "tt")
    val frameRateLimit: Float? = null,
)

@Serializable
@XmlSerialName("GetStreamUriResponse", "http://www.onvif.org/ver20/media/wsdl", "tr2")
internal data class GetStreamUriResponse(
    @XmlElement(true)
    @XmlSerialName("Uri", "http://www.onvif.org/ver20/media/wsdl", "tr2")
    val uri: String,
)

@Serializable
@XmlSerialName("GetSnapshotUriResponse", "http://www.onvif.org/ver20/media/wsdl", "tr2")
internal data class GetSnapshotUriResponse(
    @XmlElement(true)
    @XmlSerialName("Uri", "http://www.onvif.org/ver20/media/wsdl", "tr2")
    val uri: String,
)

@Serializable
@XmlSerialName("GetHostnameResponse", "http://www.onvif.org/ver10/device/wsdl", "tds")
internal data class GetHostnameResponse(
    val hostnameInformation: SoapHostnameInformation,
)

@Serializable
@XmlSerialName("HostnameInformation", "http://www.onvif.org/ver10/device/wsdl", "tds")
internal data class SoapHostnameInformation(
    @XmlElement(true)
    @XmlSerialName("FromDHCP", "http://www.onvif.org/ver10/schema", "tt")
    val fromDhcp: Boolean,
    @XmlElement(true)
    @XmlSerialName("Name", "http://www.onvif.org/ver10/schema", "tt")
    val name: String? = null,
)

@Serializable
@XmlSerialName("GetPresetsResponse", "http://www.onvif.org/ver20/ptz/wsdl", "tptz")
internal data class GetPresetsResponse(
    val presets: List<SoapPtzPreset> = emptyList(),
)

@Serializable
@XmlSerialName("Preset", "http://www.onvif.org/ver20/ptz/wsdl", "tptz")
internal data class SoapPtzPreset(
    @XmlElement(false)
    val token: String,
    @XmlElement(true)
    @XmlSerialName("Name", "http://www.onvif.org/ver10/schema", "tt")
    val name: String? = null,
    @XmlSerialName("PTZPosition", "http://www.onvif.org/ver10/schema", "tt")
    val position: SoapPtzVector? = null,
)

@Serializable
@XmlSerialName("PTZPosition", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapPtzVector(
    @XmlSerialName("PanTilt", "http://www.onvif.org/ver10/schema", "tt")
    val panTilt: SoapVector2D? = null,
    @XmlSerialName("Zoom", "http://www.onvif.org/ver10/schema", "tt")
    val zoom: SoapVector1D? = null,
)

@Serializable
@XmlSerialName("PanTilt", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapVector2D(
    @XmlElement(false)
    val x: Float,
    @XmlElement(false)
    val y: Float,
)

@Serializable
@XmlSerialName("Zoom", "http://www.onvif.org/ver10/schema", "tt")
internal data class SoapVector1D(
    @XmlElement(false)
    val x: Float,
)

@Serializable
@XmlSerialName("SetPresetResponse", "http://www.onvif.org/ver20/ptz/wsdl", "tptz")
internal data class SetPresetResponse(
    @XmlElement(true)
    @XmlSerialName("PresetToken", "http://www.onvif.org/ver20/ptz/wsdl", "tptz")
    val presetToken: String,
)
