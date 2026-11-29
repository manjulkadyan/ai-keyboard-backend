package com.manjul.kbapi

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.LayoutBase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * One JSON object per line in the shape Cloud Logging parses from Cloud Run stdout: `severity`, `message`, `time`
 * and the logger name, so log-based metrics and alerts can filter on fields (`jsonPayload.status`, ...) instead of
 * regexes over text. Plain-text lines were all tagged severity DEFAULT, so no alert could key on errors.
 *
 * Access lines (logger [ACCESS_LOGGER]) are already one JSON object built from [LogField] only; their fields are
 * merged at the top level. Every other line keeps its formatted message as `message`, plus `event`, its first
 * word (`account_delete`, `spend_breaker_open`, ...).
 *
 * Redaction (TRD §5.4, PC-10) is unchanged from the old `%nopex` pattern: an exception's message and stack are
 * never written. Only the exception's class name is kept, as `exception_class`.
 */
class CloudLoggingLayout : LayoutBase<ILoggingEvent>() {
    override fun doLayout(event: ILoggingEvent): String {
        val fields = linkedMapOf<String, JsonElement>(
            "severity" to JsonPrimitive(severity(event.level)),
            "time" to JsonPrimitive(Instant.ofEpochMilli(event.timeStamp).toString()),
            "logger" to JsonPrimitive(event.loggerName),
        )
        val message = event.formattedMessage.orEmpty()
        val access = if (event.loggerName == ACCESS_LOGGER) parseObject(message) else null
        if (access != null) {
            fields["message"] = JsonPrimitive(accessSummary(access))
            access.forEach { (key, value) -> if (key !in fields) fields[key] = value }
        } else {
            fields["message"] = JsonPrimitive(message)
            eventName(message)?.let { fields["event"] = JsonPrimitive(it) }
        }
        event.throwableProxy?.className?.let { fields["exception_class"] = JsonPrimitive(it) }
        return JsonObject(fields).toString() + "\n"
    }

    companion object {
        private val EventWord = Regex("^([a-z][a-z0-9_]{0,63})\\b")

        /** Cloud Logging `LogSeverity` names. */
        fun severity(level: Level): String = when (level.toInt()) {
            Level.ERROR_INT -> "ERROR"
            Level.WARN_INT -> "WARNING"
            Level.INFO_INT -> "INFO"
            else -> "DEBUG"
        }

        /** The first snake_case word of a message such as `account_delete uid_hash=... firebase_user=deleted`. */
        fun eventName(message: String): String? = EventWord.find(message)?.groupValues?.get(1)

        /** A short `message` for the Logs Explorer list, built from the access line's own fields. */
        private fun accessSummary(fields: JsonObject): String {
            fun value(key: String) = (fields[key] as? JsonPrimitive)?.content ?: "-"
            return "${value("method")} ${value("route")} ${value("status")} ${value("latency_ms")}ms"
        }

        private fun parseObject(text: String): JsonObject? = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }
}
