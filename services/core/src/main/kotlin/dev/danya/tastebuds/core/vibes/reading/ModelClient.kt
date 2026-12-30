package dev.danya.tastebuds.core.vibes.reading

import dev.danya.tastebuds.core.vibes.NoteFeel
import dev.danya.tastebuds.core.vibes.VibeAxis
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.ConnectException
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** How a call to the model ended. The names are stored. */
internal enum class CallOutcome {
    /** Not yet, or the worker is gone and nobody knows. */
    UNFINISHED,
    READ,

    /** It answered, but not with what we asked for. Asking again would cost the same and hardly help. */
    UNUSABLE,

    /** It didn't accept this request. Others can still work. */
    REJECTED,

    /** It takes no requests from us now: too many, a wrong key, no money left. */
    REFUSED,

    /** No answer, or an error on its side. Several of these pause the reading for everybody, so no text may be able to cause one. */
    FAILED,
}

/** Holds nothing that the model has written. */
internal class CallResult(
    val outcome: CallOutcome,
    /** Null when nobody knows what the call has cost. */
    val usage: Usage?,
    val feel: NoteFeel? = null,
    /** How long the model asks us to wait. */
    val retryAfter: Duration? = null,
)

/**
 * Asks the model of Anthropic about a text. It uses the JDK's client directly: one request needs no SDK, which would also repeat
 * failed requests on its own, and Spring's clients leave traces. It never repeats a request, and no exception gets out, because
 * its message could quote the text or the key.
 */
