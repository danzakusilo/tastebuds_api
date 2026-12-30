package dev.danya.tastebuds.core.platform

import dev.danya.tastebuds.core.platform.ratelimit.IpClientKeyResolver
import dev.danya.tastebuds.core.platform.ratelimit.Ipv6NetworkKeyResolver
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component

/**
 * An address or a network that a limit counts by, for as many [clients] as can be behind it. The [key] identifies people, so
 * it never goes into a log, a wide event or a response.
 */
class ClientAddress(
    val key: String,
    val clients: Int,
)

/** Tells limits outside `platform.ratelimit` how to count a request: by its address, and for IPv6 by the network around it too. */
@Component
class ClientAddresses(
    properties: TastebudsProperties,
) {
    private val resolvers = listOf(IpClientKeyResolver(), Ipv6NetworkKeyResolver(properties.web.clientsPerIpv6Network))

    fun of(request: HttpServletRequest): List<ClientAddress> =
        resolvers.mapNotNull { it.resolve(request) }.map { ClientAddress(it.value, it.clients) }
}
