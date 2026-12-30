package dev.danya.tastebuds.core.platform.ratelimit

import dev.danya.tastebuds.core.platform.web.ProblemResponses
import dev.danya.tastebuds.observability.WideEvent
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.server.PathContainer
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.pattern.PathPatternParser

internal enum class RateLimitOutcome { ALLOWED, REJECTED, UNAVAILABLE }

/**
 * Draws the request's cost from each applicable bucket: session first, then IP, then the daily one of the IP when the rule
 * has a limit for the day.
 * Not a Spring bean: it lives in the security chain only.
 */
internal class RateLimitFilter(
    private val keys: List<ClientKeyResolver>,
    private val costs: RequestCostResolver,
    private val limiter: RateLimiter,
) : OncePerRequestFilter() {
    private class Bucket(
        /** As `rate_limit.limited_by` calls it. */
        val name: String,
        val draw: () -> RateLimitDecision,
    )

    private val v1 = PathPatternParser.defaultInstance.parse("/v1/**")

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        !v1.matches(PathContainer.parsePath(request.requestURI.removePrefix(request.contextPath)))

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val resolved = keys.mapNotNull { it.resolve(request) }
        val address = resolved.firstOrNull { it.type != ClientKeyType.SESSION }
        val cost = costs.resolve(request)
        val event = WideEvent.current()
        event
            ?.put("rate_limit.rule", cost.rule)
            ?.put("rate_limit.cost", cost.tokens)
        address?.let { event?.put("rate_limit.key_type", it.type) }
        var smallestRemaining: Long? = null
        for (bucket in buckets(resolved, address, cost)) {
            when (val decision = bucket.draw()) {
                is RateLimitDecision.Allowed -> smallestRemaining = minOf(smallestRemaining ?: decision.remaining, decision.remaining)
                is RateLimitDecision.Rejected -> {
                    reject(request, response, bucket, decision)
                    return
                }
                RateLimitDecision.Unavailable -> {
                    event?.put("rate_limit.outcome", RateLimitOutcome.UNAVAILABLE)
                    filterChain.doFilter(request, response)
                    return
                }
            }
        }
        event?.put("rate_limit.outcome", RateLimitOutcome.ALLOWED)
        smallestRemaining?.let { event?.put("rate_limit.remaining", it) }
        filterChain.doFilter(request, response)
    }

    private fun buckets(
        resolved: List<ClientKey>,
        address: ClientKey?,
        cost: RequestCost,
    ): List<Bucket> {
        val always =
            resolved.map { key ->
                Bucket(if (key.type == ClientKeyType.SESSION) "session" else "ip") { limiter.tryConsume(key, cost.tokens) }
            }
        if (address == null || cost.perAddressAndDay == null) return always
        return always + Bucket("ip_day") { limiter.tryConsumeForDay(address, cost.rule, cost.perAddressAndDay) }
    }

    private fun reject(
        request: HttpServletRequest,
        response: HttpServletResponse,
        bucket: Bucket,
        decision: RateLimitDecision.Rejected,
    ) {
        val event = WideEvent.current()
        event
            ?.put("rate_limit.outcome", RateLimitOutcome.REJECTED)
            ?.put("rate_limit.limited_by", bucket.name)
            ?.put("rate_limit.reject_reason", decision.reason)
        decision.remaining?.let { event?.put("rate_limit.remaining", it) }
        response.setHeader(HttpHeaders.RETRY_AFTER, decision.retryAfterSeconds.toString())
        ProblemResponses.write(request, response, HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests", "Rate limit exceeded.")
    }
}
