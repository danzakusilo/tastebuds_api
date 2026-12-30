package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.searchForm
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/** Adds a work that takes can point to, and returns its id. */
internal fun JdbcClient.addMedia(
    title: String = "Dune",
    kind: MediaKind = MediaKind.BOOK,
    tags: List<String> = emptyList(),
    creators: List<String> = emptyList(),
    popularity: Int = 0,
): UUID {
    val id = UUID.randomUUID()
    val form = searchForm(title)
    sql(
        "insert into media (id, kind, title, creators, tags, popularity, search_title, search_titles, search_text) " +
            "values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
    ).params(id, kind.name, title, creators.toTypedArray(), tags.toTypedArray(), popularity, form, "| $form |", "| $form |")
        .update()
    return id
}
