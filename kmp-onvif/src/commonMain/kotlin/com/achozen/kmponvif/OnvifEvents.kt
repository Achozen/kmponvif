package com.achozen.kmponvif

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// ---------------------------------------------------------------------------------------------
// Public models
// ---------------------------------------------------------------------------------------------

/** What the camera's event service can report (GetEventProperties). */
public data class OnvifEventProperties(
    /** Every topic the camera advertises, e.g. `tns1:VideoSource/MotionAlarm`. */
    val topics: List<OnvifEventTopic>,
    val topicNamespaceLocations: List<String>,
    /** True when the topic set never changes while the device runs. */
    val fixedTopicSet: Boolean,
    val topicExpressionDialects: List<String>,
    val messageContentFilterDialects: List<String>,
) {
    /** The topics that report motion. */
    val motionTopics: List<OnvifEventTopic> get() = topics.filter { it.isMotion }
}

public data class OnvifEventTopic(
    /** Topic path with the ONVIF topic namespace written as `tns1`, e.g. `tns1:RuleEngine/CellMotionDetector/Motion`. */
    val path: String,
    /** True for property events (stateful: Initialized / Changed / Deleted). */
    val isProperty: Boolean,
    val sourceItems: List<OnvifEventItemDescription> = emptyList(),
    val keyItems: List<OnvifEventItemDescription> = emptyList(),
    val dataItems: List<OnvifEventItemDescription> = emptyList(),
) {
    val isMotion: Boolean get() = isMotionTopic(path)
}

public data class OnvifEventItemDescription(
    val name: String,
    /** XML schema type, e.g. `xs:boolean` or `tt:ReferenceToken`. */
    val type: String?,
)

public enum class OnvifPropertyOperation {
    INITIALIZED,
    CHANGED,
    DELETED,
}

/** One notification received from the camera. */
public data class OnvifEventMessage(
    /** Topic path with the ONVIF topic namespace written as `tns1`. */
    val topic: String,
    /** Event time as reported by the camera (ISO-8601, UTC), if present. */
    val utcTime: String?,
    val propertyOperation: OnvifPropertyOperation?,
    val source: Map<String, String>,
    val key: Map<String, String>,
    val data: Map<String, String>,
) {
    val isMotion: Boolean get() = isMotionTopic(topic)

    /**
     * For motion topics, whether motion is currently detected. Reads the boolean data item the
     * common motion topics use (`State` for VideoSource/MotionAlarm, `IsMotion` for
     * RuleEngine/CellMotionDetector/Motion). Null for other topics or an unknown payload.
     */
    val motionActive: Boolean?
        get() {
            if (!isMotion) return null
            val preferred = listOf("IsMotion", "State", "Motion", "Value", "Active")
            val value = preferred.firstNotNullOfOrNull { name ->
                data.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
            } ?: data.values.firstOrNull { it.toBooleanOrNull() != null }
            return value?.toBooleanOrNull()
        }

    /** The video source (or rule) the event is about, used to tell simultaneous motion reports apart. */
    val sourceToken: String?
        get() = source["VideoSourceConfigurationToken"]
            ?: source["VideoSourceToken"]
            ?: source["Source"]
            ?: source.values.firstOrNull()
}

public data class OnvifPullMessagesResult(
    val currentTime: String?,
    val terminationTime: String?,
    val messages: List<OnvifEventMessage>,
)

// ---------------------------------------------------------------------------------------------
// PullPoint subscription
// ---------------------------------------------------------------------------------------------

/**
 * A PullPoint subscription on the camera (CreatePullPointSubscription). Call [pullMessages] in a
 * loop, [renew] before it expires and [unsubscribe] when done. [OnvifDevice.events] does all of
 * this for you.
 */
