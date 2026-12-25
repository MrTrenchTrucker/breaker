package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.admin.adminCreateAgentTokenRoute
import dev.breaker.server.syncapi.admin.adminListAgentTokensRoute
import dev.breaker.server.syncapi.admin.adminListUsersRoute
import dev.breaker.server.syncapi.admin.adminRegistrationOpenRoute
import dev.breaker.server.syncapi.admin.adminTestServiceRoute
import dev.breaker.server.syncapi.admin.adminTranscriptionServiceRoute
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.admin.adminResetAccountRoute
import dev.breaker.server.syncapi.admin.adminUnlockAccountRoute
import dev.breaker.server.syncapi.admin.adminClearStoreRoute
import dev.breaker.server.syncapi.admin.adminEndSessionRoute
import dev.breaker.server.syncapi.admin.adminHealthRoute
import dev.breaker.server.syncapi.admin.adminSetRoleRoute
import dev.breaker.server.syncapi.admin.adminRevokeAgentTokenRoute
import dev.breaker.server.syncapi.admin.adminWrongPwLimitRoute
import dev.breaker.server.syncapi.admin.forwarderHealthUrl
import dev.breaker.server.syncapi.admin.probeForwarder
import dev.breaker.server.syncapi.status.ForwarderStatus
import dev.breaker.server.syncapi.status.StatusProbe
import dev.breaker.server.syncapi.status.probeWhisperHealth
import dev.breaker.server.syncapi.status.statusRoute
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.TrustedProxies
import dev.breaker.server.syncapi.admin.adminRateLimitsRoute
import dev.breaker.server.syncapi.auth.authChangePasswordRoute
import dev.breaker.server.syncapi.auth.authCompleteResetRoute
import dev.breaker.server.syncapi.auth.authDevicesRoute
import dev.breaker.server.syncapi.auth.authHandoffRoutes
import dev.breaker.server.syncapi.auth.authKeysRoute
import dev.breaker.server.syncapi.auth.authLoginRoute
import dev.breaker.server.syncapi.auth.authLogoutRoute
import dev.breaker.server.syncapi.auth.authRegisterRoute
import dev.breaker.server.syncapi.auth.authSaltRoute
import dev.breaker.server.syncapi.auth.authSetupRoute
import dev.breaker.server.syncapi.db.PendingSealedStore
import dev.breaker.server.syncapi.handoff.HandoffStore
import dev.breaker.server.syncapi.models.modelFilesRoute
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.pendingSealedRoute
import dev.breaker.server.syncapi.transcriptions.TranscriptionStore
import dev.breaker.server.syncapi.transcriptions.syncRoutes
import dev.breaker.server.syncapi.updates.updatesRoute
import io.ktor.http.ContentType
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing

internal fun Application.syncApiModule(
    accountStore: AccountStore,
    tokenStore: TokenStore,
    transcriptionStore: TranscriptionStore,
    handoffStore: HandoffStore,
    manifestFile: String = "",
    gitTag: String = "",
    whisperHealthUrl: String = "",
    trustedProxies: TrustedProxies = TrustedProxies.empty,
    modelsDir: String = SyncApiConfig.DEFAULT_MODELS_DIR,
) {
    val pendingSealedStore = PendingSealedStore(accountStore.db)
    // Unset URL = whisper-server is not listed by the status route.
    val whisperStatus = if (whisperHealthUrl.isBlank()) null else StatusProbe(whisperHealthUrl, ::probeWhisperHealth, accountStore.clock)
    // Unset or not a health path = the speech service is not listed by the status route.
    val speechStatus = forwarderHealthUrl(whisperHealthUrl)?.let { ForwarderStatus(it, ::probeForwarder, accountStore.clock) }
    val counterStore = RateLimitCounterStore(accountStore.db, accountStore.clock, trustedProxies = trustedProxies)
    routing {
        // The health route must stay free of authentication and of any data access:
        // a monitor must be able to call it when the database or the login is broken.
        get("/health") {
            call.respondText("""{"status":"ok"}""", ContentType.Application.Json)
        }
        updatesRoute(manifestFile)
        modelFilesRoute(modelsDir, counterStore, accountStore.settings)
        authRegisterRoute(accountStore, counterStore)
        authSetupRoute(accountStore, counterStore)
        authSaltRoute(accountStore, counterStore)
        authLoginRoute(accountStore, tokenStore, counterStore)
        authKeysRoute(accountStore, tokenStore)
        authChangePasswordRoute(accountStore, tokenStore, counterStore)
        adminResetAccountRoute(tokenStore, accountStore)
        adminUnlockAccountRoute(tokenStore, accountStore)
        adminClearStoreRoute(tokenStore, accountStore, transcriptionStore)
        authCompleteResetRoute(accountStore, tokenStore, counterStore)
        authHandoffRoutes(handoffStore, tokenStore)
        authLogoutRoute(tokenStore)
        authDevicesRoute(tokenStore)
        adminRevokeAgentTokenRoute(tokenStore)
        adminCreateAgentTokenRoute(tokenStore)
        adminListAgentTokensRoute(tokenStore)
        adminEndSessionRoute(tokenStore)
        adminSetRoleRoute(tokenStore, accountStore)
        adminWrongPwLimitRoute(tokenStore, accountStore.settings)
        adminRateLimitsRoute(tokenStore, accountStore.settings)
        adminRegistrationOpenRoute(tokenStore, accountStore.settings)
        adminListUsersRoute(tokenStore, accountStore)
        adminTranscriptionServiceRoute(tokenStore, TranscriptionServiceStore(accountStore.db)) { speechStatus?.forget() }
        adminTestServiceRoute(tokenStore, whisperHealthUrl)
        adminHealthRoute(tokenStore, gitTag)
        statusRoute(tokenStore, whisperStatus, speechStatus)
        syncRoutes(tokenStore, transcriptionStore, counterStore, accountStore.settings)
        pendingSealedRoute(tokenStore, pendingSealedStore)
    }
}
