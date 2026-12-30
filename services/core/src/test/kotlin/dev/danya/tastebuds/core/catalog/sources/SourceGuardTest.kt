package dev.danya.tastebuds.core.catalog.sources

import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals

class SourceGuardTest {
    private var now = 0L

    private fun guard(mayStart: () -> Boolean = { true }) = SourceGuard(parallelRequests = 1, nanoTime = { now }, mayStart = mayStart)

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