public class OnvifPullPointSubscription internal constructor(
    private val device: OnvifDevice,
    /** Subscription manager address as returned by the camera. */
    public val address: String,
    private val referenceParametersXml: String,
    public val currentTime: String?,
    public val terminationTime: String?,
) {
    /**
     * Waits up to [timeout] for events (long poll) and returns what arrived, possibly nothing.
     */
    public suspend fun pullMessages(
        timeout: Duration = 10.seconds,
        messageLimit: Int = 100,
    ): OnvifPullMessagesResult {
        val response = device.soapToAddress(
            address = address,
            body = OnvifEventCommands.pullMessages(address, referenceParametersXml, timeout, messageLimit),
            requestTimeoutMillis = timeout.inWholeMilliseconds + PULL_TIMEOUT_MARGIN_MS,
        )
        return parsePullMessagesResponse(response)
    }

    /** Extends the subscription by [duration] from now. Returns the new termination time, if reported. */
    public suspend fun renew(duration: Duration = 60.seconds): String? {
        val response = device.soapToAddress(
            address = address,
            body = OnvifEventCommands.renew(address, referenceParametersXml, duration),
        )
        return runCatching { parseXmlTree(response).soapBodyContent().childText("TerminationTime") }.getOrNull()
    }

    public suspend fun unsubscribe() {
        device.soapToAddress(
            address = address,
            body = OnvifEventCommands.unsubscribe(address, referenceParametersXml),
        )
    }

    private companion object {
        const val PULL_TIMEOUT_MARGIN_MS = 10_000L
    }
}

/**
 * Subscribes to the camera's events and emits every notification until the collector stops.
 * The subscription is renewed in the background of the pull loop and removed on cancellation.
 * Errors (network loss, subscription dropped by the camera) end the flow with an exception;
 * use `retry`/`retryWhen` to resubscribe.
 */
public fun OnvifDevice.events(
    pullTimeout: Duration = 10.seconds,
    subscriptionDuration: Duration = 60.seconds,
    messageLimit: Int = 100,
): Flow<OnvifEventMessage> = flow {
    val subscription = createPullPointSubscription(subscriptionDuration)
    var lastRenew = TimeSource.Monotonic.markNow()
    try {
        while (true) {
            if (lastRenew.elapsedNow() >= subscriptionDuration / 2) {
                subscription.renew(subscriptionDuration)
                lastRenew = TimeSource.Monotonic.markNow()
            }
            val result = subscription.pullMessages(pullTimeout, messageLimit)
            result.messages.forEach { emit(it) }
        }
    } finally {
        withContext(NonCancellable) {
            try {
                subscription.unsubscribe()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Best effort: the camera drops the subscription when it expires anyway.
            }
        }
    }
}

/**
 * True while the camera reports motion on any motion topic and video source, false otherwise.
 * Starts with the camera's current state when it sends Initialized property events.
 */
public fun OnvifDevice.motionDetected(
    pullTimeout: Duration = 10.seconds,
    subscriptionDuration: Duration = 60.seconds,
): Flow<Boolean> = flow {
    // Per collection, so a retried flow starts from a clean state.
    val active = mutableMapOf<String, Boolean>()
    emitAll(
        events(pullTimeout, subscriptionDuration).mapNotNull { message ->
            val state = message.motionActive ?: return@mapNotNull null
            active["${message.topic}|${message.sourceToken}"] = state
            active.values.any { it }
        },
    )
}.distinctUntilChanged()

// ---------------------------------------------------------------------------------------------
// Commands
// ---------------------------------------------------------------------------------------------

internal object OnvifEventCommands {
    const val EVENTS_NS = "http://www.onvif.org/ver10/events/wsdl"
    const val WSNT_NS = "http://docs.oasis-open.org/wsn/b-2"
    const val WSA_NS = "http://www.w3.org/2005/08/addressing"
    const val TOPICS_NS = "http://www.onvif.org/ver10/topics"

    private const val envelopeStart =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<soap:Envelope " +
            "xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\" " +
            "xmlns:wsa=\"$WSA_NS\">"

    private fun envelope(header: String?, body: String): String =
        envelopeStart +
            (header?.let { "<soap:Header>$it</soap:Header>" } ?: "") +
            "<soap:Body>$body</soap:Body></soap:Envelope>"

    private fun addressingHeader(action: String, to: String, referenceParametersXml: String): String =
        "<wsa:Action>$action</wsa:Action>" +
            "<wsa:To>${OnvifCommands.escapeXml(to)}</wsa:To>" +
            referenceParametersXml

    val getEventProperties: String = envelope(null, "<GetEventProperties xmlns=\"$EVENTS_NS\"/>")

