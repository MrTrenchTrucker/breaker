package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.Pcm16WavEncoder
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.PhraseTraining
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.training.client.DeleteResult
import dev.breaker.dictation.training.client.GuidedRecording
import dev.breaker.dictation.training.client.PhraseRecorder
import dev.breaker.dictation.training.client.PhraseTrainingAdapter
import dev.breaker.dictation.training.client.SampleStore
import dev.breaker.dictation.training.client.TrainingClient
import dev.breaker.dictation.training.client.TrainingFailure
import dev.breaker.dictation.training.client.TrainingServer
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

/** The folder of the voice training data under the files folder; each account has its own folder inside it. */
internal const val TRAINING_FOLDER: String = "training"

/** What one call to delete everything did: the training data (null when no account is signed in) and the installed model. */
internal data class EverythingDeleted(val training: DeleteResult?, val model: UserModelRemoval) {
    /** The phone data, the server data and the installed model are all gone. */
    val complete: Boolean get() = training == DeleteResult.Done && model == UserModelRemoval.REMOVED
}

/** The training parts of one signed-in account. Every one of them works in that account's own folder. */
internal class TrainingSession(
    val accountId: Long,
    val store: SampleStore,
    val client: TrainingClient,
    val guided: GuidedRecording,
    val phraseTraining: PhraseTraining,
)

/**
 * The one place that builds the voice training parts of the app (ADR-051): the sample store with its ledger,
 * the client over the server port, the guided recording over the microphone hook, core's training port, and
 * the delete and back-to-default calls over the install bridge. No screen builds anything else.
 *
 * The samples and the ledger of the server delete that is still owed live under [TRAINING_FOLDER] in a folder
 * named by the id of the signed-in account, so another account never sees them. [session] reads the account id from
 * [accountId] on every call and builds that account's parts the first time it is asked, and again when the account
 * changed. The id comes from the stored identity of the account, NOT from the addressed session: the addressed session
 * is null while the stored server address is not one of the configured ones, and the data of a signed-in account must
 * still be found (and deleted) then. The server calls go through [server], which reads the addressed session itself.
 * Building writes no file and sends nothing.
 *
 * [session] may be called from two workers (the held parts swap by compare-and-set); the store is still read by one
 * worker at a time, see TrainingFlow. TrainingScreens builds this on first open.
 * Built and unit-tested, not tried on a phone.
 */
internal class TrainingWiring(
    private val filesDir: File,
    private val accountId: () -> Long?,
    private val server: TrainingServer,
    private val mic: TrainingMic,
    private val io: Background,
    private val install: UserModelInstall,
    private val ids: () -> IdSource = { UuidIdSource() },
    private val wav: () -> WavEncoder = { Pcm16WavEncoder() },
) {
    private val current: AtomicReference<TrainingSession?> = AtomicReference(null)

    /** The delete that runs over this files folder, shared with every other wiring of the same folder. */
    val deleteRun: TrainingDeleteRun = TrainingDeleteRun.of(filesDir)

    /**
     * The parts of the signed-in account, or null when nobody is signed in. A different account gets its own. The held
     * parts are swapped with a compare-and-set: a call that loses a race builds parts nobody keeps, which write nothing.
     */
    fun session(): TrainingSession? {
        val id: Long = accountId() ?: return null
        while (true) {
            val held: TrainingSession? = current.get()
            if (held != null && held.accountId == id) return held
            val built: TrainingSession = build(id)
            if (current.compareAndSet(held, built)) {
                held?.guided?.cancel()
                return built
            }
        }
    }

    /**
     * Deletes everything of the signed-in account in one call and answers once: the installed model comes out
     * first (on the take worker), then the phone data and the server data (on [io]). Both parts always run, so a
     * busy model does not keep the server data. With nobody signed in only the model is removed. The account is
     * taken when this is called, not when the model is out: an account change in between never turns the delete onto
     * the new account. [done] runs on [io], also when a part of the delete throws; when [io] refuses the work it
     * runs on the take worker. A throw before the model is taken out goes to the caller.
     */
    fun deleteEverything(done: (EverythingDeleted) -> Unit) {
        val held: TrainingSession? = session()
        install.remove { removal ->
            try {
                io.submit { done(EverythingDeleted(held?.let { deleteAllOf(it) }, removal)) }
            } catch (e: Exception) {
                done(EverythingDeleted(held?.let { DeleteResult.LocalFailed(null) }, removal))
            }
        }
    }

    /** Deletes the data of [held] on the phone and on the server. After a throw the server delete is owed when the phone's part is done, else the phone's part failed. */
    private fun deleteAllOf(held: TrainingSession): DeleteResult = try {
        held.client.deleteAll()
    } catch (e: Exception) {
        if (onlyServerOwed(held.store)) DeleteResult.ServerDeletePending(TrainingFailure.UNAVAILABLE) else DeleteResult.LocalFailed(null)
    }

    /** Whether [store] holds no recording and has the mark of a server delete that is owed. */
    private fun onlyServerOwed(store: SampleStore): Boolean = try {
        store.serverDeletePending() && PhraseKind.entries.all { store.list(it).isEmpty() }
    } catch (e: Exception) {
        false
    }

    /** Takes the installed user model out so the standard one is used again; the recordings stay. [done] runs on the take worker. */
    fun backToDefault(done: (UserModelRemoval) -> Unit) {
        install.remove(done)
    }

    /**
     * The account-change clear: forgets the held parts and clears the training data of every account and the installed
     * model. It is called while a sign-in completes, when no sample is being recorded; a take that did run is ended first.
     */
    fun clearForAccountChange() {
        current.getAndSet(null)?.guided?.cancel()
        clearTrainingData(filesDir)
    }

    /** Ends a running take and drops the held parts, without touching any data. The clear hook runs it before a clear. */
    fun forgetSession() {
        current.getAndSet(null)?.guided?.cancel()
    }

    /** The account signed in at this call, or null when nobody is signed in. Reads the stored identity and builds nothing. */
    fun signedInAccount(): Long? = accountId()

    /** The failure the microphone's last start ended with, or null when that start did not fail. */
    fun lastStartFailure(): Throwable? = mic.lastStartFailure()

    /** The failure the last capture ended with, or null when it ended cleanly. */
    fun lastEndFailure(): Throwable? = mic.lastEndFailure()

    /** The stored counts and whether a trained model is installed. Read on the take worker through the signed-in parts. */
    fun counts(usingTrained: () -> Boolean): TrainingCounts {
        val guided: GuidedRecording? = session()?.guided
        return TrainingCounts(
            guided?.progress(PhraseKind.WAKE)?.have ?: 0,
            guided?.progress(PhraseKind.SEND)?.have ?: 0,
            usingTrained(),
            guided?.storedIds(PhraseKind.WAKE)?.size ?: 0,
            guided?.storedIds(PhraseKind.SEND)?.size ?: 0,
        )
    }

    private fun build(id: Long): TrainingSession {
        val store = SampleStore(File(File(filesDir, TRAINING_FOLDER), id.toString()), ids(), wav())
        val client = TrainingClient(store, AccountBoundServer(server, id, accountId))
        return TrainingSession(id, store, client, GuidedRecording(PhraseRecorder(mic), store), PhraseTrainingAdapter(client))
    }
}

