package com.achozen.kmponvif

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.providers.BasicAuthCredentials
import io.ktor.client.plugins.auth.providers.DigestAuthCredentials
import io.ktor.client.plugins.auth.providers.basic
import io.ktor.client.plugins.auth.providers.digest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HeaderValueParam
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay

internal fun createDefaultHttpClient(
    logger: OnvifLogger? = null,
    credentials: OnvifCredentials? = null,
    transportConfig: OnvifTransportConfig = OnvifTransportConfig(),
): HttpClient =
    HttpClient {
        install(HttpTimeout) {
            requestTimeoutMillis = transportConfig.requestTimeoutMillis
            connectTimeoutMillis = transportConfig.connectTimeoutMillis
            socketTimeoutMillis = transportConfig.socketTimeoutMillis
        }
        // WS_USERNAME_TOKEN carries credentials inside the SOAP header (see executeSoap),
        // so no HTTP-level Auth plugin is installed for that mode.
        if (credentials != null && transportConfig.authMode != OnvifAuthMode.WS_USERNAME_TOKEN) {
            install(Auth) {
                if (transportConfig.authMode != OnvifAuthMode.DIGEST_ONLY) {
                    basic {
                        credentials {
                            BasicAuthCredentials(
                                username = credentials.username,
                                password = credentials.password,
                            )
                        }
                    }
                }
                if (transportConfig.authMode != OnvifAuthMode.BASIC_ONLY) {
                    digest {
                        credentials {
                            DigestAuthCredentials(
                                username = credentials.username,
                                password = credentials.password,
                            )
                        }
                    }
                }
            }
        }
        if (logger != null) {
            install(Logging) {
                this.logger = object : Logger {
                    override fun log(message: String) {
                        logger.debug(message)
                    }
                }
                level = LogLevel.INFO
            }
        }
    }

internal suspend fun executeSoap(
    httpClient: HttpClient,
    endpoint: String,
    body: String,
    transportConfig: OnvifTransportConfig = OnvifTransportConfig(),
    credentials: OnvifCredentials? = null,
    clockOffsetSeconds: Long = 0,
    requestTimeoutMillis: Long? = null,
): String {
    var attempt = 0
    while (true) {
        try {
            // Inject a fresh WS-Security header (new nonce + timestamp) on every attempt.
            val requestBody =
                if (transportConfig.authMode == OnvifAuthMode.WS_USERNAME_TOKEN && credentials != null) {
                    if ("<soap:Header>" in body) {
                        // Requests with WS-Addressing headers (events) already have a header: add Security to it.
                        body.replaceFirst(
                            "<soap:Header>",
                            "<soap:Header>" + OnvifWsSecurity.buildSecurityElement(credentials, clockOffsetSeconds),
                        )
                    } else {
                        body.replaceFirst("<soap:Body>", OnvifWsSecurity.buildHeader(credentials, clockOffsetSeconds) + "<soap:Body>")
                    }
                } else {
                    body
                }
            val response = httpClient.post(endpoint) {
                contentType(soapContentType)
                if (transportConfig.closeConnections) {
                    header(HttpHeaders.Connection, "close")
                }
                setBody(requestBody)
                // Long-poll requests (PullMessages) need more time than the client-wide default.
                if (requestTimeoutMillis != null && httpClient.pluginOrNull(HttpTimeout) != null) {
                    timeout {
                        this.requestTimeoutMillis = requestTimeoutMillis
                        socketTimeoutMillis = requestTimeoutMillis
                    }
                }
            }
            return when {
                response.status.value in 200..299 -> response.bodyAsText()
                response.status == HttpStatusCode.Unauthorized -> throw OnvifUnauthorizedException()
                response.status == HttpStatusCode.Forbidden -> throw OnvifForbiddenException()
                // WS-Security failures come back as a SOAP fault (usually HTTP 400 or 500) with the
                // ter:NotAuthorized subcode rather than as HTTP 401.
                isNotAuthorizedFault(response.bodyAsText()) -> throw OnvifUnauthorizedException()
                else -> throw OnvifInvalidResponseException(
                    "Invalid response from device: ${response.status}" +
                        (soapFaultReason(response.bodyAsText())?.let { " ($it)" } ?: ""),
                )
            }
        } catch (error: Throwable) {
            val shouldRetry = error is ClosedByteChannelException && attempt < transportConfig.maxRetries
            if (!shouldRetry) {
                throw when (error) {
                    is ClosedByteChannelException -> OnvifTransportException(
                        "Request to $endpoint failed because the device closed the connection unexpectedly",
                        error,
                    )
                    is HttpRequestTimeoutException, is TimeoutCancellationException -> OnvifTimeoutException(
                        "Request to $endpoint timed out after ${requestTimeoutMillis ?: transportConfig.requestTimeoutMillis} ms",
                        error,
                    )
                    else -> error
                }
            }
            attempt += 1
            delay(transportConfig.retryDelayMillis)
        }
    }
}

/** The human-readable reason of a SOAP fault, if the body is one. */
internal fun soapFaultReason(body: String): String? {
    if (!body.contains("Fault")) return null
    return runCatching {
        val fault = parseXmlTree(body).find("Fault") ?: return null
        (fault.find("Reason")?.find("Text")?.text ?: fault.find("faultstring")?.text)?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

internal fun isNotAuthorizedFault(body: String): Boolean =
    body.contains("Fault") && body.contains("NotAuthorized")

private val soapContentType: ContentType =
    ContentType(
        contentType = "application",
        contentSubtype = "soap+xml",
        parameters = listOf(HeaderValueParam("charset", "utf-8")),
    )
