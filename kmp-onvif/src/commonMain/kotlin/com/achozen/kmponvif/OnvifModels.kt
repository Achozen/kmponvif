package com.achozen.kmponvif

public data class OnvifCredentials(
    val username: String,
    val password: String,
)

public data class OnvifDeviceInformation(
    val manufacturer: String,
    val model: String,
    val firmwareVersion: String,
    val serialNumber: String,
    val hardwareId: String,
)

public data class OnvifService(
    val namespace: String,
    val xAddr: String,
    val version: OnvifVersion,
)

public data class OnvifVersion(
    val major: Int,
    val minor: Int,
)

public data class MediaProfile(
    val token: String,
    val name: String?,
    val videoEncoding: String?,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Int? = null,
    /** Maximum bitrate configured on the video encoder, in kbit/s. */
    val bitrateKbps: Int? = null,
    /** Token of the PTZ configuration attached to this profile, or null when the profile has no PTZ. */
    val ptzConfigurationToken: String? = null,
) {
    public fun canPtz(): Boolean = !token.isBlank() && ptzConfigurationToken != null

    public fun canStream(): Boolean = !token.isBlank()

    public fun canSnapshot(): Boolean = !token.isBlank()
}

public data class OnvifHostname(
    val fromDhcp: Boolean,
    val name: String?,
)

public data class OnvifConnectResult(
    val device: OnvifDevice,
    val services: List<OnvifService>,
)

public data class OnvifTransportConfig(
    val authMode: OnvifAuthMode = OnvifAuthMode.AUTO,
    val closeConnections: Boolean = false,
    val maxRetries: Int = 1,
    val retryDelayMillis: Long = 200,
    val requestTimeoutMillis: Long = 10_000,
    val connectTimeoutMillis: Long = 5_000,
    val socketTimeoutMillis: Long = 10_000,
    /**
     * With [OnvifAuthMode.WS_USERNAME_TOKEN]: before the first signed request, read the camera clock
     * (GetSystemDateAndTime, which needs no login) and use the camera's time in the token. Cameras reject
     * tokens whose timestamp is too far from their own clock.
     */
    val syncClockWithDevice: Boolean = true,
)

public enum class OnvifAuthMode {
    AUTO,
    BASIC_ONLY,
    DIGEST_ONLY,

    /**
     * WS-Security UsernameToken: the SHA1 password digest is carried inside the SOAP
     * `<soap:Header>` instead of using HTTP authentication. This is the ONVIF-standard
     * mechanism and works on every Ktor engine (including Darwin/iOS, which does not
     * support HTTP digest auth).
     */
    WS_USERNAME_TOKEN,
}

public enum class StreamProtocol {
    RTSP,
    HTTP,
    UDP,
}

/**
 * A PTZ vector in the ONVIF generic spaces. Values are normally in -1.0..1.0
 * (0.0..1.0 for speeds and absolute zoom). A null axis is left out of the request:
 * pan and tilt are sent together, so if only one of them is set the other is sent as 0.
 */
public data class PtzVector(
    val pan: Float? = null,
    val tilt: Float? = null,
    val zoom: Float? = null,
)

public data class PtzPreset(
    val token: String,
    val name: String?,
    /** Stored position, when the camera reports it. */
    val position: PtzVector?,
)
