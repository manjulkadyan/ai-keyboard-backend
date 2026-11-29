package com.manjul.kbapi

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.LoggingEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudLoggingLayoutTest {
    private val context = LoggerContext()
    private val layout = CloudLoggingLayout().apply {
        this.context = this@CloudLoggingLayoutTest.context
        start()
    }

    private fun line(logger: String, level: Level, message: String, error: Throwable? = null): JsonObject {
        val event = LoggingEvent("test", context.getLogger(logger), level, message, error, null)
        val out = layout.doLayout(event)
        assertTrue(out.endsWith("\n"))
        assertEquals(1, out.trimEnd('\n').lines().size, "one line per event")
        return Json.parseToJsonElement(out).jsonObject
    }

    @Test
    fun `access lines are merged at the top level with a severity`() {
        val access = """{"request_id":"r-1","route":"/v1/quota","status":200,"latency_ms":12,"method":"GET"}"""
        val json = line(ACCESS_LOGGER, Level.INFO, access)
        assertEquals("INFO", json["severity"]!!.jsonPrimitive.content)
        assertEquals("/v1/quota", json["route"]!!.jsonPrimitive.content)
        assertEquals("200", json["status"]!!.jsonPrimitive.content)
        assertEquals("GET /v1/quota 200 12ms", json["message"]!!.jsonPrimitive.content)
        assertEquals(ACCESS_LOGGER, json["logger"]!!.jsonPrimitive.content)
    }

    @Test
    fun `levels map to Cloud Logging severities`() {
        assertEquals("ERROR", line("x", Level.ERROR, "a")["severity"]!!.jsonPrimitive.content)
        assertEquals("WARNING", line("x", Level.WARN, "a")["severity"]!!.jsonPrimitive.content)
        assertEquals("DEBUG", line("x", Level.DEBUG, "a")["severity"]!!.jsonPrimitive.content)
    }

    @Test
    fun `other lines keep the message and name the event`() {
        val json = line("kbapi.audit", Level.INFO, "account_delete uid_hash=abc firebase_user=deleted")
        assertEquals("account_delete", json["event"]!!.jsonPrimitive.content)
        assertEquals("account_delete uid_hash=abc firebase_user=deleted", json["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an exception adds its class name only`() {
        val secret = "SECRET-PAYLOAD-123"
        val json = line("x", Level.ERROR, "boom", IllegalStateException("upstream said: $secret"))
        assertEquals("java.lang.IllegalStateException", json["exception_class"]!!.jsonPrimitive.content)
        assertFalse(json.toString().contains(secret))
        assertFalse(json.toString().contains("at com."), "no stack frames")
    }

    @Test
    fun `a non JSON access message is kept as text`() {
        val json = line(ACCESS_LOGGER, Level.INFO, "not json")
        assertEquals("not json", json["message"]!!.jsonPrimitive.content)
        assertNull(json["route"])
    }

    @Test
    fun `trace ids are read from both header formats`() {
        val id = "105445aa7843bc8bf206b12000100000"
        assertEquals(id, traceIdFrom("$id/1;o=1", null))
        assertEquals(id, traceIdFrom(null, "00-$id-00f067aa0ba902b7-01"))
        assertNull(traceIdFrom("not-a-trace/1", null))
        assertNull(traceIdFrom(null, "00-short-00f067aa0ba902b7-01"))
        assertNull(traceIdFrom(null, null))
    }
}