/**
 * Clears the voice training data of every account (the whole [TRAINING_FOLDER], ledgers included) and the installed
 * user model. Both parts always run; when either could not be cleared it throws, so the sign-in that called it is
 * refused and the start-up finish tries again. The folder is removed through [removeFolder] and the installed model
 * through [removeModel] (the user keyword store of the app); a test may give others. Callers name both. A hook that
 * throws a RuntimeException is ignored: both removals still run, and the result is decided only by them.
 */
internal fun clearTrainingData(
    filesDir: File,
    removeFolder: (File) -> Boolean = ::deleteTree,
    removeModel: () -> Boolean = { userKeywordStore(filesDir).remove() },
) {
    try { TrainingClearHook.fire() } catch (hookFailure: RuntimeException) { /* the removals below must run; nothing of the failure is logged */ }
    val folderGone: Boolean = removeFolder(File(filesDir, TRAINING_FOLDER))
    val modelGone: Boolean = removeModel()
    check(folderGone && modelGone) { "the training data was not cleared" }
}

/**
 * The sign-out clear of the installed user model: the recordings stay (they are cleared only by an account change).
 * When the model could not be removed it throws, so the sign-out clear marker stays set and the next start tries again.
 * The model is removed through [removeModel] (the user keyword store of the app); a test may give another.
 */
internal fun removeInstalledModel(filesDir: File, removeModel: () -> Boolean = { userKeywordStore(filesDir).remove() }) {
    check(removeModel()) { "the installed model was not removed" }
}

/** Deletes [file] and what is below it; a link is deleted and never followed. True when nothing is left. */
private fun deleteTree(file: File): Boolean {
    if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory) {
        val entries: Array<File> = file.listFiles() ?: return false
        var clean = true
        for (entry in entries) {
            if (!deleteTree(entry)) clean = false
        }
        if (!clean) return false
    }
    return file.delete() || !file.exists()
}

/** The account id of a stored identity: the id when it is known, null for no record or a record that cannot be read. */
internal fun accountIdOf(identity: PreviousIdentity): Long? = (identity as? PreviousIdentity.Known)?.accountId

/**
 * The real wiring: the app's HTTP transport over the configured address, the training server over it, and the
 * microphone hook around [capture] that uses the take path's own idle calls on [phrase]. [io] runs the server
 * calls and must not be the take worker.
 */
internal fun trainingWiring(
    filesDir: File,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
    accountId: () -> Long?,
    capture: AudioSource,
    phrase: PhraseSendHandler,
    io: Background,
    install: UserModelInstall,
    transport: HttpTransport = JdkHttpTransport(serverUrl),
    takeEnds: TakeEndHandoff? = null,
): TrainingWiring {
    val mic = TrainingMic(capture, { phrase.beforeBegin() }, { phrase.afterTake() }, { phrase.afterTaken() })
    if (takeEnds != null) takeEnds.bind(mic::onTakeEnded)
    return TrainingWiring(
        filesDir = filesDir,
        accountId = accountId,
        server = HttpTrainingServer(transport, addressedSession, { serverUrl().isNotBlank() }),
        mic = mic,
        io = io,
        install = install,
    )
}
