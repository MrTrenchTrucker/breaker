package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.training.client.StartResult
import dev.breaker.dictation.training.client.TrainingFailure
import dev.breaker.dictation.training.client.TrainingServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The real wiring over the kit's account, workers and install. The two things the account binding must do end to end:
 * a client of one account sends nothing once the account has flipped, and the delete that the flip refused is sent by
 * the owner's next training start. Typed fakes only; not tried on a phone.
 */
class TrainingWiringAccountBoundTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val kit by lazy { TrainingWiringKit(tmp.root) }

    private var counter: Int = 0

    private fun wiringOver(server: TrainingServer): TrainingWiring = TrainingWiring(
        filesDir = tmp.root,
        accountId = { kit.account },
        server = server,
        mic = TrainingMic(KitSource(kit.events), {}, {}, {}),
        io = kit.io,
        install = UserModelInstall(kit.takeWorker, kit.slot, {}, {}, { false }),
        ids = { IdSource { "s${counter++}" } },
        wav = { object : WavEncoder {
            override fun encode(pcm: FloatArray): ByteArray = ByteArray(3)
        } },
    )

    @Test
    fun `a start of account 7 after the account flips to 8 sends nothing to the server`() {
        val server = CountingTrainingServer()
        val w = wiringOver(server)
        repeat(10) {
            kit.put(w, PhraseKind.WAKE)
            kit.put(w, PhraseKind.SEND)
        }
        val client7 = checkNotNull(w.session()).client
        kit.account = 8L
        assertEquals("app: the start of account 7 was not refused after the account flipped", StartResult.NotOffered(TrainingFailure.NOT_SIGNED_IN), client7.startTraining())
        assertEquals("app: the start of account 7 reached the server after the account flipped", emptyList<String>(), server.calls)
    }

    // The rig flips the account without the folder clear that a real change runs; in the real flow a mark written before the change is lost with that folder.
    @Test
    fun `the owner's next training start sends the delete that the account change refused`() {
        val w = kit.wiring()
        kit.put(w)
        w.deleteEverything { }
        kit.account = 8L
        kit.runAll()
        assertEquals("app: the account change sent the old account's delete", listOf("model remove"), kit.events)
        kit.account = 7L
        kit.events.clear()
        val answer: StartResult = checkNotNull(w.session()).client.startTraining()
        assertEquals("app: the owner's next start did not send the owed delete first", listOf("server samples", "server model"), kit.events)
        assertEquals("app: the owner's next start did not go on to the sample count", StartResult.TooFewSamples(PhraseKind.WAKE, 0, 10), answer)
    }
}
