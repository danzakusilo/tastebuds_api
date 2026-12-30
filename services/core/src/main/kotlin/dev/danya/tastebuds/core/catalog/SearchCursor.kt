package dev.danya.tastebuds.core.catalog

import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID

/** The place of an item in a list of results: best score first, and by id where the scores are equal. */
internal data class SearchPosition(
    val score: Int,
    val id: UUID,
)

/**
 * Where the next page starts, for the client to send back unchanged. It holds the hash of its search, so that it can't be
 * used with another one. It isn't signed: a made-up cursor can only start the same public list somewhere else.
 */
internal object SearchCursor {
    private const val BYTES = 2 * Long.SIZE_BYTES + Int.SIZE_BYTES + 2 * Long.SIZE_BYTES

    fun encode(
        search: UUID,
        last: SearchPosition,
    ): String {
        val bytes =
            ByteBuffer
                .allocate(BYTES)
                .putUuid(search)
                .putInt(last.score)
                .putUuid(last.id)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.array())
    }

    /** Null when [cursor] isn't one of ours or belongs to another search. */
    fun decode(
        cursor: String,
        search: UUID,
    ): SearchPosition? {
        val bytes =
            try {
                ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor))
            } catch (_: IllegalArgumentException) {
                return null
            }
        val isOurs = bytes.remaining() == BYTES && bytes.getUuid() == search
        return if (isOurs) SearchPosition(bytes.getInt(), bytes.getUuid()) else null
    }

    private fun ByteBuffer.putUuid(id: UUID) = putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)

    private fun ByteBuffer.getUuid() = UUID(getLong(), getLong())
}
