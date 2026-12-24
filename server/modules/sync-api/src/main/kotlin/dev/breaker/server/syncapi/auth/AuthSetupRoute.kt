package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.Route

/** Rate-limit caps of the setup question (constants, source: ADR-041). */
internal const val SETUP_PER_ADDRESS: Int = 60
internal const val SETUP_GLOBAL: Int = 1200

/**
 * Installs `GET /v1/auth/setup`: whether the server waits for its first account, and whether registration is open.
 * It needs no sign-in, so the answer is these two booleans and nothing else: no number of accounts and no name.
 */
internal fun Route.authSetupRoute(
    store: AccountStore,
    // Null means no limit: the module passes the real store; a test of the route alone can leave it out.
    counterStore: RateLimitCounterStore? = null,
) {
    get("/v1/auth/setup") {
        if (counterStore != null) {
            val refused = checkRateLimits(call, counterStore, store.settings, "setup", SETUP_PER_ADDRESS, SETUP_GLOBAL)
            if (refused != null) {
                respondLimitBlock(call, refused)
                return@get
            }
        }
        val state = when (val guarded = call.guardedStoreCall { store.setupState() }) {
            is StoreCall.Done -> guarded.value
            StoreCall.Failed -> return@get
        }
        call.respondText(
            "{\"needs_first_account\":" + state.needsFirstAccount + ",\"registration_open\":" + state.registrationOpen + "}",
            ContentType.Application.Json,
            HttpStatusCode.OK,
        )
    }
}
