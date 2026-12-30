package dev.danya.tastebuds.core

import dev.danya.tastebuds.core.platform.security.AnonSessionTestKeys
import dev.danya.tastebuds.core.takes.addMedia
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.web.server.context.WebServerInitializedEvent
import org.springframework.context.annotation.Import
import org.springframework.context.event.EventListener
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.web.servlet.DispatcherServlet
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.function.support.RouterFunctionMapping
import org.springframework.web.servlet.handler.AbstractUrlHandlerMapping
import org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * Asks Spring for every endpoint of the running service and tries each one over HTTP: without a session, and with an expired
 * and a forged one. A new endpoint fails until [access] says who may use it.
 *
 * Only what is [Access.OwnerOnly] is tried with a stranger's session too. An id in the path, or a path under `/v1/me`, forces
 * an endpoint to be that. One that takes the id of somebody's thing from the body or the query has to be noticed in review.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, RecordedSpans::class, EndpointAccessTest.StartedServers::class)
@ExtendWith(OutputCaptureExtension::class)
class EndpointAccessTest(
    @Autowired private val started: StartedServers,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val spans: RecordedSpans,
) {
    private sealed interface Access {
        /** With or without a session. */
        data object Everyone : Access {
            override fun toString() = "everyone"
        }

        /** Every session. [because] says why the answer has nothing that belongs to somebody else. */
        class AnySession(
            private val because: String,
        ) : Access {
            override fun toString() = "every session because $because"
        }

        /** Nobody, until there are accounts. */
        data object Nobody : Access

        /** Only the session that the [thing] belongs to. Its id goes into the path, and into the [body] if that needs it. */
        class OwnerOnly(
            val thing: Thing,
            val body: (id: UUID) -> String? = { null },
        ) : Access
    }

    /** Something that belongs to the session that made it. */
    private class Thing(
        /** Where its owner reads it. */
        val address: (id: UUID) -> String,
        /** Makes one for this session and returns its id. */
        val create: (session: String) -> UUID,
        /** An id for which nobody has made one. */
        val missing: () -> UUID,
    )

    private val take =
        Thing(
            address = { "/v1/me/takes/$it" },
            create = { session -> jdbc.addMedia().also { api.succeed("PUT", "/v1/me/takes/$it", session, """{"text": "mine"}""") } },
            missing = { jdbc.addMedia() },
        )

    private val match =
        Thing(
            address = { "/v1/matches/$it" },
            create = { session ->
                val answer = api.succeed("POST", "/v1/matches/quick", session, """{"mediaIds": ["${take.create(session)}"]}""")
                UUID.fromString(
                    JsonMapper
                        .shared()
                        .readTree(answer.body)
                        .path("id")
                        .asString(),
                )
            },
            missing = UUID::randomUUID,
        )

    private val access =
        mapOf(
            "GET /v1/meta" to Access.Everyone,
            "POST /v1/sessions/anonymous" to Access.Everyone,
            "GET /v1/media/search" to Access.AnySession(because = "it finds works, which are the same for everyone"),
            "GET /v1/me/takes/{mediaId}" to Access.OwnerOnly(take),
            "PUT /v1/me/takes/{mediaId}" to Access.OwnerOnly(take) { """{"text": "theirs"}""" },
            "DELETE /v1/me/takes/{mediaId}" to Access.OwnerOnly(take),
            "POST /v1/matches/quick" to Access.OwnerOnly(take) { """{"mediaIds": ["$it"]}""" },
            "GET /v1/matches/{id}" to Access.OwnerOnly(match),
            // Spring Boot adds the rest: its error page, static files (we have none) and the endpoints for operators.
            "ANY /error" to Access.Nobody,
            "ANY /**" to Access.Nobody,
            "ANY /webjars/**" to Access.Nobody,
            "management: GET /actuator" to Access.Nobody,
            "management: GET /actuator/health" to Access.Everyone,
            "management: GET /actuator/health/**" to Access.Everyone,
            "management: GET /actuator/info" to Access.Everyone,
            "management: ANY /error" to Access.Nobody,
            "management: ANY /**" to Access.Nobody,
            "management: ANY /webjars/**" to Access.Nobody,
        )

    @TestFactory
    fun `an endpoint is open only to those who may use it`(output: CapturedOutput): List<DynamicTest> =
        endpoints().map { endpoint ->
            dynamicTest("$endpoint") {
                val whoMay = assertNotNull(access["$endpoint"], "Say in `access` of EndpointAccessTest who may use $endpoint")
                if (whoMay is Access.OwnerOnly) checkOwnerOnly(endpoint, whoMay, output) else check(endpoint, whoMay)
            }
        }

    @Test
    fun `the list has no endpoint that is gone`() {
        assertEquals(emptySet(), access.keys - endpoints().map { "$it" }.toSet())
    }

    private fun check(
        endpoint: Endpoint,
        whoMay: Access,
    ) {
        assertFalse(
            '{' in endpoint.path,
            "$endpoint has an id in its path. If that names something of a session, make the endpoint OwnerOnly, with a Thing that " +
                "a stranger can try to reach. If it names something that belongs to nobody, like a work, let this test ask for one " +
                "that exists, and say in AnySession why everyone may see it.",
        )
        assertFalse(
            whoMay != Access.Nobody && "${endpoint.path}/".startsWith("/v1/me/"),
            "$endpoint is open to $whoMay. But what is under /v1/me belongs to one session: make it OwnerOnly.",
        )
        val session = newSession()
        endpoint.assertRefusesInvalidSessions(session)
        if (whoMay == Access.Everyone) {
            endpoint.assertLetsIn("someone without a session", session = null)
        } else {
            endpoint.assertRefusesNoSession()
        }
        if (whoMay == Access.Nobody) {
            assertEquals(403, endpoint.ask(session).status, "$endpoint with a session")
        } else {
            endpoint.assertLetsIn("a session", session)
        }
    }

    private fun checkOwnerOnly(
        endpoint: Endpoint,
        whoMay: Access.OwnerOnly,
        output: CapturedOutput,
    ) {
        val missing = whoMay.thing.missing()
        // Before the owner has anything. An endpoint that takes no id gets the same request both times, so asked later it
        // would answer the same even if it gave away what belongs to the owner.
        val nothing = endpoint.ask(newSession(), missing, whoMay.body(missing))
        val owner = newSession()
        val id = whoMay.thing.create(owner)

        fun readByOwner() = api.succeed("GET", whoMay.thing.address(id), owner).body
        val before = readByOwner()
        val body = whoMay.body(id)

        endpoint.assertRefusesNoSession(id, body)
        endpoint.assertRefusesInvalidSessions(owner, id, body)
        val answer = endpoint.ask(newSession(), id, body)

        val asIfNothing = "$endpoint must answer a stranger as if there was nothing"
        assertEquals(nothing.status to nothing.body.replace("$missing", "$id"), answer.status to answer.body, asIfNothing)
        assertEquals(nothing.headers, answer.headers, asIfNothing)
        assertEquals(before, readByOwner(), "$endpoint lets others change what belongs to its owner")
        // Otherwise the refusals could have another reason than the session.
        assertContains(200..299, endpoint.ask(owner, id, body).status, "$endpoint for the owner")
        // Ids tell what somebody likes.
        spans.waitUntilQuiet()
        val telemetry = "$spans ${output.all}"
        assertContains(telemetry, endpoint.path)
        listOf(id, missing).forEach { assertFalse("$it" in telemetry, "$endpoint leaves the id $it in a span, an event or the log") }
    }

    @Test
    fun `a request that Spring refuses still gets the page for errors`() {
        val answer = api.send("GET", "/v1//meta", session = null)

        assertEquals(400, answer.status)
        assertContains(answer.body, "\"status\":400")
    }

    private fun Endpoint.assertRefusesNoSession(
        id: UUID? = null,
        body: String? = null,
    ) = ask(session = null, id, body).assertUnauthorized("Bearer", "$this without a session")

    private fun Endpoint.assertRefusesInvalidSessions(
        session: String,
        id: UUID? = null,
        body: String? = null,
    ) {
        val expired = AnonSessionTestKeys.tokens(KEY, secret, Duration.ofHours(1), Instant.now().minus(Duration.ofHours(2))).issue()
        val forged = session.substringBeforeLast('.') + "." + newSession().substringAfterLast('.')
        ask(expired.token, id, body).assertUnauthorized(INVALID, "$this with an expired session")
        ask(forged, id, body).assertUnauthorized(INVALID, "$this with a forged session")
    }

    private fun Answer.assertUnauthorized(
        challenge: String,
        what: String,
    ) = assertEquals(401 to listOf(challenge), status to headers[HttpHeaders.WWW_AUTHENTICATE.lowercase()], what)

    /** Whatever the endpoint itself says to this request, for example that a parameter is missing. */
    private fun Endpoint.assertLetsIn(
        who: String,
        session: String?,
    ) = assertFalse(ask(session).status in listOf(401, 403), "$this must let $who in")

    private fun newSession(): String = AnonSessionTestKeys.tokens(KEY, secret).issue().token

    /** The API and the actuator run on two ports, each with an application context of its own. */
    @TestConfiguration(proxyBeanMethods = false)
    class StartedServers {
        val events = mutableListOf<WebServerInitializedEvent>()

        @EventListener
        fun remember(event: WebServerInitializedEvent) {
            events += event
        }
    }

    private val servers = started.events.map(::Server)
    private val api get() = servers.single { it.prefix.isEmpty() }

    private fun endpoints(): List<Endpoint> = servers.flatMap { it.endpoints() }.distinctBy { "$it" }

    private class Server(
        started: WebServerInitializedEvent,
    ) {
        private val context = started.applicationContext
        private val port = started.webServer.port
        val prefix = context.serverNamespace?.let { "$it: " }.orEmpty()

        // The bean of this name only asks the others.
        fun endpoints(): List<Endpoint> =
            (context.getBeansOfType(HandlerMapping::class.java) - DispatcherServlet.HANDLER_MAPPING_BEAN_NAME)
                .flatMap { (name, mapping) -> endpointsOf(name, mapping) }

        private fun endpointsOf(
            name: String,
            mapping: HandlerMapping,
        ): List<Endpoint> =
            when (mapping) {
                is RequestMappingInfoHandlerMapping ->
                    mapping.handlerMethods.keys.flatMap { info ->
                        val methods =
                            info.methodsCondition.methods
                                .map { it.name }
                                .ifEmpty { listOf(ANY) }
                        info.patternValues.flatMap { path -> methods.map { Endpoint(this, it, path) } }
                    }
                is AbstractUrlHandlerMapping -> mapping.handlerMap.keys.map { Endpoint(this, ANY, it) }
                is RouterFunctionMapping -> listOfNotNull(mapping.routerFunction).map { Endpoint(this, ANY, "$it") }
                else -> error("EndpointAccessTest can't read the endpoints of $name (${mapping.javaClass.name})")
            }

        fun send(
            method: String,
            path: String,
            session: String?,
            body: String? = null,
        ): Answer {
            val request =
                HttpRequest
                    .newBuilder(URI("http://localhost:$port$path"))
                    .method(method, HttpRequest.BodyPublishers.ofString(body.orEmpty()))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            session?.let { request.header(HttpHeaders.AUTHORIZATION, "Bearer $it") }
            val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
            val headers = response.headers().map().mapKeys { (name) -> name.lowercase() }
            return Answer(response.statusCode(), headers - "date", response.body())
        }

        fun succeed(
            method: String,
            path: String,
            session: String?,
            body: String? = null,
        ): Answer = send(method, path, session, body).also { assertContains(200..299, it.status, "$method $path by the owner: ${it.body}") }
    }

    private class Endpoint(
        private val server: Server,
        private val method: String,
        val path: String,
    ) {
        fun ask(
            session: String?,
            id: UUID? = null,
            body: String? = null,
        ): Answer {
            // Under /v1, so that a rule that opens more than its endpoint is noticed.
            val unknown = if (path == "/**") "v1/anything" else "anything"
            val address = path.replace(VARIABLE, "$id").replace("**", unknown)
            return server.send(if (method == ANY) "GET" else method, address, session, body)
        }

        override fun toString() = "${server.prefix}$method $path"
    }

    private class Answer(
        val status: Int,
        val headers: Map<String, List<String>>,
        val body: String,
    )

    private companion object {
        const val ANY = "ANY"
        const val KEY = "it"
        const val INVALID = "Bearer error=\"invalid_token\""
        val VARIABLE = Regex("\\{[^/]+}")
        val http: HttpClient = HttpClient.newHttpClient()
        val secret = AnonSessionTestKeys.randomSecret()

        @JvmStatic
        @DynamicPropertySource
        fun keys(registry: DynamicPropertyRegistry) {
            registry.add("tastebuds.anon-session.signing-keys[0].id") { KEY }
            registry.add("tastebuds.anon-session.signing-keys[0].secret") { AnonSessionTestKeys.base64(secret) }
        }
    }
}
