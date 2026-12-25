package dev.danya.tastebuds.core.platform.security

import dev.danya.tastebuds.core.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.options
import kotlin.test.assertEquals

@SpringBootTest(properties = ["tastebuds.cors.allowed-origins=https://app.example"])
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
class CorsIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
) {
    /** The request headers that a browser on the allowed origin may send, of those it asks for. */
    private fun allowedOf(requested: String): Set<String> =
        mockMvc
            .options("/v1/meta") {
                header(HttpHeaders.ORIGIN, "https://app.example")
                header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, requested)
            }.andReturn()
            .response
            .getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS)
            .orEmpty()
            .split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    @Test
    fun `a browser may send the trace headers together with the session token`() {
        assertEquals(
            setOf("authorization", "traceparent", "tracestate"),
            allowedOf("authorization, traceparent, tracestate"),
        )
    }

    @Test
    fun `a browser may not send a header that is not on the list`() {
        assertEquals(setOf("traceparent"), allowedOf("traceparent, x-forwarded-for"))
    }
}