    fun createPullPointSubscription(initialTerminationTime: Duration, topicFilter: String?): String =
        envelope(
            null,
            "<CreatePullPointSubscription xmlns=\"$EVENTS_NS\">" +
                (topicFilter?.let {
                    "<Filter><wsnt:TopicExpression xmlns:wsnt=\"$WSNT_NS\" xmlns:tns1=\"$TOPICS_NS\" " +
                        "Dialect=\"http://www.onvif.org/ver10/tev/topicExpression/ConcreteSet\">" +
                        OnvifCommands.escapeXml(it) +
                        "</wsnt:TopicExpression></Filter>"
                } ?: "") +
                "<InitialTerminationTime>${initialTerminationTime.toIsoString()}</InitialTerminationTime>" +
                "</CreatePullPointSubscription>",
        )

    fun pullMessages(address: String, referenceParametersXml: String, timeout: Duration, messageLimit: Int): String =
        envelope(
            addressingHeader("$EVENTS_NS/PullPointSubscription/PullMessagesRequest", address, referenceParametersXml),
            "<PullMessages xmlns=\"$EVENTS_NS\">" +
                "<Timeout>${timeout.toIsoString()}</Timeout>" +
                "<MessageLimit>$messageLimit</MessageLimit>" +
                "</PullMessages>",
        )

    fun renew(address: String, referenceParametersXml: String, duration: Duration): String =
        envelope(
            addressingHeader("http://docs.oasis-open.org/wsn/bw-2/SubscriptionManager/RenewRequest", address, referenceParametersXml),
            "<Renew xmlns=\"$WSNT_NS\"><TerminationTime>${duration.toIsoString()}</TerminationTime></Renew>",
        )

    fun unsubscribe(address: String, referenceParametersXml: String): String =
        envelope(
            addressingHeader("http://docs.oasis-open.org/wsn/bw-2/SubscriptionManager/UnsubscribeRequest", address, referenceParametersXml),
            "<Unsubscribe xmlns=\"$WSNT_NS\"/>",
        )
}

// ---------------------------------------------------------------------------------------------
// Parsing
// ---------------------------------------------------------------------------------------------

internal class ParsedSubscription(
    val address: String,
    val referenceParametersXml: String,
    val currentTime: String?,
    val terminationTime: String?,
)

internal fun parseCreatePullPointSubscriptionResponse(xml: String): ParsedSubscription {
    val response = parseXmlTree(xml).soapBodyContent()
    val reference = response.child("SubscriptionReference")
        ?: throw OnvifSoapParseException("No SubscriptionReference in response", IllegalStateException(response.localName))
    val address = reference.childText("Address")?.takeIf { it.isNotEmpty() }
        ?: throw OnvifSoapParseException("Subscription has no address", IllegalStateException("empty Address"))
    // Reference parameters must be echoed back as SOAP headers on every later request.
    val referenceParameters = reference.child("ReferenceParameters")?.children.orEmpty().joinToString("") { it.toXml() }
    return ParsedSubscription(
        address = address,
        referenceParametersXml = referenceParameters,
        currentTime = response.childText("CurrentTime"),
        terminationTime = response.childText("TerminationTime"),
    )
}

internal fun parsePullMessagesResponse(xml: String): OnvifPullMessagesResult {
    val response = parseXmlTree(xml).soapBodyContent()
    return OnvifPullMessagesResult(
        currentTime = response.childText("CurrentTime"),
        terminationTime = response.childText("TerminationTime"),
        messages = response.childrenNamed("NotificationMessage").mapNotNull(::parseNotificationMessage),
    )
}

private fun parseNotificationMessage(node: XmlNode): OnvifEventMessage? {
    val topicNode = node.child("Topic") ?: return null
    val message = node.child("Message")?.let { wrapper -> wrapper.child("Message") ?: wrapper } ?: return null
    return OnvifEventMessage(
        topic = normalizeTopic(topicNode.text, topicNode),
        utcTime = message.attribute("UtcTime"),
        propertyOperation = when (message.attribute("PropertyOperation")?.lowercase()) {
            "initialized" -> OnvifPropertyOperation.INITIALIZED
            "changed" -> OnvifPropertyOperation.CHANGED
            "deleted" -> OnvifPropertyOperation.DELETED
            else -> null
        },
        source = message.child("Source").simpleItems(),
        key = message.child("Key").simpleItems(),
        data = message.child("Data").simpleItems(),
    )
}

