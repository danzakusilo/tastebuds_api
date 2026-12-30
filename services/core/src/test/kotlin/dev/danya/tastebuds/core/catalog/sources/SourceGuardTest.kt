package dev.danya.tastebuds.core.catalog.sources

import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals

class SourceGuardTest {
    private var now = 0L

    private fun guard(
        parallelRequests: Int = 1,
        mayStart: () -> Boolean = { true },
    ) = SourceGuard(parallelRequests, nanoTime = { now }, mayStart = mayStart)

    private fun SourceGuard.answers() = ask { emptyList() }.outcome

    private fun SourceGuard.fails(error: Exception = IOException()) = ask { throw error }.outcome

    @Test
    fun `a search that finds no free place skips the source`() {
        val guard = guard()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            val first =
                threads.submit<SourceOutcome> {
                    guard
                        .ask {
                            started.countDown()
                            finish.await()
                            emptyList()
                        }.outcome
                }
            started.await()

            assertEquals(SourceOutcome.BUSY, guard.answers())

            finish.countDown()
            assertEquals(SourceOutcome.ANSWERED, first.get())
            assertEquals(SourceOutcome.ANSWERED, guard.answers())
        }
    }

    @Test
    fun `without permission to start the source is not asked and the place is free again`() {
        val permissions = ArrayDeque(listOf(false, true))
        val guard = guard(mayStart = permissions::removeFirst)

        assertEquals(SourceOutcome.BUSY, guard.answers())
        assertEquals(SourceOutcome.ANSWERED, guard.answers())
    }

    @Test
    fun `a source that refuses is left alone for as long as it asks`() {
        val guard = guard()

        assertEquals(SourceOutcome.REFUSED, guard.fails(SourceRefusal(Duration.ofSeconds(9))))
        now += Duration.ofSeconds(9).toNanos() - 1
        assertEquals(SourceOutcome.PAUSED, guard.answers())
        now += 1
        assertEquals(SourceOutcome.ANSWERED, guard.answers())
    }

    @Test
    fun `the longer of two pauses counts`() {
        val guard = guard(parallelRequests = 2)

        guard.ask {
            guard.fails(SourceRefusal(Duration.ofSeconds(60)))
            throw SourceRefusal(Duration.ofSeconds(1))
        }

        now += Duration.ofSeconds(59).toNanos()
        assertEquals(SourceOutcome.PAUSED, guard.answers())
    }

    @Test
    fun `texts that a source doesn't accept are no reason for a pause`() {
        val guard = guard()

        repeat(5) { assertEquals(SourceOutcome.FAILED, guard.fails(QueryRefusal(422))) }

        assertEquals(SourceOutcome.ANSWERED, guard.answers())
    }

    @Test
    fun `a patient search tries again until the source is free`() {
        val permissions = ArrayDeque(listOf(false, false, true))

        assertEquals(SourceOutcome.ANSWERED, guard(mayStart = permissions::removeFirst).askWhenFree { emptyList() }.outcome)
    }

    @Test
    fun `only failures in a row lead to a pause`() {
        val guard = guard()

        repeat(2) { assertEquals(SourceOutcome.FAILED, guard.fails()) }
        assertEquals(SourceOutcome.ANSWERED, guard.answers())
        repeat(3) { assertEquals(SourceOutcome.FAILED, guard.fails()) }
        assertEquals(SourceOutcome.PAUSED, guard.answers())
        now += SourceGuard.PAUSE_AFTER_FAILURES.toNanos()
        assertEquals(SourceOutcome.ANSWERED, guard.answers())
    }
}
