package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.training.client.DeleteResult
import dev.breaker.dictation.training.client.TrainingFailure
import dev.breaker.dictation.training.client.TrainingResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The training wiring's deletes: the one call that deletes everything, back to the standard model, the account
 * change clear, and the factory over the real server port. The accounts are in TrainingWiringTest. Typed fakes only;
 * not tried on a phone.
 */
class TrainingWiringDeleteTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val kit by lazy { TrainingWiringKit(tmp.root) }

    private fun factory(
        base: String,
        transport: ScriptedTrainingTransport,
        signedIn: Boolean = true,
    ): TrainingWiring {
        if (!signedIn) kit.account = null
        val handler = PhraseSendHandler(kit.takeWorker, object : MainPost { override fun post(block: () -> Unit) = block() }, NoPhraseStream)
        return trainingWiring(
            filesDir = tmp.root,
            serverUrl = { base },
            addressedSession = kit.supplier(base),
            accountId = { kit.account },
            capture = KitSource(kit.events),
            phrase = handler,
            io = kit.io,
            install = UserModelInstall(kit.takeWorker, kit.slot, {}, {}, { false }),
            transport = transport,
        )
    }

    @Test
    fun `delete everything takes the model out first then deletes the phone and server data`() {
        val w = kit.wiring()
        kit.put(w)
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        assertEquals("app: delete everything ran before a worker took it", emptyList<String>(), kit.events)
        kit.runAll()
        assertEquals("app: the order of the deletes changed", listOf("model remove", "server samples", "server model"), kit.events)
        assertEquals(EverythingDeleted(DeleteResult.Done, UserModelRemoval.REMOVED), answer)
        assertTrue("app: a complete delete does not say complete", checkNotNull(answer).complete)
        assertEquals("app: the samples are still on the phone", emptyList<String>(), kit.store(w).list(PhraseKind.WAKE))
    }

    @Test
    fun `a busy model does not keep the server data and the answer says so`() {
        kit.busy = true
        val w = kit.wiring()
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        kit.runAll()
        assertEquals("app: the busy model stopped the server delete", listOf("server samples", "server model"), kit.events)
        assertEquals(EverythingDeleted(DeleteResult.Done, UserModelRemoval.BUSY), answer)
        assertFalse("app: a busy model counted as complete", checkNotNull(answer).complete)
    }

    @Test
    fun `a server that cannot be reached leaves the delete owed and the answer not complete`() {
        kit.server.samples = TrainingResult.Network
        val w = kit.wiring()
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        kit.runAll()
        assertEquals(EverythingDeleted(DeleteResult.ServerDeletePending(TrainingFailure.NETWORK), UserModelRemoval.REMOVED), answer)
        assertFalse(checkNotNull(answer).complete)
        assertTrue("app: the owed delete was not kept", kit.store(w).serverDeletePending())
    }

    @Test
    fun `a model that cannot be removed is reported even when the server data went`() {
        kit.slot.removed = false
        val w = kit.wiring()
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        kit.runAll()
        assertEquals(EverythingDeleted(DeleteResult.Done, UserModelRemoval.FAILED), answer)
    }

    @Test
    fun `with nobody signed in delete everything removes only the model and calls no server`() {
        kit.account = null
        val w = kit.wiring()
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        kit.runAll()
        assertEquals("app: a server was called with nobody signed in", listOf("model remove"), kit.events)
        assertEquals(EverythingDeleted(null, UserModelRemoval.REMOVED), answer)
        assertFalse(checkNotNull(answer).complete)
    }

    // The rig flips the account without the folder clear that a real change runs; in the real flow a mark written before the change is lost with that folder.
    @Test
    fun `an account change between the call and the model coming out leaves the new account's data alone`() {
        val w = kit.wiring()
        kit.put(w)
        kit.account = 8L
        val newAccountSample = kit.put(w)
        kit.account = 7L
        w.deleteEverything { }
        kit.account = 8L
        kit.runAll()
        assertEquals("app: the new account's samples were changed by the old account's delete", listOf(newAccountSample), kit.store(w).list(PhraseKind.WAKE))
        kit.account = 7L
        assertEquals("app: the account that asked to delete still has samples after its delete", emptyList<String>(), kit.store(w).list(PhraseKind.WAKE))
        assertTrue("app: the owed server delete was not kept in the ledger of the account that asked", kit.store(w).serverDeletePending())
        assertEquals("app: the old account's server delete was sent under the new account's session, which must not happen", listOf("model remove"), kit.events)
    }

    @Test
    fun `back to default removes only the model and keeps the recordings`() {
        val w = kit.wiring()
        val id = kit.put(w)
        var answer: UserModelRemoval? = null
        w.backToDefault { answer = it }
        kit.runAll()
        assertEquals("app: back to default called the server or did more than remove", listOf("model remove"), kit.events)
        assertEquals(UserModelRemoval.REMOVED, answer)
        assertEquals("app: back to default deleted a recording", listOf(id), kit.store(w).list(PhraseKind.WAKE))
    }

    @Test
    fun `the account change clear drops the held parts and clears every account and the model`() {
        val w = kit.wiring()
        val held = checkNotNull(w.session())
        kit.put(w)
        kit.account = 8L
        kit.put(w)
        val installed = userKeywordStore(tmp.root).directory()
        installed.mkdirs()
        File(installed, "leftover").writeText("x")
        w.clearForAccountChange()
        assertFalse("app: a training folder was left behind", File(tmp.root, TRAINING_FOLDER).exists())
        assertFalse("app: the installed model was not removed by the account change clear", installed.exists())
        kit.account = 7L
        assertNotSame("app: the held parts survived the clear", held, w.session())
        assertEquals("app: the account kept samples after the clear", emptyList<String>(), kit.store(w).list(PhraseKind.WAKE))
    }

    @Test
    fun `the real factory sends the two delete calls with the bearer of the signed in account`() {
        val transport = ScriptedTrainingTransport()
        transport.reply = BytesReply(204, ByteArray(0))
        val w = factory("https://server.example", transport)
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        kit.runAll()
        assertEquals(EverythingDeleted(DeleteResult.Done, UserModelRemoval.REMOVED), answer)
        assertEquals(
            "app: the two delete calls are not the contract's",
            listOf("https://server.example/v1/training/samples", "https://server.example/v1/training/model"),
            transport.sent.map { it.url },
        )
        assertTrue("app: a delete was not a DELETE", transport.sent.all { it.method == CallMethod.DELETE })
        assertTrue("app: the bearer is not the signed in account's", transport.sent.all { it.headers == listOf("Authorization" to "Bearer token-7") })
    }

    @Test
    fun `the real factory with no server address answers no server and sends nothing`() {
        val transport = ScriptedTrainingTransport()
        val w = factory("", transport)
        var answer: EverythingDeleted? = null
        w.deleteEverything { answer = it }
        kit.runAll()
        assertEquals("app: a call was sent with no server address", emptyList<Any>(), transport.sent)
        assertEquals(DeleteResult.ServerDeletePending(TrainingFailure.NO_SERVER), checkNotNull(answer).training)
    }

    @Test
    fun `the real factory finds the account and deletes its samples even when no server session can be addressed`() {
        val transport = ScriptedTrainingTransport()
        val w = factory("https://server.example", transport)
        val id = kit.put(w)
        kit.account = 7L
        val unaddressed = trainingWiring(
            filesDir = tmp.root,
            serverUrl = { "https://server.example" },
            addressedSession = { null },
            accountId = { kit.account },
            capture = KitSource(kit.events),
            phrase = PhraseSendHandler(kit.takeWorker, object : MainPost { override fun post(block: () -> Unit) = block() }, NoPhraseStream),
            io = kit.io,
            install = UserModelInstall(kit.takeWorker, kit.slot, {}, {}, { false }),
            transport = transport,
        )
        assertEquals("app: the account's samples were not found without a server session", listOf(id), kit.store(unaddressed).list(PhraseKind.WAKE))
        var answer: EverythingDeleted? = null
        unaddressed.deleteEverything { answer = it }
        kit.runAll()
        assertEquals("app: the samples survived a delete without a server session", emptyList<String>(), kit.store(unaddressed).list(PhraseKind.WAKE))
        assertEquals(DeleteResult.ServerDeletePending(TrainingFailure.NOT_SIGNED_IN), checkNotNull(answer).training)
        assertEquals("app: a call was sent without a server session", emptyList<Any>(), transport.sent)
    }
}
