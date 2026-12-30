package dev.danya.tastebuds.core.catalog.sources

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** The four media sources on one local server. Each finds nothing until a test says what it answers. */
class FakeMediaSources : AutoCloseable {
    /** A request that a source got, with its address and body in readable form. */
    data class Received(
        val source: String,
        val text: String,
        val userAgent: String?,
    )

    class Answer(
        val body: String,
        val status: Int = 200,
        val delay: Duration = Duration.ZERO,
        val headers: Map<String, String> = emptyMap(),
    )

    private val nothing =
        mapOf(
            "wikidata" to """{"batchcomplete": true}""",
            "anilist" to """{"data": {"Page": {"media": []}}}""",
            "openlibrary" to """{"docs": []}""",
            "musicbrainz" to """{"release-groups": [], "works": []}""",
        )

    @Volatile
    private var answers: Map<String, (String) -> Answer> = emptyMap()
    val received = CopyOnWriteArrayList<Received>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newVirtualThreadPerTaskExecutor()
            createContext("/", ::handle)
            start()
        }
    private val root = "http://${server.address.hostString}:${server.address.port}"

    val wikidata: URI = URI("$root/wikidata")
    val aniList: URI = URI("$root/anilist")
    val openLibrary: URI = URI(root)
    val musicBrainz: URI = URI(root)

    /** Lets [source] answer from now on. [answer] gets the readable address and body of the request. */
    fun answer(
        source: String,
        answer: (String) -> Answer,
    ) {
        answers = answers + (source to answer)
    }

    fun answer(
        source: String,
        body: String,
    ) = answer(source) { Answer(body) }

    fun reset() {
        answers = emptyMap()
        received.clear()
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val source =
            when {
                path.startsWith("/ws/2/") -> "musicbrainz"
                path == "/search.json" -> "openlibrary"
                else -> path.removePrefix("/")
            }
        val address = path + "?" + URLDecoder.decode(exchange.requestURI.rawQuery.orEmpty(), Charsets.UTF_8)
        val text = address + "\n" + exchange.requestBody.readBytes().decodeToString()
        received += Received(source, text, exchange.requestHeaders.getFirst("User-Agent"))
        val answer = answers[source]?.invoke(text) ?: Answer(nothing.getValue(source))
        Thread.sleep(answer.delay)
        val body = answer.body.toByteArray()
        answer.headers.forEach(exchange.responseHeaders::add)
        exchange.use {
            it.sendResponseHeaders(answer.status, body.size.toLong())
            it.responseBody.write(body)
        }
    }

    override fun close() = server.stop(0)

    companion object {
        /** An answer that was recorded on 2026-12-30 and cut down to the parts we read. */
        fun recorded(name: String): String =
            checkNotNull(FakeMediaSources::class.java.getResource("/catalog/$name.json")) { "no recording $name" }.readText()

        /** Wikidata needs up to three requests for a search. */
        fun recordedWikidata(request: String): Answer =
            Answer(
                when {
                    "action=query" in request -> recorded("wikidata-matches")
                    "claims" in request -> recorded("wikidata-details")
                    else -> recorded("wikidata-names")
                },
            )

        fun anime(
            id: Int,
            title: String,
            popularity: Int = 0,
        ): String = """{"id": $id, "title": {"english": "$title"}, "popularity": $popularity}"""

        fun aniListPage(vararg anime: String): String = """{"data": {"Page": {"media": [${anime.joinToString()}]}}}"""
    }
}
