package dev.breaker.dictation

import dev.breaker.dictation.audio.MicSource
import dev.breaker.dictation.audio.Pcm16WavEncoder
import dev.breaker.dictation.auth.client.AccountChangeGuard
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.HandoffFinish
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.auth.client.SessionVault
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.core.port.HandoffReceiver
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.core.port.KeyDerivation
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.port.TextCommitter
import dev.breaker.dictation.core.usecase.SignInHolder
import dev.breaker.dictation.crypto.SignInStarterImpl
import dev.breaker.dictation.format.RuleBasedFormatter
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.LaunchResult
import dev.breaker.dictation.service.MicPermission
import dev.breaker.dictation.service.ServiceLauncher
import dev.breaker.dictation.settings.SettingsFileStore
import dev.breaker.dictation.stt.ondevice.DecodeDeadline
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.dictation.stt.ondevice.ModelLoader
import dev.breaker.dictation.stt.ondevice.OnDeviceSttEngine
import dev.breaker.dictation.stt.server.ServerTarget
import dev.breaker.dictation.stt.server.SttServerEngine
import dev.breaker.dictation.transport.TcpConnectivityProbe
import dev.breaker.dictation.wiring.Background
import dev.breaker.dictation.wiring.DictationComponent
import dev.breaker.dictation.wiring.HandoffReturnFlow
import dev.breaker.dictation.wiring.InlineBackground
import dev.breaker.dictation.wiring.LazyHistoryStore
import dev.breaker.dictation.wiring.LevelSink
import dev.breaker.dictation.wiring.PhraseSlot
import dev.breaker.dictation.wiring.RECOGNIZER_FACTORY
import dev.breaker.dictation.wiring.SessionLiveState
import dev.breaker.dictation.wiring.SignInReturnStore
import dev.breaker.dictation.wiring.ServerWaitHolder
import dev.breaker.dictation.wiring.SignInStartWiring
import dev.breaker.dictation.wiring.UuidIdSource
import dev.breaker.dictation.wiring.accountKeyPorts
import dev.breaker.dictation.wiring.appDeviceName
import dev.breaker.dictation.wiring.appMicSource
import dev.breaker.dictation.wiring.buildAuthService
import dev.breaker.dictation.wiring.credentialVaultWiring
import dev.breaker.dictation.wiring.deferredAccountChangeGuard
import dev.breaker.dictation.wiring.defaultAuthHttp
import dev.breaker.dictation.wiring.defaultCryptoService
import dev.breaker.dictation.wiring.defaultExchangeHttp
import dev.breaker.dictation.wiring.defaultKeyDerivation
import dev.breaker.dictation.wiring.defaultLogoutHttp
import dev.breaker.dictation.wiring.defaultSessionKey
import dev.breaker.dictation.wiring.refuseSecondGuardSet
import dev.breaker.dictation.wiring.sessionLiveFrom
import dev.breaker.dictation.wiring.sessionVaultWiring
import dev.breaker.dictation.wiring.serverTargetOf
import dev.breaker.dictation.wiring.unsetAccountChangeGuard
import java.io.File
import javax.crypto.SecretKey

/**
 * The single place modules are composed into each other.
 *
 * This composition root takes a plain-JVM `filesDir`, the history store and the microphone service
 * controller, never an Android context, so the graph it builds can be constructed and asserted on
 * the test JVM: a test gives it a temporary directory and fakes and receives back the same exposed
 * collaborators its production counterpart would.
 *
 * What it wires: a [FileCredentialRefHolder] bound to `credential-ref`, exposed as the platform
 * keystore port; a `SettingsFileStore` bound to `settings.properties`, composed with that same
 * keystore and exposed under the core port type; the history store; the [modelStore] that holds
 * the downloaded speech models; and the [dictation] parts.
 *
 * The history store can be handed in as a supplier; the root then exposes a [LazyHistoryStore] over it,
 * so reading the settings or the keystore never builds the database. A store handed in as a value is exposed.
 *
 * The on-device engine is the real one over [modelStore], with the real recognizer from the swap point in
 * `Swaps.kt`. The text committer has no default: the app hands in the real one, made by appTextCommitter in
 * AndroidSwaps.kt. The microphone defaults to the unavailable placeholder from `Swaps.kt`, whose open fails
 * with a plain sentence; the app hands in the real one, made by appMicSource(audioManager), and a microphone
 * can be handed in through [micSource]. The server engine is the real [SttServerEngine] over one provider:
 * the engine's address and key come from one read of the addressed session for each request, and both
 * formatter slots take the rule-based formatter.
 *
 * The auth service is built on first use, never at construction: the factories (transport, key
 * derivation, session key, account key ports) are called only then, and the service reads the stored
 * server address on every call. The transport factory takes the stored address provider. [authService]
 * and [addressedSession] reach the same one service.
 *
 * The session vault is one decorated instance: the auth service and the hand-off finish both use it,
 * and clearing the session also wipes the stored account keys. The hand-off finish is built on the
 * first return, never at construction, over its own exchange and logout transports. The return flow
 * runs the finish on the [background] it is given; the default runs it at once.
 */
