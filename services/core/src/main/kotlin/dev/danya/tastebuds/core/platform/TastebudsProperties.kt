package dev.danya.tastebuds.core.platform

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize

@ConfigurationProperties("tastebuds")
data class TastebudsProperties(
    /** Which part of the modular monolith this process runs. See [Role]. */
    val role: Role = Role.ALL,
    val cors: Cors = Cors(),
    val web: Web = Web(),
) {
    data class Cors(
        /** Exact origins allowed to call the API from a browser. Empty means no cross-origin access. */
        val allowedOrigins: List<String> = emptyList(),
    )

    data class Web(
        /** Upper bound for any request body; larger requests get 413. */
        val maxRequestBodySize: DataSize = DataSize.ofMegabytes(1),
        /** An IPv6 network of the size /48 gets every limit of one client address this many times. */
        val clientsPerIpv6Network: Int = 4,
    ) {
        init {
            require(clientsPerIpv6Network in 1..MOST_CLIENTS) {
                "tastebuds.web.clients-per-ipv6-network must be between 1 and $MOST_CLIENTS"
            }
        }

        private companion object {
            /** That many networks of the size /64 are in one /48. */
            const val MOST_CLIENTS = 65_536
        }
    }
}
