package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.vibes.db.Tables.MEDIA_VIBE
import dev.danya.tastebuds.core.vibes.db.tables.records.MediaVibeRecord
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import org.jooq.impl.DSL.any
import org.jooq.impl.DSL.partitionBy
import org.springframework.stereotype.Component
import java.util.UUID

@Component
internal class VibeStore(
    private val database: DSLContext,
) {
    fun find(
        ids: Collection<UUID>,
        version: Int,
    ): List<WorkVibe> =
        database
            .select(MEDIA_VIBE.MEDIA_ID, MEDIA_VIBE.KIND, MEDIA_VIBE.POPULARITY, MEDIA_VIBE.FEEL)
            .from(MEDIA_VIBE)
            .where(MEDIA_VIBE.MEDIA_ID.eq(any(*ids.toTypedArray())))
            .and(MEDIA_VIBE.VERSION.eq(version))
            .fetch(::toVibe)

    /** Reads the table once, however many [feels] there are. */
    fun near(
        feels: List<Feel>,
        atLeast: Double,
        perKind: Int,
        version: Int,
    ): List<WorkVibe> {
        val closeness =
            feels.map { feel ->
                DSL.field(
                    "1 - ({0}::vector <=> {1}::vector)",
                    Double::class.java,
                    MEDIA_VIBE.FEEL,
                    DSL.value(feel.values.toTypedArray()),
                )
            }
        val closest = DSL.greatest(closeness.first(), *closeness.drop(1).toTypedArray())
        // Near one of them is good and near all of them is better, with a little for the better known one.
        val fit = closest.plus(closeness.reduce { all, one -> all.plus(one) }.div(feels.size)).div(2)
        val order = fit.plus(MEDIA_VIBE.POPULARITY.mul(DSL.inline(FAME)))
        val place = DSL.rowNumber().over(partitionBy(MEDIA_VIBE.KIND).orderBy(order.desc(), MEDIA_VIBE.MEDIA_ID)).`as`("place")
        val placed =
            database
                .select(MEDIA_VIBE.MEDIA_ID, MEDIA_VIBE.KIND, MEDIA_VIBE.POPULARITY, MEDIA_VIBE.FEEL, place)
                .from(MEDIA_VIBE)
                .where(MEDIA_VIBE.VERSION.eq(version))
                .and(MEDIA_VIBE.FEEL.isNotNull)
                .and(closest.ge(atLeast))
                .asTable("placed")
        return database.selectFrom(placed).where(placed.field(place)!!.le(perKind)).fetch(::toVibe)
    }

    private fun toVibe(row: Record) =
        WorkVibe(
            row[MEDIA_VIBE.MEDIA_ID.name, UUID::class.java],
            MediaKind.valueOf(row[MEDIA_VIBE.KIND.name, String::class.java]),
            row[MEDIA_VIBE.POPULARITY.name, Int::class.java],
            row[MEDIA_VIBE.FEEL.name, Array<Float>::class.java]?.let { Feel(it.toFloatArray()) },
        )

    fun isAnythingDue(version: Int): Boolean = database.fetchExists(MEDIA_VIBE, MEDIA_VIBE.VERSION.lt(version))

    /**
     * Computes with [compute] up to [most] of the works that have a lower version, and returns how many it has saved. The rows
     * are locked before [compute] reads the works: a change during that waits, and then marks the work as due again. Other
     * workers leave out what is locked.
     */
    fun computeDue(
        version: Int,
        most: Int,
        compute: (Set<UUID>) -> List<WorkVibe>,
    ): Int =
        database.transactionResult { transaction ->
            val database = transaction.dsl()
            val ids =
                database
                    .select(MEDIA_VIBE.MEDIA_ID)
                    .from(MEDIA_VIBE)
                    .where(MEDIA_VIBE.VERSION.lt(version))
                    .limit(most)
                    .forUpdate()
                    .skipLocked()
                    .fetchSet(MEDIA_VIBE.MEDIA_ID)
            val rows =
                compute(ids).map { vibe ->
                    MediaVibeRecord().also {
                        it.mediaId = vibe.mediaId
                        it.version = version
                        it.feel = vibe.feel?.values?.toTypedArray()
                    }
                }
            database.batchUpdate(rows).execute().sum()
        }

    private companion object {
        /** What a point of popularity is worth. A famous work beats an unknown one that is 0.1 closer. */
        const val FAME = 0.001
    }
}
