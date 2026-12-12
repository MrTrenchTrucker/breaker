package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.Pcm16WavEncoder
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.port.PhraseTraining
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.training.client.PhraseTrainingAdapter
import dev.breaker.dictation.training.client.SampleStore
import dev.breaker.dictation.training.client.TrainingClient
import java.io.File

/**
 * The voice phrase training parts of the app (ADR-051, training option A). Nothing holds one yet: the
 * training screen will build one per process with [trainingComponent], from the composition root's files
 * directory, `serverUrl` and `addressedSession`. The composition root stays unchanged (its file is at the
 * layout gate's 300-line cap).
 *
 * The samples live in the app-private folder [TRAINING_FOLDER] under the files directory (the manifest has
 * allowBackup=false); their ids come from [UuidIdSource] and the WAV from the same [Pcm16WavEncoder] as a
 * dictation take. The client talks to the configured server through [TrainingHttpServer] with one addressed
 * session per call. Building this component writes no file and sends nothing: the client uploads only when
 * [TrainingClient.startTraining] is called, and no screen calls it yet (the training screen waits for the
 * owner's approval of its words, ADR-051 H). The recorder is not built here: it needs the microphone, which
 * the training screen will hand it. The checked model is not installed: that is ADR-051 E, not built.
 */
internal class TrainingComponent(
    filesDir: File,
    transport: HttpTransport,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
) {
    /** The sample store under [TRAINING_FOLDER]. */
    val store: SampleStore = SampleStore(File(filesDir, TRAINING_FOLDER), UuidIdSource(), Pcm16WavEncoder())

    /** The client: start, poll, fetch the checked model, delete all. */
    val client: TrainingClient = TrainingClient(store, TrainingHttpServer(transport, serverUrl, addressedSession))

    /** Core's port over the client: it gives only a model that passed every check. */
    val phraseTraining: PhraseTraining = PhraseTrainingAdapter(client)

    companion object {
        /** The folder of the samples and their ledger, below the files directory. */
        const val TRAINING_FOLDER: String = "training"
    }
}

/** The real component: the app's [JdkHttpTransport] over the configured address. */
internal fun trainingComponent(filesDir: File, serverUrl: () -> String, addressedSession: () -> AddressedSession?): TrainingComponent =
    TrainingComponent(filesDir, JdkHttpTransport(serverUrl), serverUrl, addressedSession)
