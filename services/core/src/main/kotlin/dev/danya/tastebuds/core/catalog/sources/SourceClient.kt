package dev.danya.tastebuds.core.catalog.sources

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.zip.GZIPInputStream

/** A source gave no usable answer. The [message] goes into the wide event, so it must not hold anything that was searched for. */
internal open class SourceFailure(
    override val message: String,
) : IOException(message)

/** The source said no and asks us to wait for [retryAfter]. */
internal class SourceRefusal(
    val retryAfter: Duration,
) : SourceFailure("refused the request")

/**
 * Sends requests to the sources and reads their JSON. It uses the JDK's client directly because addresses contain what
 * people search for: Spring's clients put the address into trace spans, this one leaves no trace. Interrupting the
 * calling thread ends the request.
 */
internal class SourceClient(
    private val userAgent: String,
) : AutoCloseable {
    private val http =
        HttpClient
            .newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    private val json = JsonMapper.builder().build()

    fun get(
        address: URI,
        vararg parameters: Pair<String, String>,
    ): JsonNode {
        val query = parameters.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, Charsets.UTF_8) }
        return send(HttpRequest.newBuilder(URI.create("$address?$query")))
    }

    fun post(
        address: URI,
        body: Map<String, Any>,
    ): JsonNode =
        send(
            HttpRequest
                .newBuilder(address)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))),
        )

    private fun send(request: HttpRequest.Builder): JsonNode {
        request
            .header(HttpHeaders.USER_AGENT, userAgent)
            .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT_ENCODING, "gzip")
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream())
        return response.body().use { body ->
            requireSuccess(response)
            val zipped = response.headers().firstValue(HttpHeaders.CONTENT_ENCODING).orElse("") == "gzip"
            val content = (if (zipped) GZIPInputStream(body) else body).readNBytes(MAX_ANSWER_BYTES + 1)
            if (content.size > MAX_ANSWER_BYTES) throw SourceFailure("sent more than $MAX_ANSWER_BYTES bytes")
            json.readTree(content)
        }
    }

    private fun requireSuccess(response: HttpResponse<*>) {
        when (response.statusCode()) {
            HttpStatus.OK.value() -> Unit
            HttpStatus.TOO_MANY_REQUESTS.value(), HttpStatus.SERVICE_UNAVAILABLE.value() -> throw SourceRefusal(retryAfter(response))
            else -> throw SourceFailure("answered with status ${response.statusCode()}")
        }
    }

    private fun retryAfter(response: HttpResponse<*>): Duration =
        response
            .headers()
            .firstValue(HttpHeaders.RETRY_AFTER)
            .map { it.toLongOrNull() }
            .orElse(null)
            ?.let { Duration.ofSeconds(it.coerceIn(1, MAX_RETRY_AFTER_SECONDS)) }
            ?: DEFAULT_RETRY_AFTER

    override fun close() = http.close()

    private companion object {
        const val MAX_ANSWER_BYTES = 8 * 1024 * 1024
        const val MAX_RETRY_AFTER_SECONDS = 3_600L
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)
        val DEFAULT_RETRY_AFTER: Duration = Duration.ofSeconds(5)
    }
}

/** The text at [name], or null when it is missing, blank or something else. */
internal fun JsonNode.text(name: String): String? = path(name).stringValue(null)?.takeIf { it.isNotBlank() }

internal fun JsonNode.int(name: String): Int? = path(name).takeIf { it.isInt }?.intValue()

internal fun JsonNode.texts(name: String): List<String> = path(name).mapNotNull { it.stringValue(null) }.filter { it.isNotBlank() }

/** The list at [name]. An answer without it isn't one, however well formed it is. */
internal fun JsonNode.requiredList(name: String): JsonNode = path(name).takeIf { it.isArray } ?: throw SourceFailure("sent no list '$name'")