internal class ModelClient(
    private val properties: AnthropicProperties,
    private val rubric: String,
) : AutoCloseable {
    private val json = JsonMapper.builder().build()
    private val threads = Executors.newVirtualThreadPerTaskExecutor()
    private val http =
        HttpClient
            .newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()

    /** The whole of what leaves our system about a text. */
    fun request(
        kind: String,
        title: String,
        text: String,
    ): ByteArray {
        val question = mapOf("work" to mapOf("kind" to kind, "title" to title.take(LONGEST_TITLE)), "note" to text)
        return json.writeValueAsBytes(
            mapOf(
                "model" to properties.model,
                "max_tokens" to MAX_ANSWER_TOKENS,
                "thinking" to mapOf("type" to "disabled"),
                "system" to listOf(mapOf("type" to "text", "text" to rubric, "cache_control" to mapOf("type" to "ephemeral"))),
                "messages" to listOf(mapOf("role" to "user", "content" to json.writeValueAsString(question))),
                "output_config" to mapOf("format" to mapOf("type" to "json_schema", "schema" to ANSWER)),
            ),
        )
    }

    /** What this [request] can cost at most: a token has at least one byte. */
    fun highestPrice(request: ByteArray): Long = properties.prices.highestOf(request.size + ADDED_TOKENS, MAX_ANSWER_TOKENS)

    fun send(
        request: ByteArray,
        key: String,
        timeout: Duration,
    ): CallResult {
        val answer = threads.submit(Callable { exchange(request, key) })
        return try {
            answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            CallResult(CallOutcome.FAILED, usage = null)
        } catch (e: ExecutionException) {
            val wasSent = e.cause !is ConnectException && e.cause !is HttpConnectTimeoutException
            CallResult(CallOutcome.FAILED, usage = if (wasSent) null else Usage.NONE)
        } finally {
            answer.cancel(true)
        }
    }

    private fun exchange(
        body: ByteArray,
        key: String,
    ): CallResult {
        val request =
            HttpRequest
                .newBuilder(properties.url.resolve("/v1/messages"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer $key")
                .header("anthropic-version", "2026-10-21")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        return response.body().use {
            val status = response.statusCode()
            when {
                status == HttpStatus.OK.value() -> read(it.readNBytes(MAX_ANSWER_BYTES + 1))
                status in NOT_NOW -> CallResult(CallOutcome.REFUSED, Usage.NONE, retryAfter = retryAfter(response))
                status in CLIENT_ERRORS -> CallResult(CallOutcome.REJECTED, Usage.NONE)
                else -> CallResult(CallOutcome.FAILED, usage = null)
            }
        }
    }

    private fun read(answer: ByteArray): CallResult {
        val isTooLong = answer.size > MAX_ANSWER_BYTES
        val message = if (isTooLong) null else parse(answer)
        if (message == null) {
            // What a text can make the model write is long, or something odd inside of a JSON string. Without JSON, it wasn't the model.
            return CallResult(if (isTooLong) CallOutcome.UNUSABLE else CallOutcome.FAILED, usage = null)
        }
        val feel =
            if (message.path("stop_reason").stringValue("") == "end_turn") {
                val text = message.path("content").filter { it.path("type").stringValue("") == "text" }
                feelIn(text.joinToString("") { it.path("text").stringValue("") })
            } else {
                null
            }
        return CallResult(if (feel == null) CallOutcome.UNUSABLE else CallOutcome.READ, usageIn(message.path("usage")), feel)
    }

    /** Null unless there are two numbers for every axis. Whatever they are, they end up in the range that we asked for. */
    private fun feelIn(answer: String): NoteFeel? {
        val axes = parse(answer.toByteArray()) ?: return null

        fun numbers(
            name: String,
            range: ClosedFloatingPointRange<Double>,
        ) = VibeAxis.entries.mapNotNull { axis ->
            // Empty for a number with hundreds of digits too. The other ways to read it throw an exception then.
            val number = axes.path(axis.name.lowercase()).path(name).doubleValueOpt()
            if (number.isPresent) (number.asDouble.coerceIn(range) / FULL).toFloat() else null
        }

        val values = numbers(VALUE, -FULL..FULL)
        val sureness = numbers(SURE, 0.0..FULL)
        val isWhole = minOf(values.size, sureness.size) == VibeAxis.entries.size
        return if (isWhole) NoteFeel(values.toFloatArray(), sureness.toFloatArray()) else null
    }

    /** Null for something that isn't JSON. The exception would quote it. */
    private fun parse(answer: ByteArray): JsonNode? =
        try {
            json.readTree(answer)
        } catch (_: JacksonException) {
            null
        }

    private fun usageIn(usage: JsonNode): Usage? {
        fun tokens(name: String) = usage.path(name).longValue(0).coerceIn(0, MOST_TOKENS)
        if (!usage.path("input_tokens").isNumber || !usage.path("output_tokens").isNumber) return null
        val fromCache = tokens("cache_read_input_tokens")
        return Usage(tokens("input_tokens"), tokens("cache_creation_input_tokens"), fromCache, tokens("output_tokens"))
    }

    private fun retryAfter(response: HttpResponse<*>): Duration? =
        response
            .headers()
            .firstValue(HttpHeaders.RETRY_AFTER)
            .map { it.toLongOrNull() }
            .orElse(null)
            ?.let { Duration.ofSeconds(it.coerceIn(1, LONGEST_RETRY_AFTER_SECONDS)) }

    override fun close() {
        threads.shutdownNow()
        http.shutdownNow()
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)
        const val LONGEST_TITLE = 200

        /** The answer needs about 300, or 500 when the model puts each number on a line of its own. */
        const val MAX_ANSWER_TOKENS = 600
        const val MAX_ANSWER_BYTES = 64 * 1024

        /** No call has so many. Keeps a nonsense number from making a nonsense price. */
        const val MOST_TOKENS = 1_000_000L

        /** More than what Anthropic adds to a request to explain the form of the answer. It doesn't say how much that is. */
        const val ADDED_TOKENS = 2_000
        const val LONGEST_RETRY_AFTER_SECONDS = 3_600L

        /** 402 is for a missing payment, 404 for an unknown model, and 529 for too much work everywhere. */
        val NOT_NOW = setOf(401, 402, 403, 404, 429, 503, 529)
        val CLIENT_ERRORS = 400..499

        const val VALUE = "value"
        const val SURE = "sure"

        /** The value that means 1. */
        const val FULL = 10.0

        private fun objectOf(properties: Map<String, Any>) =
            mapOf("type" to "object", "properties" to properties, "required" to properties.keys, "additionalProperties" to false)

        /** The form of the answer. The numbers are listed, because Anthropic's schemas have no `minimum` and `maximum`. */
        val ANSWER =
            objectOf(VibeAxis.entries.associate { it.name.lowercase() to mapOf("\$ref" to "#/\$defs/axis") }) +
                ("\$defs" to mapOf("axis" to objectOf(mapOf(VALUE to mapOf("enum" to (-10..10)), SURE to mapOf("enum" to (0..10))))))
    }
}
