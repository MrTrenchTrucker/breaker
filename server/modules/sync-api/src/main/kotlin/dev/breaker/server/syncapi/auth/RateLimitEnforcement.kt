package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.RateLimitResult
import dev.breaker.server.syncapi.transcriptions.respondUnavailable
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.response.header

/** Fixed 429 body for every rate limit (register, salt, complete-reset, sync). */
internal const val RATE_LIMIT_429_BODY =
    """{"error":"rate_limited","message":"Too many requests."}"""

/**
 * Why a limited request must not go on: [Over] a cap (answered 429 with Retry-After), or [StoreDown] when the
 * limit could not be checked (answered with the fixed 503). Null from the rules below means the request goes on.
 */
internal sealed class LimitBlock {
    class Over(val refused: RateLimitResult.Refused) : LimitBlock()
    object StoreDown : LimitBlock()
}

/** Answers [block]: 429 with Retry-After and the fixed body for [LimitBlock.Over], the fixed 503 for [LimitBlock.StoreDown]. */
internal suspend fun respondLimitBlock(call: ApplicationCall, block: LimitBlock) {
    when (block) {
        is LimitBlock.Over -> respondRateLimited(call, block.refused)
        LimitBlock.StoreDown -> call.respondUnavailable()
    }
}

/** The open rule: a limiter that could not be checked ([LimitBlock.StoreDown]) lets the request go on and counts nothing. */
internal fun LimitBlock?.orGoOn(failClosed: Boolean): LimitBlock? =
    if (!failClosed && this === LimitBlock.StoreDown) null else this

/** Maximum Retry-After in whole seconds (ruling). */
internal const val MAX_RETRY_AFTER_SECONDS: Int = 3600

/**
 * Enforces two limits for one ([route], address): a per-address cap and a global
 * backstop cap, read live from [settings]. Both limits fail closed (unless [failClosed] is false): a switch read
 * that throws counts as on, and a counter store that throws blocks the request
 * with [LimitBlock.StoreDown].
 *
 * Both rows are read in ONE transaction: if either cap would be exceeded, the
 * request is refused and NEITHER counter is incremented (a refusal is never
 * counted). Only when both caps pass are both counters incremented.
 *
 * Returns null when the request may proceed, [LimitBlock.Over] when the address (or the
 * global backstop) is over its cap, or [LimitBlock.StoreDown] when the limit could not be
 * checked. This helper does NOT answer the response itself: the caller passes the block to
 * [respondLimitBlock] (429 with Retry-After and the fixed body, or the fixed 503).
 * [byNetwork] counts an IPv6 source address as its /64 network; only the login route sets it.
 * [failClosed] false lets the request go on and counts nothing when the check fails; the routes that hash or
 * write keep the default true.
 */
internal suspend fun checkRateLimits(
    call: ApplicationCall,
    counterStore: RateLimitCounterStore,
    settings: dev.breaker.server.syncapi.settings.ServerSettingsStore,
    route: String,
    perAddressCap: Int,
    globalCap: Int,
    byNetwork: Boolean = false,
    failClosed: Boolean = true,
): LimitBlock? = enforceLimits(
    switchOn = { settings.rateLimitsEnabled() },
    addressOf = { counterStore.peerAddress(call, byNetwork) },
    checkPair = { address -> counterStore.checkPair(route, address, perAddressCap, globalCap) },
).orGoOn(failClosed)

/**
 * The rule behind [checkRateLimits], over three small ports so a test can play every failure:
 * the switch read, the source address, and the counter check. It fails CLOSED (ADR-041 Update
 * "fail closed"): a switch that cannot be read counts as on (the wrong-password switch
 * rule), and an address or counter check that fails is [LimitBlock.StoreDown], so the request
 * does not go on and nothing is counted. A cancellation is never swallowed.
 */
internal suspend fun enforceLimits(
    switchOn: suspend () -> Boolean,
    addressOf: () -> String,
    checkPair: suspend (String) -> RateLimitResult,
): LimitBlock? {
    if (!switchReadsOn(switchOn)) return null
    val result = try {
        checkPair(addressOf())
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        return LimitBlock.StoreDown
    }
    return if (result is RateLimitResult.Refused) LimitBlock.Over(result) else null
}

/**
 * The rule for a route that counts FAILURES only (complete-reset), over four small ports so a test can play
 * every failure: the switch read, the source address, the read-only cap check and the failure count. On a
 * failing request it peeks the cap: over it, the refusal comes back and nothing is counted; otherwise one
 * failure is counted and the request goes on. It fails CLOSED like [enforceLimits]: a switch that cannot be
 * read counts as on, and a failed address, cap check or count is [LimitBlock.StoreDown] (a failed cap check
 * counts nothing). A cancellation is never swallowed.
 */
internal suspend fun enforceFailureCap(
    switchOn: suspend () -> Boolean,
    addressOf: () -> String,
    peekOver: suspend (String) -> RateLimitResult.Refused?,
    countFailure: suspend (String) -> Unit,
): LimitBlock? {
    if (!switchReadsOn(switchOn)) return null
    try {
        val address = addressOf()
        val refused = peekOver(address)
        if (refused != null) return LimitBlock.Over(refused)
        countFailure(address)
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        return LimitBlock.StoreDown
    }
    return null
}

// The admin switch of the limits: a read that fails counts as ON, the same rule as the wrong-password switch.
private suspend fun switchReadsOn(switchOn: suspend () -> Boolean): Boolean =
    try {
        switchOn()
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        true
    }

/** Answers a 429 with Retry-After (whole seconds, min 1, max 3600) and the fixed JSON body. */
internal suspend fun respondRateLimited(call: ApplicationCall, refused: RateLimitResult.Refused) {
    val retryAfter = (refused.retryAfterSeconds.coerceAtLeast(1)).coerceAtMost(MAX_RETRY_AFTER_SECONDS)
    call.response.header("Retry-After", retryAfter.toString())
    call.respondText(RATE_LIMIT_429_BODY, ContentType.Application.Json, HttpStatusCode.TooManyRequests)
}
