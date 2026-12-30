package dev.danya.tastebuds.core.takes

import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/** Adds a work that takes can point to, and returns its id. */
internal fun JdbcClient.addMedia(): UUID {
    val id = UUID.randomUUID()
    sql(
        "insert into media (id, kind, title, creators, tags, popularity, search_title, search_titles, search_text) " +
            "values (?, 'BOOK', 'Dune', '{}', '{}', 0, 'dune', '| dune |', '| dune |')",
    ).param(id).update()
    return id
}
