package dev.danya.tastebuds.core.vibes

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Stands in for the API of Anthropic. */
internal class FakeModel : AutoCloseable {
    class Request(
        val headers: Map<String, String>,
        val body: JsonNode,
        /** What we ask about: the work and the note. */
        val question: JsonNode,
    )

    class Answer(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private val json = JsonMapper.builder().build()
    private val threads = Executors.newVirtualThreadPerTaskExecutor()
    val requests = CopyOnWriteArrayList<Request>()

    /** Gives the answer to a note. */
    @Volatile
    var answer: (String) -> Answer = { reading() }

    private val server =
        HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            executor = threads
            createContext("/") { it.use(::handle) }
            start()
        }

    val url: URI = URI.create("http://localhost:${server.address.port}")

    private fun handle(exchange: HttpExchange) {
        val body = json.readTree(exchange.requestBody.readBytes())
        val message = body.path("messages").single()
        val question = json.readTree(message.path("content").stringValue())
        requests += Request(exchange.requestHeaders.map { (name, values) -> name.lowercase() to values.single() }.toMap(), body, question)
        val answer = answer(question.path("note").stringValue())
        answer.headers.forEach(exchange.responseHeaders::add)
        exchange.sendResponseHeaders(answer.status, 0)
        exchange.responseBody.use { it.write(answer.body.toByteArray()) }
    }

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }

    companion object {
        private val json = JsonMapper.builder().build()

        /** A whole answer that is sure of the values of [axes] and says nothing about the others. */
        fun reading(vararg axes: Pair<VibeAxis, Int>): Answer {
            val values = axes.toMap()
            val feel =
                VibeAxis.entries.associate {
                    it.name.lowercase() to
                        mapOf("value" to (values[it] ?: 0), "sure" to (if (it in values) 10 else 0))
                }
            return message(json.writeValueAsString(feel))
        }

        fun message(
            text: String,
            stopReason: String = "end_turn",
        ) = Answer(
            200,
            json.writeValueAsString(
                mapOf(
                    "type" to "message",
                    "content" to listOf(mapOf("type" to "text", "text" to text)),
                    "stop_reason" to stopReason,
                    "usage" to
                        mapOf(
                            "input_tokens" to 100,
                            "cache_creation_input_tokens" to 0,
                            "cache_read_input_tokens" to 2_000,
                            "output_tokens" to 300,
                        ),
                ),
            ),
        )
    }
}
