package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.db.PendingSealedStore
import dev.breaker.server.syncapi.servicecheck.pendingSealedIntakeRoute
import dev.breaker.server.syncapi.servicecheck.serviceCheckRoutes
import dev.breaker.server.syncapi.servicecheck.transcriptionServiceReadRoute
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.server.application.Application
import io.ktor.server.routing.routing

// The internal listener. This module carries the two token-check routes and the pending-sealed
// intake route, and internalTranscriptionServiceModule below adds the read of the saved
// transcription service. Nothing else: no health route, no account routes and no admin routes.
// Neither is ever mounted on the public listener.
// [keysFor] is the account key lookup the live answer uses for its box_pubkey member; without it
// the answer has no such member.
// [pendingSealedStore] is the store for POST /internal/v1/pending-sealed; without it the route is not mounted.
internal fun Application.internalModule(
    tokenStore: TokenStore,
    serviceKey: String,
    pendingSealedStore: PendingSealedStore? = null,
    keysFor: (suspend (Long) -> ByteArray?)? = null,
) {
    routing {
        serviceCheckRoutes(tokenStore, serviceKey, keysFor)
        pendingSealedStore?.let { store ->
            pendingSealedIntakeRoute(serviceKey, store::insert, ::logPendingSealedOversize)
        }
    }
}

// The read of the saved transcription service for whisper-server. Its answer holds the API key of that service,
// so it belongs on the internal listener only.
internal fun Application.internalTranscriptionServiceModule(store: TranscriptionServiceStore, serviceKey: String) {
    routing {
        transcriptionServiceReadRoute(serviceKey, store::read)
    }
}
