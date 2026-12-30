package dev.danya.tastebuds.core

import dev.danya.tastebuds.core.catalog.searchForm
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Fills the database of a local run with people who love something, so that picks from people can be tried:
 * `./gradlew :services:core:bootTestRun --args='--tastebuds.made-up-people=true'`. They are in the test sources, so they can't
 * get into the image.
 */
@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnProperty("tastebuds.made-up-people")
class MadeUpPeople(
    private val jdbc: JdbcClient,
) {
    private class Work(
        val kind: String,
        val title: String,
    )

    /** Each group with the works that its people choose from. */
    private val groups: Map<String, List<Work>> = read(javaClass.getResource("/made-up-people.txt")!!.readText())

    private fun read(text: String): Map<String, List<Work>> {
        val lines = text.lines().filter { it.isNotBlank() && !it.startsWith('#') }
        val groups = linkedMapOf<String, List<Work>>()
        lines.forEach { line ->
            if (line.startsWith(' ')) {
                val (kind, titles) = line.trim().split(": ", limit = 2)
                groups[groups.keys.last()] = groups.values.last() + titles.split("; ").map { Work(kind, searchForm(it)) }
            } else {
                groups[line] = emptyList()
            }
        }
        return groups
    }

    /** Again and again, because searches bring works that were not there before. */
    @Scheduled(fixedDelay = 20, timeUnit = TimeUnit.SECONDS)
    fun loveWhatIsThere() =
        groups.forEach { (group, works) ->
            repeat(PEOPLE_PER_GROUP) { number ->
                val person = "$group $number"
                works.filter { isLovedBy(person, it) }.forEach { love(UUID.nameUUIDFromBytes(person.toByteArray()), it) }
            }
        }

    /** Always the same two of three works for a person. */
    private fun isLovedBy(
        person: String,
        work: Work,
    ) = "$person ${work.title}".hashCode().mod(3) > 0

    /** The best known work with this title. */
    private fun love(
        person: UUID,
        work: Work,
    ) = jdbc
        .sql(
            "insert into take (id, owner_id, media_id, rating, spoiler, expires_at) " +
                "select gen_random_uuid(), ?, id, 5, false, now() + interval '30 days' from media " +
                "where search_title = ? and kind = ? order by popularity desc, id limit 1 on conflict do nothing",
        ).params(person, work.title, work.kind)
        .update()

    private companion object {
        const val PEOPLE_PER_GROUP = 8
    }
}
