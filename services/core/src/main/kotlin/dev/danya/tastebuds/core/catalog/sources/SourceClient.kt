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

/** The source doesn't accept what we search for. Other searches still work, so this is no reason to pause. */
internal class QueryRefusal(
    val status: Int,
) : SourceFailure("answered with status $status")

/** The source doesn't let us in at all: it needs a key, and ours is missing or wrong. */
internal class KeyRefusal(
    status: Int,
) : SourceFailure("answered with status $status")

/** The JDK's client quotes a header that it can't send in the message of its exception, so a key has to pass this first. */
internal fun isSendable(key: String) = key.all { it in '!'..'~' }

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

    /** Accepts an answer of up to [maxBytes]. */
    fun get(
        address: URI,
        vararg parameters: Pair<String, String>,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = MAX_ANSWER_BYTES,
    ): JsonNode {
        val query = if (parameters.isEmpty()) "" else "?" + encoded(*parameters)
        return send(HttpRequest.newBuilder(URI.create("$address$query")), maxBytes, headers)
    }

    fun post(
        address: URI,
        body: Map<String, Any>,
    ): JsonNode = post(address, json.writeValueAsString(body), MediaType.APPLICATION_JSON)

    fun postForm(
        address: URI,
        vararg fields: Pair<String, String>,
    ): JsonNode = post(address, encoded(*fields), MediaType.APPLICATION_FORM_URLENCODED)

    fun postText(
        address: URI,
        text: String,
        headers: Map<String, String>,
    ): JsonNode = post(address, text, MediaType.TEXT_PLAIN, headers)

    private fun post(
        address: URI,
        body: String,
        type: MediaType,
        headers: Map<String, String> = emptyMap(),
    ): JsonNode =
        send(
            HttpRequest
                .newBuilder(address)
                .header(HttpHeaders.CONTENT_TYPE, type.toString())
                .POST(HttpRequest.BodyPublishers.ofString(body)),
            MAX_ANSWER_BYTES,
            headers,
        )

    private fun encoded(vararg fields: Pair<String, String>) =
        fields.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, Charsets.UTF_8) }

    private fun send(
        request: HttpRequest.Builder,
        maxBytes: Int,
        headers: Map<String, String>,
    ): JsonNode {
        headers.forEach(request::header)
        request
            .header(HttpHeaders.USER_AGENT, userAgent)
            .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT_ENCODING, "gzip")
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream())
        return response.body().use { body ->
            requireSuccess(response)
            val zipped = response.headers().firstValue(HttpHeaders.CONTENT_ENCODING).orElse("") == "gzip"
            val content = (if (zipped) GZIPInputStream(body) else body).readNBytes(maxBytes + 1)
            if (content.size > maxBytes) throw SourceFailure("sent more than $maxBytes bytes")
            json.readTree(content)
        }
    }

    private fun requireSuccess(response: HttpResponse<*>) {
        val status = response.statusCode()
        if (status == HttpStatus.OK.value()) return
        throw when (status) {
            HttpStatus.TOO_MANY_REQUESTS.value(), HttpStatus.SERVICE_UNAVAILABLE.value() -> SourceRefusal(retryAfter(response))
            HttpStatus.UNAUTHORIZED.value(), HttpStatus.FORBIDDEN.value() -> KeyRefusal(status)
            in ABOUT_THE_QUERY -> QueryRefusal(status)
            else -> SourceFailure("answered with status $status")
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
        const val MAX_ANSWER_BYTES = 2 * 1024 * 1024

        /** The client errors, except those that would meet every request. */
        val ABOUT_THE_QUERY =
            (HttpStatus.BAD_REQUEST.value()..<HttpStatus.INTERNAL_SERVER_ERROR.value()) - HttpStatus.REQUEST_TIMEOUT.value()
        const val MAX_RETRY_AFTER_SECONDS = 86_400L
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(1)
        val DEFAULT_RETRY_AFTER: Duration = Duration.ofSeconds(5)
    }
}

/** The text at [name], or null when it is missing, blank or something else. */
internal fun JsonNode.text(name: String): String? = path(name).stringValue(null)?.takeIf { it.isNotBlank() }

internal fun JsonNode.int(name: String): Int? = path(name).takeIf { it.isInt }?.intValue()

internal fun JsonNode.texts(name: String): List<String> = path(name).mapNotNull { it.stringValue(null) }.filter { it.isNotBlank() }

/** The list at [name]. An answer without it isn't one, however well formed it is. */
internal fun JsonNode.requiredList(name: String): JsonNode = path(name).takeIf { it.isArray } ?: throw SourceFailure("sent no list '$name'")
