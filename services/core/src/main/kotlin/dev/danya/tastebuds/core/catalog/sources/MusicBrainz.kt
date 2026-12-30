package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import tools.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration

/**
 * Albums, songs and compositions, from https://musicbrainz.org/doc/MusicBrainz_API/Search. Songs come from its works, not
 * from its recordings: a well-known song is one work and hundreds of recordings, and Wikidata lists the ids of works.
 */
internal class MusicBrainz(
    private val client: SourceClient,
    private val address: URI,
    mayStart: () -> Boolean,
) : MediaSource {
    override val name = "musicbrainz"
    override val guard = SourceGuard(parallelRequests = 1, mayStart = mayStart)

    override fun requests(kinds: Set<MediaKind>) = listOf(kinds intersect ALBUMS, kinds intersect WORKS).filter { it.isNotEmpty() }

    override fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<FoundMedia> {
        if (text.words.isEmpty()) return emptyList()
        val last = text.words.last()
        val words = text.words.dropLast(1) + if (text.lastWordMayContinue) "($last OR $last*)" else last
        val query = "(" + words.joinToString(" AND ") + ")"
        return if (kinds == ALBUMS) {
            ask("release-group", "$query AND primarytype:(album OR ep)").requiredList("release-groups").mapNotNull(::toAlbum)
        } else {
            ask("work", query + onlyOf(kinds)).requiredList("works").mapNotNull(::toWork)
        }
    }

    private fun ask(
        entity: String,
        query: String,
    ) = client.get(address.resolve("/ws/2/$entity"), "query" to query, "fmt" to "json", "limit" to "100")

    private fun onlyOf(kinds: Set<MediaKind>) =
        when {
            MediaKind.MUSIC_WORK !in kinds -> " AND type:song"
            MediaKind.MUSIC_TRACK !in kinds -> " NOT type:song"
            else -> ""
        }

    private fun toAlbum(album: JsonNode): FoundMedia? {
        val id = album.text("id")
        val title = album.text("title")
        if (id == null || title == null) return null
        return FoundMedia(
            kind = MediaKind.MUSIC_ALBUM,
            title = title,
            year = album.text("first-release-date")?.take(YEAR_DIGITS)?.toIntOrNull(),
            creators = album.path("artist-credit").mapNotNull { it.text("name") },
            popularity = popularity(album.int("count") ?: 0, FAMOUS),
            ids = setOf(ExternalId(ExternalIdType.MUSICBRAINZ_RELEASE_GROUP, id)),
            tags = agreedTags(album.path("tags")),
            coverUrl = albumCover(id),
        )
    }

    /** People vote on tags, and a tag that they reject keeps a count of zero or less. */
    private fun agreedTags(tags: JsonNode) =
        tags
            .filter { (it.int("count") ?: 0) > 0 }
            .sortedByDescending { it.int("count") }
            .mapNotNull { it.text("name") }

    private fun toWork(work: JsonNode): FoundMedia? {
        val id = work.text("id")
        val title = work.text("title")
        if (id == null || title == null) return null
        val relations = work.path("relations")
        return FoundMedia(
            kind = if (work.text("type") == "Song") MediaKind.MUSIC_TRACK else MediaKind.MUSIC_WORK,
            title = title,
            year = null,
            creators =
                AUTHOR_RELATIONS
                    .flatMap { type -> relations.filter { it.text("type") == type }.mapNotNull { it.path("artist").text("name") } }
                    .distinct(),
            popularity = popularity(relations.count { it.text("type") == "performance" }, FAMOUS),
            ids = setOf(ExternalId(ExternalIdType.MUSICBRAINZ_WORK, id)),
            otherTitles = work.path("aliases").mapNotNull { it.text("name") },
        )
    }

    private companion object {
        val ALBUMS = setOf(MediaKind.MUSIC_ALBUM)
        val WORKS = setOf(MediaKind.MUSIC_TRACK, MediaKind.MUSIC_WORK)
        val AUTHOR_RELATIONS = listOf("composer", "writer", "lyricist")
        const val YEAR_DIGITS = 4

        /** Releases of an album, or recorded performances of a song or composition. */
        const val FAMOUS = 2_000
    }
}

/** The Cover Art Archive has covers under the ids of MusicBrainz. Whether it has this one shows only when a client loads it. */
internal fun albumCover(releaseGroupId: String) = "https://coverartarchive.org/release-group/$releaseGroupId/front-250"

/**
 * MusicBrainz allows one request per second for the whole deployment, so all instances share this one turn in Redis.
 * Without Redis nobody gets a turn: a search can do without MusicBrainz, and their limit is not ours to break.
 */
internal class MusicBrainzTurn(
    private val redis: StringRedisTemplate,
) : () -> Boolean {
    override fun invoke(): Boolean =
        try {
            redis.opsForValue().setIfAbsent(KEY, "", INTERVAL) == true
        } catch (_: DataAccessException) {
            false
        }

    private companion object {
        const val KEY = "catalog:musicbrainz:turn"

        /** A little over a second, because the requests don't all take the same time to get there. */
        val INTERVAL: Duration = Duration.ofMillis(1_100)
    }
}
