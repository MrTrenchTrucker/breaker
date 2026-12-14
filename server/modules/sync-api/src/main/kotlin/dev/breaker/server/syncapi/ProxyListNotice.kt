package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.TrustedProxies

/** The one start line printed when the trusted-proxy list is empty and the rate limits are on. It names no address. */
internal const val PROXY_LIST_NOTICE: String =
    "sync-api: BREAKER_TRUSTED_PROXIES is empty; behind a reverse proxy every client is counted under the address of the proxy"

/**
 * The start notice for an empty trusted-proxy list (ADR-041): [PROXY_LIST_NOTICE] when [trusted] lists no proxy and
 * [limitsOn] is true, else null. With an empty list every request is counted under the address of its direct peer, so
 * behind a reverse proxy all sign-ins share one limit. The caller reads the admin switch once, at start.
 */
internal fun proxyListNotice(trusted: TrustedProxies, limitsOn: Boolean): String? =
    if (trusted.entries.isEmpty() && limitsOn) PROXY_LIST_NOTICE else null
