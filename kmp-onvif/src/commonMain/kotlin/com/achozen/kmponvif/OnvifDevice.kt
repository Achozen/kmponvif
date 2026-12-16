package com.achozen.kmponvif

import io.ktor.client.HttpClient
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlin.time.Duration

public class OnvifDevice private constructor(
    private val baseUrl: Url,
    private val credentials: OnvifCredentials?,
    private val services: Map<String, String>,
    private val httpClient: HttpClient,
    private val ownsHttpClient: Boolean,
    private val logger: OnvifLogger?,
    private val transportConfig: OnvifTransportConfig,
) {
    public suspend fun getServices(): List<OnvifService> =
        requestDeviceServices().also {
            logger?.debug("Loaded ${it.size} ONVIF services")
        }

    public suspend fun getDeviceInformation(): OnvifDeviceInformation =
        parseDeviceInformation(
            executeSoap(
                httpClient = httpClient,
                endpoint = endpointFor(OnvifServiceType.DEVICE),
                body = OnvifCommands.getDeviceInformation,
                transportConfig = transportConfig,
                credentials = credentials,
            ),
        )

    public suspend fun getProfiles(): List<MediaProfile> =
        parseProfiles(
            executeSoap(
                httpClient = httpClient,
                endpoint = endpointFor(OnvifServiceType.MEDIA),
                body = OnvifCommands.getProfiles,
                transportConfig = transportConfig,
                credentials = credentials,
            ),
        )

    public suspend fun getStreamUri(
        profile: MediaProfile,
        protocol: StreamProtocol = StreamProtocol.RTSP,
        addCredentials: Boolean = false,
    ): String {
        logger?.debug(
            "getStreamUri: start token=${profile.token}, protocol=$protocol, addCredentials=$addCredentials",
        )

        val endpoint = endpointFor(OnvifServiceType.MEDIA)
        logger?.debug("getStreamUri: resolved media endpoint=$endpoint")

        val requestBody = OnvifCommands.getStreamUri(profile.token, protocol)
        logger?.debug("getStreamUri: built SOAP request body (${requestBody.length} chars)")

        var responseBody: String? = null
        return try {
            logger?.debug("getStreamUri: sending SOAP request")
            responseBody = executeSoap(
                httpClient = httpClient,
                endpoint = endpoint,
                body = requestBody,
                transportConfig = transportConfig,
                credentials = credentials,
            )
            logger?.debug("getStreamUri: received SOAP response (${responseBody.length} chars)")
            logger?.debug("getStreamUri: raw SOAP response=$responseBody")

            logger?.debug("getStreamUri: parsing stream URI from SOAP response")
            val uri = parseStreamUri(responseBody)
            logger?.debug("getStreamUri: parsed raw stream URI=$uri")

            logger?.debug("getStreamUri: normalizing returned URI")
            val normalizedUri = normalizeReturnedUri(uri, addCredentials)
            logger?.debug("getStreamUri: finished normalized stream URI=$normalizedUri")
            normalizedUri
        } catch (error: Throwable) {
            if (responseBody != null) {
                logger?.debug("getStreamUri: response body available during failure=$responseBody")
            }
            logger?.debug("getStreamUri: failed with ${error::class.simpleName}: ${error.message}")
            throw error
        }
    }

    public suspend fun getSnapshotUri(
        profile: MediaProfile,
        addCredentials: Boolean = false,
    ): String {
        val uri = parseSnapshotUri(
            executeSoap(
                httpClient = httpClient,
                endpoint = endpointFor(OnvifServiceType.MEDIA),
                body = OnvifCommands.getSnapshotUri(profile.token),
                transportConfig = transportConfig,
                credentials = credentials,
            ),
        )
        return normalizeReturnedUri(uri, addCredentials)
    }

    /** True when the device advertises a PTZ service endpoint. */
    public val supportsPtz: Boolean
        get() = OnvifServiceType.PTZ.namespaces.any { it in services }

    /**
     * Starts moving the camera at [velocity] until [stopMove] is called or [timeout] elapses.
     * Velocity values are in the generic space (-1.0..1.0). Zoom-only moves are allowed.
     */
    public suspend fun continuousMove(
        profile: MediaProfile,
        velocity: PtzVector,
        timeout: Duration? = null,
    ) {
        executePtz(OnvifCommands.ptzContinuousMove(profile.token, velocity, timeout))
    }

    /** Starts zooming in (positive [speed]) or out (negative [speed]) until [stopMove] is called. */
    public suspend fun continuousZoom(
        profile: MediaProfile,
        speed: Float,
        timeout: Duration? = null,
    ) {
        continuousMove(profile, PtzVector(zoom = speed), timeout)
    }

    /** Moves the camera by [translation] relative to its current position. */
    public suspend fun relativeMove(
        profile: MediaProfile,
        translation: PtzVector,
        speed: PtzVector? = null,
    ) {
        executePtz(OnvifCommands.ptzRelativeMove(profile.token, translation, speed))
    }

    /** Stops any ongoing pan/tilt and/or zoom movement. */
    public suspend fun stopMove(
        profile: MediaProfile,
        panTilt: Boolean = true,
        zoom: Boolean = true,
    ) {
        executePtz(OnvifCommands.ptzStop(profile.token, panTilt, zoom))
    }

    public suspend fun getPresets(profile: MediaProfile): List<PtzPreset> =
        parsePtzPresets(executePtz(OnvifCommands.ptzGetPresets(profile.token)))

    public suspend fun gotoPreset(
        profile: MediaProfile,
        preset: PtzPreset,
        speed: PtzVector? = null,
    ) {
        gotoPreset(profile, preset.token, speed)
    }

    public suspend fun gotoPreset(
        profile: MediaProfile,
        presetToken: String,
        speed: PtzVector? = null,
    ) {
        executePtz(OnvifCommands.ptzGotoPreset(profile.token, presetToken, speed))
    }

    /**
     * Saves the current position as a preset. Pass [presetToken] to overwrite an existing preset,
     * or leave it null to create a new one. Returns the token of the saved preset.
     */
    public suspend fun setPreset(
        profile: MediaProfile,
        name: String? = null,
        presetToken: String? = null,
    ): String =
        parseSetPresetToken(executePtz(OnvifCommands.ptzSetPreset(profile.token, name, presetToken)))

    public suspend fun removePreset(profile: MediaProfile, presetToken: String) {
        executePtz(OnvifCommands.ptzRemovePreset(profile.token, presetToken))
    }

    public suspend fun getHostname(): OnvifHostname =
        parseHostname(
            executeSoap(
                httpClient = httpClient,
                endpoint = endpointFor(OnvifServiceType.DEVICE),
                body = OnvifCommands.getHostname,
                transportConfig = transportConfig,
                credentials = credentials,
            ),
        )

    public suspend fun isReachable(): Boolean = runCatching {
        executeSoap(
            httpClient = httpClient,
            endpoint = endpointFor(OnvifServiceType.DEVICE),
            body = OnvifCommands.getSystemDateAndTime,
            transportConfig = transportConfig,
            credentials = credentials,
        )
    }.isSuccess

    public fun close() {
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    private suspend fun requestDeviceServices(): List<OnvifService> =
        parseServices(
            executeSoap(
                httpClient = httpClient,
                endpoint = endpointFor(OnvifServiceType.DEVICE),
                body = OnvifCommands.getServices,
                transportConfig = transportConfig,
                credentials = credentials,
            ),
        )

    private suspend fun executePtz(body: String): String =
        executeSoap(
            httpClient = httpClient,
            endpoint = endpointFor(OnvifServiceType.PTZ),
            body = body,
            transportConfig = transportConfig,
            credentials = credentials,
        )

    private fun endpointFor(serviceType: OnvifServiceType): String {
        val matchedEndpoint =
            serviceType.namespaces.firstNotNullOfOrNull { namespace -> services[namespace] }
                ?: throw OnvifServiceUnavailableException(serviceType)
        return URLBuilder(matchedEndpoint).apply {
            host = baseUrl.host
            protocol = baseUrl.protocol
            port = baseUrl.port
        }.buildString()
    }

    private fun normalizeReturnedUri(uri: String, addCredentials: Boolean): String =
        URLBuilder(uri).apply {
            host = baseUrl.host
            if (addCredentials && credentials != null) {
                user = credentials.username
                password = credentials.password
            }
        }.buildString()

    public companion object {
        public suspend fun connect(
            baseUrl: String,
            credentials: OnvifCredentials? = null,
            httpClient: HttpClient? = null,
            logger: OnvifLogger? = null,
            transportConfig: OnvifTransportConfig = OnvifTransportConfig(),
        ): OnvifConnectResult {
            val client = httpClient ?: createDefaultHttpClient(
                logger = logger,
                credentials = credentials,
                transportConfig = transportConfig,
            )
            val ownsClient = httpClient == null
            return try {
                val serviceResponse = executeSoap(
                    httpClient = client,
                    endpoint = baseUrl,
                    body = OnvifCommands.getServices,
                    transportConfig = transportConfig,
                    credentials = credentials,
                )
                val parsedServices = parseServices(serviceResponse)
                val serviceMap = parsedServices.associate { service ->
                    service.namespace to service.xAddr
                }
                val device = OnvifDevice(
                    baseUrl = Url(baseUrl),
                    credentials = credentials,
                    services = serviceMap,
                    httpClient = client,
                    ownsHttpClient = ownsClient,
                    logger = logger,
                    transportConfig = transportConfig,
                )
                OnvifConnectResult(device = device, services = parsedServices)
            } catch (error: Throwable) {
                if (ownsClient) {
                    client.close()
                }
                throw error
            }
        }
    }
}
