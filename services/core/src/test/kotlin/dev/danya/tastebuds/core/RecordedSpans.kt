package dev.danya.tastebuds.core

import io.opentelemetry.context.Context
import io.opentelemetry.sdk.trace.ReadWriteSpan
import io.opentelemetry.sdk.trace.ReadableSpan
import io.opentelemetry.sdk.trace.SpanProcessor
import io.opentelemetry.sdk.trace.data.SpanData
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Keeps the spans of a test that imports it. */
class RecordedSpans : SpanProcessor {
    private val spans = CopyOnWriteArrayList<SpanData>()
    private val running = AtomicInteger()

    val ended: List<SpanData> get() = spans

    /** Everything that is in the spans, with their events. The text of an event itself leaves out the values. */
    override fun toString() = "$spans ${spans.flatMap { it.events }.map { it.attributes }}"

    fun clear() = spans.clear()

    /** Waits for the spans that go on after the answer of the request that started them. */
    fun waitUntilQuiet() {
        val end = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        var quiet = 0
        while (quiet <= 10) {
            check(System.nanoTime() < end) { "some spans don't end" }
            quiet = if (running.get() == 0) quiet + 1 else 0
            Thread.sleep(20)
        }
    }

    override fun onStart(
        parent: Context,
        span: ReadWriteSpan,
    ) {
        running.incrementAndGet()
    }

    override fun isStartRequired() = true

    override fun onEnd(span: ReadableSpan) {
        spans += span.toSpanData()
        running.decrementAndGet()
    }

    override fun isEndRequired() = true
}
