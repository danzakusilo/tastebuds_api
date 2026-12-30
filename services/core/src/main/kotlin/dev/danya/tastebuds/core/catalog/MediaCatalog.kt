package dev.danya.tastebuds.core.catalog

import java.util.UUID

/** What other modules can ask about the media that we know. */
fun interface MediaCatalog {
    fun contains(id: UUID): Boolean
}
