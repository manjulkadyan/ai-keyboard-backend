package com.manjul.kbapi

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.manjul.kbapi.ai.FakeGateway
import com.manjul.kbapi.ai.GatewayErrorCode
import com.manjul.kbapi.testing.aiServices
import com.manjul.kbapi.testing.authed
import com.manjul.kbapi.testing.done
import com.manjul.kbapi.testing.rewriteBody
import com.manjul.kbapi.testing.testApp
import com.manjul.kbapi.testing.text
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The access-line fields that log-based metrics and alerts read (deploy/monitoring). */
class AccessLogFieldsTest {
    private val access = LoggerFactory.getLogger(ACCESS_LOGGER) as Logger
    private val appender = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun attach() {
        appender.start()
        access.addAppender(appender)
    }

    @AfterEach
    fun detach() {
        access.detachAppender(appender)
        appender.stop()
    }

    private fun lastLine(): JsonObject = Json.parseToJsonElement(appender.list.last().formattedMessage).jsonObject

    @Test
    fun `refusals carry their closed error code`() = testApp {
        client.get("/v1/quota")
        assertEquals("app_check", lastLine()["error_code"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a completed stream logs its outcome and first text time`() =
        testApp(aiServices(FakeGateway(listOf(text("Hello"), text(" world"), done())))) {
            val body = client.post("/v1/rewrite") {
                authed("fields-uid")
                contentType(ContentType.Application.Json)
                setBody(rewriteBody())
            }.bodyAsText()
            assertTrue(body.contains("event: done"))
            val line = lastLine()
            assertEquals("completed", line["stream_outcome"]!!.jsonPrimitive.content)
            val firstText = assertNotNull(line["first_text_ms"]).jsonPrimitive.long
            assertTrue(firstText >= 0)
        }

    @Test
    fun `a stream that fails after 200 says so`() =
        testApp(aiServices(FakeGateway(listOf(text("ok"), text("more")), failAt = 1, error = GatewayErrorCode.OTHER))) {
            client.post("/v1/rewrite") {
                authed("fields-uid")
                contentType(ContentType.Application.Json)
                setBody(rewriteBody())
            }.bodyAsText()
            val line = lastLine()
            assertEquals("200", line["status"]!!.jsonPrimitive.content)
            assertEquals("upstream_error", line["stream_outcome"]!!.jsonPrimitive.content)
            assertEquals("upstream_other", line["error_code"]!!.jsonPrimitive.content)
        }

    @Test
    fun `a 5xx access line is logged at ERROR`() =
        testApp(aiServices(FakeGateway(emptyList(), failAt = 0, error = GatewayErrorCode.OTHER))) {
            client.post("/v1/rewrite") {
                authed("fields-uid")
                contentType(ContentType.Application.Json)
                setBody(rewriteBody())
            }
            assertEquals(ch.qos.logback.classic.Level.ERROR, appender.list.last().level)
            assertEquals("upstream_other", lastLine()["error_code"]!!.jsonPrimitive.content)
        }
}
