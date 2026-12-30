package dev.danya.tastebuds.core.takes

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("tastebuds.takes")
data class TakesProperties(
    /** How many takes a session can have. Requests at the same moment can exceed it a little. */
    val maxPerSession: Int,
) {
    init {
        require(maxPerSession >= 1) { "tastebuds.takes.max-per-session must be at least 1" }
    }
}