class BreakerCompositionRoot(
    filesDir: File,
    val historyStore: HistoryStore,
    private val serviceController: DictationServiceController,
    private val committer: TextCommitter,
    internal val micSource: MicSource = appMicSource(),
    private val serverEngineFactory: (target: () -> ServerTarget) -> SttEngine = REAL_SERVER_ENGINE,
    private val authHttp: (() -> String) -> AuthHttp = ::defaultAuthHttp,
    private val keyDerivation: () -> KeyDerivation = ::defaultKeyDerivation,
    private val keySupplier: () -> SecretKey = ::defaultSessionKey,
    private val exchangeHttp: (() -> String) -> AuthHttp = ::defaultExchangeHttp,
    private val logoutHttp: (() -> String) -> AuthHttp = ::defaultLogoutHttp,
    private val cryptoService: () -> CryptoService = ::defaultCryptoService,
    private val background: Background = InlineBackground,
    sessionLiveState: SessionLiveState? = null,
) {

    /**
     * The session-live flag the app owns and Home reads through a reader: built here from the seed when not given; the seed read is lazy, so construction builds nothing and the first read seeds it from the stored session (a fresh install answers false).
     */
    val sessionLive: SessionLiveState by lazy { sessionLiveState ?: SessionLiveState(sessionLiveFrom(addressedSession)) }

    /** Takes an already built history store; the microphone service is never switched on. */
    constructor(
        filesDir: File,
        historyStore: HistoryStore,
        committer: TextCommitter,
        serverEngineFactory: (target: () -> ServerTarget) -> SttEngine = REAL_SERVER_ENGINE,
    ) :
        this(
            filesDir,
            historyStore,
            neverArmedController(),
            committer,
            serverEngineFactory = serverEngineFactory,
        )

    /** Takes a supplier; it is called by the first use of the history store, once. */
    constructor(
        filesDir: File,
        history: () -> HistoryStore,
        serviceController: DictationServiceController,
        committer: TextCommitter,
        micSource: MicSource = appMicSource(),
        serverEngineFactory: (target: () -> ServerTarget) -> SttEngine = REAL_SERVER_ENGINE,
        background: Background = InlineBackground,
    ) :
        this(
            filesDir,
            LazyHistoryStore(history), serviceController, committer, micSource, serverEngineFactory,
            background = background)

    val keystore: dev.breaker.dictation.settings.Keystore =
        FileCredentialRefHolder(File(filesDir, "credential-ref"))
    val settingsStore: SettingsStore =
        SettingsFileStore(File(filesDir, "settings.properties"), keystore)

    /** Where the speech models are kept: the on-device engine reads it and the download writes it. */
    val modelStore: LocalModelStore = LocalModelStore(File(filesDir, "models"))

    /** The one sign-in attempt that waits for the website's return. It is held in memory only. */
    val signInHolder: SignInHolder = SignInHolder(SignInStarterImpl())

    /** The latest return state, taken by the launcher when it comes back to the front. */
    val signInReturnStore: SignInReturnStore = SignInReturnStore()
    internal val rekey = dev.breaker.dictation.wiring.RekeyWiring(cryptoService) { serverAuth }

    /** The flow the return activity hands its link to: it reads the link and records the state. */
    val handoffReturnFlow: HandoffReturnFlow by lazy { HandoffReturnFlow(
        SignInStartWiring(
            signInHolder,
            rekey.handoff(HandoffReceiver { code, attempt -> handoffFinish.onHandoff(code, attempt) }),
        ),
        signInReturnStore, background, { sessionLive }, handoffMain,
    ) }
    /** The main-thread post the return sets the live flag through; the app sets it before the first return. */ internal var handoffMain: dev.breaker.dictation.wiring.MainPost = dev.breaker.dictation.wiring.InlineMainPost

    /** The effective address and its probe, built once: see [EffectiveAddress]. */
    private val effectiveAddress = EffectiveAddress(settingsStore, SystemClockAdapter)

    /** The effective server address, read on every call. */
    internal val serverUrl: () -> String get() = effectiveAddress.serverUrl

    /** The connectivity probe of the dictation path: one instance, shared by [refreshProbeInBackground] and the dictation component. */
    internal val probe: TcpConnectivityProbe get() = effectiveAddress.probe
    /** The stored-address status the settings screen reads: one cache-only snapshot per call, never a dial. */
    internal val serverAddressStatus: () -> dev.breaker.dictation.ui.screen.settings.ServerAddressStatus get() = effectiveAddress.serverAddressStatus

    /**
     * Re-probes the configured server now, replacing a cached answer, on the root's own background (the one sign-in uses): the probe dials, so it never runs on the caller's thread.
     */
    fun refreshProbeInBackground() {
        background.submit { probe.refresh() }
    }

    /** The sealed account keys file, built on first use. */
    internal val credentialVault: CredentialVault by lazy { credentialVaultWiring(filesDir, keySupplier) }

    /** The one session vault: the sealed session file, and a clear that also wipes the account keys. */
    internal val sessionVault: SessionVault by lazy { sessionVaultWiring(filesDir, keySupplier, credentialVault) }

    /** The guard provider: the app sets it once before the first sign-in; unset, it refuses the sign-in. The refusals live in the wiring package. */
    internal var accountChangeGuard: () -> AccountChangeGuard = unsetAccountChangeGuard
        set(value) { if (field !== unsetAccountChangeGuard) refuseSecondGuardSet(); field = value }

    private val guardDelegate: AccountChangeGuard = deferredAccountChangeGuard { accountChangeGuard() }
    internal val previousIdentity = { serverAuth.previousIdentity() } // the start-up finish reads it

    /** The one auth service, built on first use over the stored address provider and the factories. */
    private val serverAuth: ServerAuthService by lazy {
        buildAuthService(serverUrl, sessionVault, authHttp(serverUrl), keyDerivation(), accountKeyPorts(credentialVault, rekey.crypto, rekey.converter, rekey.waitingCopies), accountChangeGuard = guardDelegate, deviceName = ::appDeviceName)
    }

    /** The hand-off finish, built on the first return over its own exchange and logout transports. */
    private val handoffFinish: HandoffFinish by lazy {
        HandoffFinish(
            serverUrl,
            exchangeHttp(serverUrl),
            logoutHttp(serverUrl),
            rekey.crypto,
            credentialVault,
            sessionVault,
            deviceName = ::appDeviceName,
            guard = guardDelegate, exclusively = { serverAuth.runExclusively(it) },
        )
    }

    /** The account calls: register, login, logout and the stored session. */
    val authService: AuthService get() = serverAuth

    /** The stored session with the address read now, or null; the address is read on every call. */
    val addressedSession: () -> AddressedSession? = { serverAuth.currentAddressedSession() }

    /**
     * The engine's address and key of one request, read together from the one addressed session. The provider is
     * called once for each request and nothing is kept; it is a lambda, so nothing is built at construction. The session read waits for a sign-in under way, so a take is asked after it whether its account has left; then it gets no key and nothing is sent.
     */
    private val serverTarget: () -> ServerTarget = { serverTargetOf({ addressedSession()?.takeUnless { dictation.runner.kept?.accountLeft() == true } }, serverUrl, { settingsStore.load().serverWaitSeconds }) }

    /** Called when a take ends by itself (the microphone stopped). Set by the tile host. */
    var onTakeEnded: (() -> Unit)? = null

    /** Called when the microphone was taken by another app. Set by the tile host. */
    var onMicTaken: (() -> Unit)? = null

    /** Takes the level of each microphone frame. Set by the tile host. */
    var levelSink: LevelSink? = null

    /** Takes a device failure, with the fallback that the take end runs. Set by the tile host. */
    var onDeviceFailure: ((() -> Unit) -> Unit)? = null
    /** True in Auto mode with no phone model to take over (issue #718). Set by the tile host. */ var noPhoneModelHint: (() -> Boolean)? = null
    /** True when the audio of a failed take is kept in memory for one retry (the record gate's one rule). Set by the tile host. */ var keepFailedServerTakeHint: (() -> Boolean)? = null
    /** The spoken-send slot, bound to the phrase handler by the tile host. */ val phraseSlot: PhraseSlot = PhraseSlot()

    val serverWait = ServerWaitHolder { SystemClockAdapter.nowEpochMillis() }
    /** The dictation parts, built on first use. */
    val dictation: DictationComponent by lazy {
        DictationComponent(
            settings = settingsStore,
            history = historyStore,
            clock = SystemClockAdapter,
            ids = UuidIdSource(),
            probe = this.probe,
            localEngine = OnDeviceSttEngine(ModelLoader(store = modelStore, factory = RECOGNIZER_FACTORY), decodeDeadline = DecodeDeadline.afterAudioWithin(serverWait::consumeRemainingMs)),
            serverEngine = serverEngineFactory(serverTarget),
            localFormatter = RuleBasedFormatter(),
            serverFormatter = RuleBasedFormatter(),
            wavEncoder = Pcm16WavEncoder(),
            committer = committer,
            micSource = micSource,
            controller = serviceController,
            onTakeEnded = { onTakeEnded?.invoke() },
            onMicTaken = { onMicTaken?.invoke() },
            levelSink = LevelSink { level -> levelSink?.publish(level) },
            onDeviceFailure = { fallback -> onDeviceFailure?.invoke(fallback) ?: fallback() },
            phrase = phraseSlot,
            serverWait = serverWait,
            noPhoneModel = { noPhoneModelHint?.invoke() == true },
            keepFailedServerTake = { keepFailedServerTakeHint?.invoke() == true }, serverAddress = serverUrl,
        )
    }
}

/** A controller that can never switch the service on: the permission is off and the launcher refuses. */
private fun neverArmedController(): DictationServiceController =
    DictationServiceController(
        permission = MicPermission { false },
        launcher = object : ServiceLauncher {
            override fun launch(): LaunchResult = LaunchResult.Refused

            override fun halt() {
                // Nothing was started, so there is nothing to stop.
            }
        },
    )

/** The real server engine: the address and the key of a call come through the one provider. */
private val REAL_SERVER_ENGINE: (target: () -> ServerTarget) -> SttEngine =
    { target -> SttServerEngine(target) }
