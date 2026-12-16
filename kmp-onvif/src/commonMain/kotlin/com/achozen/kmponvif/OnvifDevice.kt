package com.achozen.kmponvif

import io.ktor.client.HttpClient
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.util.date.getTimeMillis
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public class OnvifDevice private constructor(
    private val baseUrl: Url,
    private val credentials: OnvifCredentials?,
    private val services: Map<String, String>,
    private val httpClient: HttpClient,
    private val ownsHttpClient: Boolean,
    private val logger: OnvifLogger?,
    private val transportConfig: OnvifTransportConfig,
    private val clockOffsetSeconds: Long,
) {
    /** Media2 (ver20) when the device advertises it, otherwise Media1 (ver10). */
    private val mediaVersion: MediaServiceVersion =
        if (services.containsKey(MEDIA2_NAMESPACE)) MediaServiceVersion.MEDIA2 else MediaServiceVersion.MEDIA1

    public suspend fun getServices(): List<OnvifService> =
        requestDeviceServices().also {
            logger?.debug("Loaded ${it.size} ONVIF services")
        }

    public suspend fun getDeviceInformation(): OnvifDeviceInformation =
        parseDeviceInformation(
            soap(endpointFor(OnvifServiceType.DEVICE), OnvifCommands.getDeviceInformation),
        )

    public suspend fun getProfiles(): List<MediaProfile> =
        soap(endpointFor(OnvifServiceType.MEDIA), OnvifCommands.getProfiles(mediaVersion)).let { response ->
            when (mediaVersion) {
                MediaServiceVersion.MEDIA1 -> parseProfiles(response)
                MediaServiceVersion.MEDIA2 -> parseProfiles2(response)
            }
        }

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

        val requestBody = OnvifCommands.getStreamUri(mediaVersion, profile.token, protocol)
        logger?.debug("getStreamUri: built SOAP request body (${requestBody.length} chars)")

        var responseBody: String? = null
        return try {
            logger?.debug("getStreamUri: sending SOAP request")
            responseBody = soap(endpoint, requestBody)
            logger?.debug("getStreamUri: received SOAP response (${responseBody.length} chars)")
            logger?.debug("getStreamUri: raw SOAP response=$responseBody")

            logger?.debug("getStreamUri: parsing stream URI from SOAP response")
            val uri = when (mediaVersion) {
                MediaServiceVersion.MEDIA1 -> parseStreamUri1(responseBody)
                MediaServiceVersion.MEDIA2 -> parseStreamUri(responseBody)
            }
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
        val response = soap(endpointFor(OnvifServiceType.MEDIA), OnvifCommands.getSnapshotUri(mediaVersion, profile.token))
        val uri = when (mediaVersion) {
            MediaServiceVersion.MEDIA1 -> parseSnapshotUri1(response)
            MediaServiceVersion.MEDIA2 -> parseSnapshotUri(response)
        }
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

    /** True when the device advertises an event service endpoint. */
    public val supportsEvents: Boolean
        get() = OnvifServiceType.EVENTS.namespaces.any { it in services }

    /** Topics and filter dialects the camera's event service supports. */
    public suspend fun getEventProperties(): OnvifEventProperties =
        parseEventProperties(soap(endpointFor(OnvifServiceType.EVENTS), OnvifEventCommands.getEventProperties))

    /**
     * Creates a PullPoint subscription that lives for [initialTerminationTime] unless renewed.
     * [topicFilter] is an optional ConcreteSet topic expression such as
     * `tns1:VideoSource/MotionAlarm|tns1:RuleEngine//.`; many cameras ignore or reject filters, so
     * filtering received messages yourself is usually more reliable.
     */
    public suspend fun createPullPointSubscription(
        initialTerminationTime: Duration = 60.seconds,
        topicFilter: String? = null,
    ): OnvifPullPointSubscription {
        val response = soap(
            endpointFor(OnvifServiceType.EVENTS),
            OnvifEventCommands.createPullPointSubscription(initialTerminationTime, topicFilter),
        )
        val parsed = parseCreatePullPointSubscriptionResponse(response)
        logger?.debug("Events: subscribed, address=${parsed.address}, terminates=${parsed.terminationTime}")
        return OnvifPullPointSubscription(
            device = this,
            address = parsed.address,
            referenceParametersXml = parsed.referenceParametersXml,
            currentTime = parsed.currentTime,
            terminationTime = parsed.terminationTime,
        )
    }

    /** Every service with its reported capabilities (GetServices with IncludeCapability). */
    public suspend fun getServiceCapabilities(): List<OnvifServiceCapabilities> =
        parseServicesWithCapabilities(
            soap(endpointFor(OnvifServiceType.DEVICE), OnvifCapabilityCommands.getServicesWithCapabilities),
        )

    public suspend fun getScopes(): List<String> =
        parseScopes(soap(endpointFor(OnvifServiceType.DEVICE), OnvifCapabilityCommands.getScopes))

    public suspend fun getVideoSources(): List<OnvifVideoSource> {
        services[OnvifCapabilityCommands.MEDIA1_NS]?.let { endpoint ->
            return parseVideoSources(soap(rewriteHost(endpoint), OnvifCapabilityCommands.getVideoSources))
        }
        return parseVideoSourceConfigurations2(
            soap(endpointFor(OnvifServiceType.MEDIA), OnvifCapabilityCommands.getVideoSourceConfigurations2),
        )
    }

    public suspend fun getImagingSettings(videoSourceToken: String): Map<String, String> =
        parseImagingSettings(
            soap(endpointFor(OnvifServiceType.IMAGING), OnvifCapabilityCommands.getImagingSettings(videoSourceToken)),
        )

    public suspend fun getPtzNodes(): List<OnvifPtzNode> =
        parsePtzNodes(executePtz(OnvifCapabilityCommands.getPtzNodes))

    /**
     * Reads everything the camera reports about itself: device info, scopes, services and their
     * capabilities, media profiles, video sources, imaging settings, PTZ nodes and event topics.
     * Parts that fail are left empty and explained in [OnvifCapabilityReport.errors].
     */
    public suspend fun getCapabilityReport(): OnvifCapabilityReport {
        val errors = LinkedHashMap<String, String>()
        suspend fun <T> part(name: String, block: suspend () -> T): T? =
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logger?.debug("Capability report: $name failed: ${error.message}")
                errors[name] = error.message ?: error::class.simpleName ?: "Failed"
                null
            }

        val info = part("Device information") { getDeviceInformation() }
        val hostname = part("Hostname") { getHostname().name }
        val scopes = part("Scopes") { getScopes() }.orEmpty()
        val serviceCaps = part("Services") { getServiceCapabilities() }
            ?: services.map { (namespace, xAddr) ->
                OnvifServiceCapabilities(OnvifService(namespace, xAddr, OnvifVersion(0, 0)), onvifServiceName(namespace), emptyMap())
            }
        val profiles = part("Profiles") { getProfiles() }.orEmpty()
        val videoSources = part("Video sources") { getVideoSources() }.orEmpty()
        val imaging = if (OnvifServiceType.IMAGING.namespaces.any { it in services }) {
            videoSources.mapNotNull { source ->
                part("Imaging (${source.token})") { OnvifImagingInfo(source.token, getImagingSettings(source.token)) }
            }
        } else {
            emptyList()
        }
        val ptzNodes = if (supportsPtz) part("PTZ") { getPtzNodes() }.orEmpty() else emptyList()
        val eventProperties = if (supportsEvents) part("Events") { getEventProperties() } else null

        return OnvifCapabilityReport(
            deviceInformation = info,
            hostname = hostname,
            scopes = scopes,
            services = serviceCaps,
            profiles = profiles,
            videoSources = videoSources,
            imaging = imaging,
            ptzNodes = ptzNodes,
            eventProperties = eventProperties,
            errors = errors,
        )
    }

    /** Sends [body] to an address the camera handed out (e.g. a subscription manager). */
    internal suspend fun soapToAddress(address: String, body: String, requestTimeoutMillis: Long? = null): String =
        executeSoap(
            httpClient = httpClient,
            endpoint = rewriteHost(address),
            body = body,
            transportConfig = transportConfig,
            credentials = credentials,
            clockOffsetSeconds = clockOffsetSeconds,
            requestTimeoutMillis = requestTimeoutMillis,
        )

    public suspend fun getHostname(): OnvifHostname =
        parseHostname(
            soap(endpointFor(OnvifServiceType.DEVICE), OnvifCommands.getHostname),
        )

    public suspend fun isReachable(): Boolean = runCatching {
        soap(endpointFor(OnvifServiceType.DEVICE), OnvifCommands.getSystemDateAndTime)
    }.isSuccess

    public fun close() {
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    private suspend fun requestDeviceServices(): List<OnvifService> =
        parseServices(
            soap(endpointFor(OnvifServiceType.DEVICE), OnvifCommands.getServices),
        )

    private suspend fun executePtz(body: String): String = soap(endpointFor(OnvifServiceType.PTZ), body)

    /** Every device call goes through here, so all of them (PTZ included) are signed the same way. */
    private suspend fun soap(endpoint: String, body: String): String =
        executeSoap(
            httpClient = httpClient,
            endpoint = endpoint,
            body = body,
            transportConfig = transportConfig,
            credentials = credentials,
            clockOffsetSeconds = clockOffsetSeconds,
        )

    private fun endpointFor(serviceType: OnvifServiceType): String {
        val matchedEndpoint =
            serviceType.namespaces.firstNotNullOfOrNull { namespace -> services[namespace] }
                ?: throw OnvifServiceUnavailableException(serviceType)
        return rewriteHost(matchedEndpoint)
    }

    /** Cameras often report addresses with an internal IP; always talk to the host we connected to. */
    private fun rewriteHost(address: String): String =
        URLBuilder(address).apply {
            host = baseUrl.host
            protocol = baseUrl.protocol
            port = baseUrl.port
        }.buildString()

    private fun normalizeReturnedUri(uri: String, addCredentials: Boolean): String =
        URLBuilder(uri).apply {
            host = baseUrl.host
            if (addCredentials && credentials != null) {
                user = credentials.username
                password = credentials.password
            }
        }.buildString()

    public companion object {
        private const val MEDIA2_NAMESPACE = "http://www.onvif.org/ver20/media/wsdl"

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
                val clockOffsetSeconds =
                    if (
                        credentials != null &&
                        transportConfig.authMode == OnvifAuthMode.WS_USERNAME_TOKEN &&
                        transportConfig.syncClockWithDevice
                    ) {
                        measureClockOffset(client, baseUrl, transportConfig, logger)
                    } else {
                        0L
                    }
                val serviceResponse = executeSoap(
                    httpClient = client,
                    endpoint = baseUrl,
                    body = OnvifCommands.getServices,
                    transportConfig = transportConfig,
                    credentials = credentials,
                    clockOffsetSeconds = clockOffsetSeconds,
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
                    clockOffsetSeconds = clockOffsetSeconds,
                )
                OnvifConnectResult(device = device, services = parsedServices)
            } catch (error: Throwable) {
                if (ownsClient) {
                    client.close()
                }
                throw error
            }
        }
    
        /**
         * Device clock minus local clock, in seconds. GetSystemDateAndTime needs no login, so it is sent
         * unsigned. Best effort: returns 0 if the device doesn't answer or reports no UTC time.
         */
        private suspend fun measureClockOffset(
            client: HttpClient,
            baseUrl: String,
            transportConfig: OnvifTransportConfig,
            logger: OnvifLogger?,
        ): Long = try {
            val response = executeSoap(
                httpClient = client,
                endpoint = baseUrl,
                body = OnvifCommands.getSystemDateAndTime,
                transportConfig = transportConfig,
            )
            val deviceUtc = parseSystemDateAndTimeUtc(response)
            if (deviceUtc == null) {
                0L
            } else {
                (deviceUtc - getTimeMillis() / 1000).also {
                    logger?.debug("WS-Security: device clock offset is $it s")
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logger?.debug("WS-Security: could not read device clock (${error.message}), assuming no offset")
            0L
        }
    }
}
