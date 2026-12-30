package dev.danya.tastebuds.core.platform

import dev.danya.tastebuds.core.platform.ratelimit.IpClientKeyResolver
import jakarta.servlet.http.HttpServletRequest

/**
 * The address of a client in the form that limits count by: an IPv6 address stands for its /64 network. It identifies
 * people, so it never goes into a log, a wide event or a response.
 */
fun clientAddressKey(request: HttpServletRequest): String = IpClientKeyResolver.keyFor(request.remoteAddr).value
