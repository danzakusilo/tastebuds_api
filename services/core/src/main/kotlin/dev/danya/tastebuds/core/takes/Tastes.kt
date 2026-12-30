package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.takes.db.Tables.TAKE
import org.jooq.CommonTableExpression
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record2
import org.jooq.Select
import org.jooq.SortField
import org.jooq.impl.DSL
import org.jooq.impl.DSL.any
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.name
import org.jooq.impl.DSL.partitionBy
import org.jooq.impl.DSL.sqrt
import org.jooq.impl.DSL.sum
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.UUID

/** A work that is loved by people who love a favourite too. */
class AlsoLoved(
    val mediaId: UUID,
    /** How much these people say for it, from 0 to 1. Little when they are few, or share only what everybody loves. */
    val strength: Double,
    /** At least so many of these people love it: 3, 5, 10, 20, 50 and so on. */
    val people: Int,
)

/** A take, for somebody who may know whose it is. Not a data class, because its toString would show the text. */
class OwnTake(
    val id: UUID,
    val mediaId: UUID,
    val text: String?,
)

/** What other modules can ask about the takes. What it says about other people never says who they are. */
@Component
class Tastes(
    private val database: DSLContext,
) {
    /** The takes of [owner] on those of [mediaIds] that they have one on. */
    fun takesOf(
        owner: AnonSessionPrincipal,
        mediaIds: Collection<UUID>,
    ): List<OwnTake> =
        database
            .select(TAKE.ID, TAKE.MEDIA_ID, TAKE.TEXT)
            .from(TAKE)
            .where(isOf(owner, mediaIds))
            .fetch { OwnTake(it.value1(), it.value2(), it.value3()) }

    /** Whether [take] still has this [text]. If so, nobody can change or delete it until the transaction of the caller ends. */
    fun holdText(
        take: UUID,
        text: String,
    ): Boolean =
        database
            .selectOne()
            .from(TAKE)
            .where(TAKE.ID.eq(take))
            .and(TAKE.TEXT.eq(text))
            .forShare()
            .fetchOne() != null

    /** Those of [mediaIds] that [owner] doesn't like. */
    fun dislikedBy(
        owner: AnonSessionPrincipal,
        mediaIds: Collection<UUID>,
    ): Set<UUID> =
        database
            .select(TAKE.MEDIA_ID)
            .from(TAKE)
            .where(isOf(owner, mediaIds))
            .and(TAKE.RATING.le(DISLIKED))
            .fetchSet(TAKE.MEDIA_ID)

    private fun isOf(
        owner: AnonSessionPrincipal,
        mediaIds: Collection<UUID>,
    ) = TAKE.OWNER_ID.eq(owner.sessionId).and(TAKE.MEDIA_ID.eq(any(*mediaIds.toTypedArray())))

    /**
     * The other works that at least [FEWEST] people love who love some of the [favourites], the most telling ones first.
     * Whatever fewer of them love is left out before anything is compared or counted, so that nobody can read off what a single
     * person loves. [except] is the one who asks. When there are too many people, [lot] decides who counts. It has to be a secret:
     * otherwise somebody could throw sessions away until an id fits. A work counts more when
     * - somebody shares a favourite that few people love,
     * - and somebody loves only a few things, so that nobody who loves everything decides the result,
     * - and a work is loved mostly by these people, not by everybody.
     */
    fun alsoLoved(
        favourites: Collection<UUID>,
        except: AnonSessionPrincipal,
        lot: ByteArray,
    ): List<AlsoLoved> {
        val fans = fans(favourites, except, UUID.nameUUIDFromBytes(lot))
        val fanMedia = fans.field(0, UUID::class.java)!!
        val fan = fans.field(1, UUID::class.java)!!
        val rarity = DSL.one().div(DSL.ln(count().over(partitionBy(fanMedia)).plus(Math.E)))
        val weighted = name("weighted").fields("fan", "weight").`as`(database.select(fan, rarity).from(fans))
        val weightedFan = weighted.field("fan", UUID::class.java)!!
        val closeness = sum(weighted.field("weight", Double::class.java))
        val lotOfFan = DSL.field("sha256({0} || uuid_send({1}))", ByteArray::class.java, DSL.value(lot), weightedFan)
        val people =
            name("people").fields("person", "closeness").`as`(
                database
                    .select(weightedFan, closeness)
                    .from(weighted)
                    .groupBy(weightedFan)
                    .orderBy(closeness.desc(), lotOfFan)
                    .limit(MAX_PEOPLE),
            )
        return rank(fans, weighted, people, votes(people, favourites))
    }

    /** What each of the [people] loves, and how much that says. */
    private fun votes(
        people: CommonTableExpression<*>,
        favourites: Collection<UUID>,
    ): CommonTableExpression<*> {
        val person = people.field("person", UUID::class.java)!!
        val itsLoves =
            DSL.lateral(
                database
                    .select(TAKE.MEDIA_ID)
                    .from(TAKE)
                    .where(TAKE.OWNER_ID.eq(person))
                    .and(LOVED)
                    .and(TAKE.MEDIA_ID.notIn(favourites))
                    .orderBy(TAKE.RATING.desc(), TAKE.MEDIA_ID)
                    .limit(MAX_LOVES_EACH),
            )
        val closeness = people.field("closeness", Double::class.java)!!
        val loves = DSL.greatest(count().over(partitionBy(person)), DSL.inline(FEW_LOVES))
        return name("votes").fields("media_id", "closeness", "vote").`as`(
            database
                .select(itsLoves.field(TAKE.MEDIA_ID)!!, closeness, closeness.div(sqrt(loves)))
                .from(people)
                .crossJoin(itsLoves),
        )
    }

    private fun rank(vararg steps: CommonTableExpression<*>): List<AlsoLoved> {
        val votes = steps.last()
        val media = votes.field("media_id", UUID::class.java)!!
        val total = sum(votes.field("vote", Double::class.java))
        val found =
            name("found").fields("media_id", "total", "closeness", "people").`as`(
                database
                    .select(media, total, sum(votes.field("closeness", Double::class.java)), count())
                    .from(votes)
                    .groupBy(media)
                    .having(count().ge(FEWEST))
                    .orderBy(total.desc(), media)
                    .limit(MAX_FOUND),
            )
        val foundMedia = found.field("media_id", UUID::class.java)!!
        val lovers =
            DSL.lateral(
                database.select(count().`as`("everybody")).from(
                    database
                        .selectOne()
                        .from(TAKE)
                        .where(TAKE.MEDIA_ID.eq(foundMedia))
                        .and(LOVED)
                        .and(isAlive())
                        .limit(MANY),
                ),
            )
        val everybody = lovers.field("everybody", Int::class.java)!!
        val score = found.field("total", Double::class.java)!!.div(sqrt(everybody.plus(FEW))).cast(Double::class.java)
        val closeness = found.field("closeness", Double::class.java)!!.cast(Double::class.java)
        val rows =
            database
                .with(*steps, found)
                .select(foundMedia, score, closeness, found.field("people", Int::class.java))
                .from(found)
                .crossJoin(lovers)
                .orderBy(score.desc(), foundMedia)
                .limit(MAX_ANSWER)
                .fetch()
        val best = rows.firstOrNull()?.value2() ?: return emptyList()
        return rows
            .map { row ->
                val conviction = row.value3() / (row.value3() + CONVINCING)
                AlsoLoved(row.value1(), row.value2() / best * conviction, ROUND_NUMBERS.last { it <= row.value4() })
            }.sortedByDescending { it.strength }
    }

    /**
     * Who loves which of the [favourites]. Of a favourite with very many fans it takes those with the ids around [middle],
     * because reading them all would take too long.
     */
    private fun fans(
        favourites: Collection<UUID>,
        except: AnonSessionPrincipal,
        middle: UUID,
    ): CommonTableExpression<Record2<UUID, UUID>> {
        fun fansOf(
            favourite: UUID,
            side: Condition,
            nearestFirst: SortField<UUID>,
        ): Select<Record2<UUID, UUID>> =
            DSL
                .select(TAKE.MEDIA_ID, TAKE.OWNER_ID)
                .from(TAKE)
                .where(TAKE.MEDIA_ID.eq(favourite))
                .and(LOVED)
                .and(isAlive())
                .and(TAKE.OWNER_ID.ne(except.sessionId))
                .and(side)
                .orderBy(nearestFirst)
                .limit(MAX_FANS / 2)
        return name("fans").fields("media_id", "fan").`as`(
            favourites
                .flatMap {
                    listOf(
                        fansOf(it, TAKE.OWNER_ID.ge(middle), TAKE.OWNER_ID.asc()),
                        fansOf(it, TAKE.OWNER_ID.lt(middle), TAKE.OWNER_ID.desc()),
                    )
                }.reduce { all, one -> all.unionAll(one) },
        )
    }

    private fun isAlive(): Condition = TAKE.EXPIRES_AT.gt(DSL.currentOffsetDateTime())

    private companion object {
        /** The number is written out, because the index take_loved_idx only serves queries that visibly ask for it. */
        val LOVED: Condition = TAKE.RATING.ge(DSL.inline(BigDecimal(4)))
        val DISLIKED = BigDecimal("2.5")

        // These bound what one request can cost, however many people and takes there are.
        const val MAX_FANS = 20_000
        const val MAX_PEOPLE = 500
        const val MAX_LOVES_EACH = 200
        const val MAX_FOUND = 500
        const val MAX_ANSWER = 200

        /** Loved by so few people behind an answer, a work doesn't count, and nobody can tell that they love it. */
        const val FEWEST = 3

        /** The numbers of people that we say. */
        val ROUND_NUMBERS = listOf(FEWEST, 5, 10, 20, 50, 100, 200, 500)

        /** Somebody with fewer loves than this counts like somebody with so many. An empty session is quickly made. */
        const val FEW_LOVES = 10

        /** With this much closeness, people say half of what they could say at most. */
        const val CONVINCING = 3.0

        /** A work that more people love than this counts as loved by everybody. */
        const val MANY = 100

        /** Keeps a work that three people love from looking special only because nobody else knows it. */
        const val FEW = 10
    }
}
