package com.achozen.kmponvif

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnvifEventsTest {

    private val eventPropertiesXml = """
        <env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope" xmlns:tev="http://www.onvif.org/ver10/events/wsdl"
            xmlns:wstop="http://docs.oasis-open.org/wsn/t-1" xmlns:tt="http://www.onvif.org/ver10/schema"
            xmlns:tns1="http://www.onvif.org/ver10/topics" xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2">
          <env:Body>
            <tev:GetEventPropertiesResponse>
              <tev:TopicNamespaceLocation>http://www.onvif.org/onvif/ver10/topics/topicns.xml</tev:TopicNamespaceLocation>
              <wsnt:FixedTopicSet>true</wsnt:FixedTopicSet>
              <wstop:TopicSet>
                <tns1:VideoSource wstop:topic="false">
                  <MotionAlarm wstop:topic="true">
                    <tt:MessageDescription IsProperty="true">
                      <tt:Source><tt:SimpleItemDescription Name="Source" Type="tt:ReferenceToken"/></tt:Source>
                      <tt:Data><tt:SimpleItemDescription Name="State" Type="xs:boolean"/></tt:Data>
                    </tt:MessageDescription>
                  </MotionAlarm>
                  <GlobalSceneChange>
                    <ImagingService wstop:topic="true">
                      <tt:MessageDescription IsProperty="true">
                        <tt:Data><tt:SimpleItemDescription Name="State" Type="xs:boolean"/></tt:Data>
                      </tt:MessageDescription>
                    </ImagingService>
                  </GlobalSceneChange>
                </tns1:VideoSource>
                <tns1:RuleEngine>
                  <CellMotionDetector>
                    <Motion wstop:topic="true">
                      <tt:MessageDescription IsProperty="true">
                        <tt:Source>
                          <tt:SimpleItemDescription Name="VideoSourceConfigurationToken" Type="tt:ReferenceToken"/>
                          <tt:SimpleItemDescription Name="Rule" Type="xs:string"/>
                        </tt:Source>
                        <tt:Data><tt:SimpleItemDescription Name="IsMotion" Type="xs:boolean"/></tt:Data>
                      </tt:MessageDescription>
                    </Motion>
                  </CellMotionDetector>
                </tns1:RuleEngine>
              </wstop:TopicSet>
              <wsnt:TopicExpressionDialect>http://www.onvif.org/ver10/tev/topicExpression/ConcreteSet</wsnt:TopicExpressionDialect>
              <tev:MessageContentFilterDialect>http://www.onvif.org/ver10/tev/messageContentFilter/ItemFilter</tev:MessageContentFilterDialect>
            </tev:GetEventPropertiesResponse>
          </env:Body>
        </env:Envelope>
    """.trimIndent()

    @Test
    fun parsesEventPropertiesTopicTree() {
        val properties = parseEventProperties(eventPropertiesXml)

        assertEquals(
            listOf(
                "tns1:VideoSource/MotionAlarm",
                "tns1:VideoSource/GlobalSceneChange/ImagingService",
                "tns1:RuleEngine/CellMotionDetector/Motion",
            ),
            properties.topics.map { it.path },
        )
        assertTrue(properties.fixedTopicSet)
        val alarm = properties.topics.first()
        assertTrue(alarm.isProperty)
        assertEquals(listOf(OnvifEventItemDescription("Source", "tt:ReferenceToken")), alarm.sourceItems)
        assertEquals(listOf(OnvifEventItemDescription("State", "xs:boolean")), alarm.dataItems)
        assertEquals(
            listOf("tns1:VideoSource/MotionAlarm", "tns1:RuleEngine/CellMotionDetector/Motion"),
            properties.motionTopics.map { it.path },
        )
        assertEquals(1, properties.messageContentFilterDialects.size)
    }

    private val subscribeResponse = """
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa5="http://www.w3.org/2005/08/addressing"
            xmlns:tev="http://www.onvif.org/ver10/events/wsdl" xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2" xmlns:dn="http://www.dahua.com/ref">
          <SOAP-ENV:Body>
            <tev:CreatePullPointSubscriptionResponse>
              <tev:SubscriptionReference>
                <wsa5:Address>http://192.168.0.99/onvif/event/subscription_7</wsa5:Address>
                <wsa5:ReferenceParameters><dn:SubscriptionId>7</dn:SubscriptionId></wsa5:ReferenceParameters>
              </tev:SubscriptionReference>
              <wsnt:CurrentTime>2026-12-16T10:00:00Z</wsnt:CurrentTime>
              <wsnt:TerminationTime>2026-12-16T10:01:00Z</wsnt:TerminationTime>
            </tev:CreatePullPointSubscriptionResponse>
          </SOAP-ENV:Body>
        </SOAP-ENV:Envelope>
    """.trimIndent()

    private fun pullResponse(vararg messages: String) = """
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope" xmlns:tev="http://www.onvif.org/ver10/events/wsdl"
            xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2" xmlns:tt="http://www.onvif.org/ver10/schema" xmlns:ons="http://www.onvif.org/ver10/topics">
          <SOAP-ENV:Body>
            <tev:PullMessagesResponse>
              <tev:CurrentTime>2026-12-16T10:00:05Z</tev:CurrentTime>
              <tev:TerminationTime>2026-12-16T10:01:05Z</tev:TerminationTime>
              ${messages.joinToString("")}
            </tev:PullMessagesResponse>
          </SOAP-ENV:Body>
        </SOAP-ENV:Envelope>
    """.trimIndent()

    private fun motionAlarm(state: Boolean, operation: String = "Changed") = """
        <wsnt:NotificationMessage>
          <wsnt:Topic Dialect="http://www.onvif.org/ver10/tev/topicExpression/ConcreteSet">ons:VideoSource/MotionAlarm</wsnt:Topic>
          <wsnt:Message>
            <tt:Message UtcTime="2026-12-16T10:00:04Z" PropertyOperation="$operation">
              <tt:Source><tt:SimpleItem Name="Source" Value="000"/></tt:Source>
              <tt:Data><tt:SimpleItem Name="State" Value="$state"/></tt:Data>
            </tt:Message>
          </wsnt:Message>
        </wsnt:NotificationMessage>
    """.trimIndent()

    @Test
    fun parsesSubscriptionReferenceWithReferenceParameters() {
        val parsed = parseCreatePullPointSubscriptionResponse(subscribeResponse)
        assertEquals("http://192.168.0.99/onvif/event/subscription_7", parsed.address)
        assertEquals("2026-12-16T10:01:00Z", parsed.terminationTime)
        assertTrue(parsed.referenceParametersXml.contains("<dn:SubscriptionId"))
        assertTrue(parsed.referenceParametersXml.contains("xmlns:dn=\"http://www.dahua.com/ref\""))
        assertTrue(parsed.referenceParametersXml.contains(">7</dn:SubscriptionId>"))
    }

    @Test
    fun parsesMotionNotificationAndNormalizesTopicPrefix() {
        val result = parsePullMessagesResponse(pullResponse(motionAlarm(true, "Initialized")))
        val message = result.messages.single()
        assertEquals("tns1:VideoSource/MotionAlarm", message.topic)
        assertEquals(OnvifPropertyOperation.INITIALIZED, message.propertyOperation)
        assertEquals("2026-12-16T10:00:04Z", message.utcTime)
        assertEquals(mapOf("Source" to "000"), message.source)
        assertEquals(mapOf("State" to "true"), message.data)
        assertTrue(message.isMotion)
        assertEquals(true, message.motionActive)
        assertEquals("000", message.sourceToken)
    }

    @Test
    fun readsCellMotionDetectorIsMotion() {
        val message = OnvifEventMessage(
            topic = "tns1:RuleEngine/CellMotionDetector/Motion",
            utcTime = null,
            propertyOperation = OnvifPropertyOperation.CHANGED,
            source = mapOf("VideoSourceConfigurationToken" to "VSC1", "Rule" to "MyMotion"),
            key = emptyMap(),
            data = mapOf("IsMotion" to "false"),
        )
        assertEquals(false, message.motionActive)
        assertEquals("VSC1", message.sourceToken)
    }

    @Test
    fun nonMotionTopicHasNoMotionState() {
        val message = OnvifEventMessage(
            topic = "tns1:VideoSource/GlobalSceneChange/ImagingService",
            utcTime = null,
            propertyOperation = null,
            source = emptyMap(),
            key = emptyMap(),
            data = mapOf("State" to "true"),
        )
        assertFalse(message.isMotion)
        assertNull(message.motionActive)
    }

    @Test
    fun emptyPullResponseHasNoMessages() {
        assertTrue(parsePullMessagesResponse(pullResponse()).messages.isEmpty())
    }

    private fun services(): String =
        "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\" " +
            "xmlns:tt=\"http://www.onvif.org/ver10/schema\"><s:Body><tds:GetServicesResponse>" +
            listOf(
                "http://www.onvif.org/ver10/device/wsdl" to "/onvif/device_service",
                "http://www.onvif.org/ver10/events/wsdl" to "/onvif/event_service",
            ).joinToString("") { (ns, path) ->
                "<tds:Service><tds:Namespace>$ns</tds:Namespace><tds:XAddr>http://192.168.0.99$path</tds:XAddr>" +
                    "<tds:Version><tt:Major>2</tt:Major><tt:Minor>0</tt:Minor></tds:Version></tds:Service>"
            } +
            "</tds:GetServicesResponse></s:Body></s:Envelope>"

    @Test
    fun motionFlowSubscribesPullsAndUnsubscribes() = runTest {
        val requests = mutableListOf<Pair<String, String>>()
        var pulls = 0
        val client = HttpClient(MockEngine { request ->
            val body = (request.body as TextContent).text
            requests += request.url.toString() to body
            val response = when {
                "GetSystemDateAndTime" in body -> ""
                "GetServices" in body -> services()
                "CreatePullPointSubscription" in body -> subscribeResponse
                "PullMessages" in body -> {
                    pulls++
                    when (pulls) {
                        1 -> pullResponse(motionAlarm(false, "Initialized"))
                        2 -> pullResponse()
                        3 -> pullResponse(motionAlarm(true))
                        else -> pullResponse(motionAlarm(false))
                    }
                }
                "Unsubscribe" in body -> "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Body/></s:Envelope>"
                else -> error("Unexpected request: $body")
            }
            respond(response, HttpStatusCode.OK)
        })
        val device = OnvifDevice.connect(
            baseUrl = "http://10.0.0.7/onvif/device_service",
            credentials = OnvifCredentials("admin", "secret"),
            httpClient = client,
            transportConfig = OnvifTransportConfig(authMode = OnvifAuthMode.WS_USERNAME_TOKEN, syncClockWithDevice = false),
        ).device

        assertTrue(device.supportsEvents)
        val states = device.motionDetected().take(3).toList()
        assertEquals(listOf(false, true, false), states)

        val pull = requests.first { "PullMessages" in it.second }
        // Host rewritten to the one we connected to, path kept from the subscription address.
        assertEquals("http://10.0.0.7/onvif/event/subscription_7", pull.first)
        assertTrue(pull.second.contains("<wsa:To>http://192.168.0.99/onvif/event/subscription_7</wsa:To>"))
        assertTrue(pull.second.contains("PullMessagesRequest</wsa:Action>"))
        assertTrue(pull.second.contains("SubscriptionId"))
        // WS-Security merged into the existing header, not a second header.
        assertEquals(1, Regex("<soap:Header>").findAll(pull.second).count())
        assertTrue(pull.second.contains("<wsse:Security"))
        assertTrue(requests.last().second.contains("<Unsubscribe"))
    }
}
