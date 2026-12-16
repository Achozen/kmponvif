package com.achozen.kmponvif

import kotlinx.serialization.SerializationException
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.serializer
import nl.adaptivity.xmlutil.serialization.XML

private inline fun <reified T : Any> parseSoap(xml: String): T {
    return try {
        val serializerModule = SerializersModule {
            polymorphic(Any::class) {
                subclass(T::class, serializer())
            }
        }
        val parser = XML(serializerModule) {
            autoPolymorphic = true
            defaultPolicy {
                pedantic = false
                ignoreUnknownChildren()
            }
        }
        parser.decodeFromString(serializer<SoapEnvelope<T>>(), xml).data
    } catch (error: SerializationException) {
        throw OnvifSoapParseException("Failed to parse SOAP response", error)
    }
}

internal fun parseServices(xml: String): List<OnvifService> =
    parseSoap<GetServicesResponse>(xml).services.map {
        OnvifService(
            namespace = it.namespace,
            xAddr = it.xAddr,
            version = OnvifVersion(major = it.version.major, minor = it.version.minor),
        )
    }

internal fun parseDeviceInformation(xml: String): OnvifDeviceInformation {
    val response = parseSoap<GetDeviceInformationResponse>(xml)
    return OnvifDeviceInformation(
        manufacturer = response.manufacturer,
        model = response.model,
        firmwareVersion = response.firmwareVersion,
        serialNumber = response.serialNumber,
        hardwareId = response.hardwareId,
    )
}

internal fun parseProfiles(xml: String): List<MediaProfile> =
    parseSoap<GetProfilesResponse>(xml).profiles.map {
        MediaProfile(
            token = it.token,
            name = it.name,
            videoEncoding = it.videoEncoderConfiguration?.encoding,
            width = it.videoEncoderConfiguration?.resolution?.width,
            height = it.videoEncoderConfiguration?.resolution?.height,
            fps = it.videoEncoderConfiguration?.rateControl?.frameRateLimit?.toInt(),
            bitrateKbps = it.videoEncoderConfiguration?.rateControl?.bitrateLimit,
            ptzConfigurationToken = it.ptzConfiguration?.token,
        )
    }

internal fun parseProfiles2(xml: String): List<MediaProfile> =
    parseSoap<GetProfiles2Response>(xml).profiles.map {
        val encoder = it.configurations?.videoEncoder
        MediaProfile(
            token = it.token,
            name = it.name,
            videoEncoding = encoder?.encoding,
            width = encoder?.resolution?.width,
            height = encoder?.resolution?.height,
            fps = encoder?.rateControl?.frameRateLimit?.toInt(),
            bitrateKbps = encoder?.rateControl?.bitrateLimit,
            ptzConfigurationToken = it.configurations?.ptz?.token,
        )
    }

internal fun parseStreamUri(xml: String): String = parseSoap<GetStreamUriResponse>(xml).uri

internal fun parseSnapshotUri(xml: String): String = parseSoap<GetSnapshotUriResponse>(xml).uri

internal fun parseStreamUri1(xml: String): String = parseSoap<GetStreamUri1Response>(xml).mediaUri.uri

internal fun parseSnapshotUri1(xml: String): String = parseSoap<GetSnapshotUri1Response>(xml).mediaUri.uri

/** Device UTC clock as epoch seconds, or null if the device did not report a UTC time. */
internal fun parseSystemDateAndTimeUtc(xml: String): Long? {
    val utc = parseSoap<GetSystemDateAndTimeResponse>(xml).systemDateAndTime.utcDateTime ?: return null
    return utcEpochSeconds(utc.date.year, utc.date.month, utc.date.day, utc.time.hour, utc.time.minute, utc.time.second)
}

internal fun parseHostname(xml: String): OnvifHostname {
    val response = parseSoap<GetHostnameResponse>(xml).hostnameInformation
    return OnvifHostname(fromDhcp = response.fromDhcp, name = response.name)
}

internal fun parsePtzPresets(xml: String): List<PtzPreset> =
    parseSoap<GetPresetsResponse>(xml).presets.map { preset ->
        PtzPreset(
            token = preset.token,
            name = preset.name,
            position = preset.position?.let { position ->
                PtzVector(
                    pan = position.panTilt?.x,
                    tilt = position.panTilt?.y,
                    zoom = position.zoom?.x,
                )
            },
        )
    }

internal fun parseSetPresetToken(xml: String): String = parseSoap<SetPresetResponse>(xml).presetToken