private fun XmlNode?.simpleItems(): Map<String, String> {
    if (this == null) return emptyMap()
    val result = LinkedHashMap<String, String>()
    childrenNamed("SimpleItem").forEach { item ->
        val name = item.attribute("Name") ?: return@forEach
        result[name] = item.attribute("Value") ?: item.text
    }
    // ElementItems carry structured payloads (cell layouts, polygons...); keep them flattened.
    childrenNamed("ElementItem").forEach { item ->
        val name = item.attribute("Name") ?: return@forEach
        item.children.firstOrNull()?.flatten(includeSelf = false)?.forEach { (key, value) -> result["$name.$key"] = value }
    }
    return result
}

/** Writes the ONVIF topic namespace prefix as `tns1`, whatever prefix the camera used. */
internal fun normalizeTopic(raw: String, context: XmlNode): String {
    val topic = raw.trim()
    val colon = topic.indexOf(':')
    if (colon <= 0 || topic.substring(0, colon).contains('/')) return topic
    val prefix = topic.substring(0, colon)
    val namespace = context.resolvePrefix(prefix)
    return if (namespace == OnvifEventCommands.TOPICS_NS) "tns1:${topic.substring(colon + 1)}" else topic
}

internal fun parseEventProperties(xml: String): OnvifEventProperties {
    val response = parseXmlTree(xml).soapBodyContent()
    val topicSet = response.child("TopicSet")
    val topics = mutableListOf<OnvifEventTopic>()

    fun visit(node: XmlNode, path: List<String>) {
        if (node.localName == "MessageDescription") return
        val segment = if (path.isEmpty()) {
            val namespace = node.namespace
            val prefix = when {
                namespace == OnvifEventCommands.TOPICS_NS -> "tns1"
                node.prefix.isNotEmpty() -> node.prefix
                else -> ""
            }
            if (prefix.isEmpty()) node.localName else "$prefix:${node.localName}"
        } else {
            node.localName
        }
        val currentPath = path + segment
        val description = node.child("MessageDescription")
        val isTopic = description != null || node.attribute("topic")?.equals("true", ignoreCase = true) == true
        if (isTopic) {
            topics += OnvifEventTopic(
                path = currentPath.joinToString("/"),
                isProperty = description?.attribute("IsProperty")?.equals("true", ignoreCase = true) == true,
                sourceItems = description?.child("Source").itemDescriptions(),
                keyItems = description?.child("Key").itemDescriptions(),
                dataItems = description?.child("Data").itemDescriptions(),
            )
        }
        node.children.forEach { visit(it, currentPath) }
    }
    topicSet?.children?.forEach { visit(it, emptyList()) }

    return OnvifEventProperties(
        topics = topics,
        topicNamespaceLocations = response.childrenNamed("TopicNamespaceLocation").map { it.text },
        fixedTopicSet = response.childText("FixedTopicSet")?.toBooleanOrNull() ?: false,
        topicExpressionDialects = response.childrenNamed("TopicExpressionDialect").map { it.text },
        messageContentFilterDialects = response.childrenNamed("MessageContentFilterDialect").map { it.text },
    )
}

private fun XmlNode?.itemDescriptions(): List<OnvifEventItemDescription> =
    this?.children.orEmpty()
        .filter { it.localName == "SimpleItemDescription" || it.localName == "ElementItemDescription" }
        .mapNotNull { item ->
            val name = item.attribute("Name") ?: return@mapNotNull null
            OnvifEventItemDescription(name = name, type = item.attribute("Type"))
        }

private fun isMotionTopic(path: String): Boolean {
    val lower = path.lowercase()
    return "motion" in lower && "tamper" !in lower
}

private fun String.toBooleanOrNull(): Boolean? = when (trim().lowercase()) {
    "true", "1", "on", "active" -> true
    "false", "0", "off", "inactive" -> false
    else -> null
}
