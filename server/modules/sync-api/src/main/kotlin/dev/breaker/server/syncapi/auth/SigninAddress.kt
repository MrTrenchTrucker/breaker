package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.networkKey
import io.ktor.server.application.ApplicationCall

internal fun signinAddressKey(call: ApplicationCall, counterStore: RateLimitCounterStore?): String? =
    try {
        if (counterStore != null) counterStore.peerAddress(call, true) else networkKey(call.request.local.remoteAddress)
    } catch (_: Exception) {
        null
    }
