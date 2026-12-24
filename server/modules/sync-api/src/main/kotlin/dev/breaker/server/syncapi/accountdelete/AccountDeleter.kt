package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.UsernameRules
import dev.breaker.server.syncapi.tokens.TokenStore
import java.time.Duration
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val logger: Logger = Logger.getLogger("dev.breaker.server.syncapi.accountdelete")

private val ACCOUNT_DELETE_SWEEP_INTERVAL: Duration = Duration.ofMinutes(5)

/** How one delete ended. */
internal sealed interface DeleteOutcome {
    data object NotAdmin : DeleteOutcome
    data object NotFound : DeleteOutcome
    data object OwnAccount : DeleteOutcome
    data object IsAdmin : DeleteOutcome
    data object TrainingOff : DeleteOutcome
    data object SpeechQueueUnavailable : DeleteOutcome
    data object TrainingUnavailable : DeleteOutcome
    data object ServerPartsUnavailable : DeleteOutcome
    data object Unavailable : DeleteOutcome
    data object Finishing : DeleteOutcome
    data object Deleted : DeleteOutcome
}

private data class Answers(val speech: Boolean, val training: Boolean) {
    val all: Boolean get() = speech && training
}

/**
 * Deletes an account on every server part, in an order in which no crash leaves something that nothing
 * will remove: the parts erase while the account is still there, the account goes, and the parts are told
 * a second time that it is gone for good, which catches an upload already under way. A note in the
 * database stays until that second round is done and the write-ahead log holds no copy of the old rows.
 */
internal class AccountDeleter(
    private val store: AccountDeleteStore,
    private val trainingPart: TrainingPart,
    private val speech: PartEraser,
    private val training: PartEraser,
    private val look: OneTry,
    private val adminName: suspend (Long) -> String?,
) {
    /** Runs to its end even when the caller goes away, so that a delete is never left half done by that. */
    suspend fun delete(callerAccountId: Long, username: String): DeleteOutcome {
        if (!UsernameRules.isValid(username)) return DeleteOutcome.NotFound
        val folded = UsernameRules.fold(username)
        return withContext(NonCancellable) {
            try {
                run(callerAccountId, folded)
            } catch (_: Exception) {
                DeleteOutcome.Unavailable
            }
        }
    }

    /** Tries the second round again for every account that still owes it. */
    suspend fun finishLeftovers() {
        for (accountId in store.unfinished()) finish(accountId, tried = null)
    }

    private suspend fun run(callerAccountId: Long, folded: String): DeleteOutcome {
        var tried: Tried? = null
        if (trainingPart is TrainingPart.NeverUsed) {
            // Before anything is ended: a refusal here signs nobody out.
            val accountId = when (val seen = store.begin(folded, callerAccountId, false, signOut = false)) {
                is BeginResult.Refused -> return seen.outcome
                is BeginResult.Ready -> seen.accountId
            }
            tried = look.tryErase(accountId, gone = false)
            if (tried == Tried.REFUSED) return DeleteOutcome.TrainingOff
        }
        val begun = store.begin(folded, callerAccountId, trainingPart == TrainingPart.NotKnown)
        val accountId = when (begun) {
            is BeginResult.Refused -> return begun.outcome
            is BeginResult.Ready -> begun.accountId
        }
        val first = ask(accountId, gone = false, tried)
        if (!first.all) {
            return when {
                first.speech -> DeleteOutcome.TrainingUnavailable
                first.training -> DeleteOutcome.SpeechQueueUnavailable
                else -> DeleteOutcome.ServerPartsUnavailable
            }
        }
        store.delete(folded, accountId, callerAccountId)?.let { return it }
        log(callerAccountId, accountId)
        return if (finish(accountId, tried)) DeleteOutcome.Deleted else DeleteOutcome.Finishing
    }

    // The account is gone at this point, so no failure here may turn into an error answer: the note stays instead.
    private suspend fun finish(accountId: Long, tried: Tried?): Boolean =
        try {
            val emptied = store.emptyLog()
            val second = ask(accountId, gone = true, tried)
            val done = emptied && second.all
            if (done) store.finished(accountId)
            done
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }

    private suspend fun ask(accountId: Long, gone: Boolean, tried: Tried?): Answers = coroutineScope {
        val speechAnswer = async { speech.erase(accountId, gone) }
        val trainingAnswer = async {
            when (trainingPart) {
                is TrainingPart.On -> training.erase(accountId, gone)
                // The try before the sign-out stands for the first round. Where it found nobody, the same delete
                // does not try again; the sweep has no first try and makes its own.
                is TrainingPart.NeverUsed ->
                    !gone || tried == Tried.NOBODY || look.tryErase(accountId, gone = true) != Tried.REFUSED
                TrainingPart.NotKnown -> false
            }
        }
        Answers(speechAnswer.await(), trainingAnswer.await())
    }

    // Not the deleted name: the log outlives the account.
    private suspend fun log(callerAccountId: Long, accountId: Long) {
        val admin = try {
            adminName(callerAccountId)
        } catch (_: Exception) {
            null
        }
        logger.info("sync-api: admin ${admin ?: "unknown"} deleted account $accountId")
    }
}

/** The deleter as the server runs it. */
internal fun accountDeleter(
    env: Map<String, String>,
    accountStore: AccountStore,
    tokenStore: TokenStore,
    serviceKey: String,
): AccountDeleter {
    val config = AccountDeleteConfig.fromEnv(env)
    val trainingUrl = (config.training as? TrainingPart.On)?.eraseUrl
    return AccountDeleter(
        AccountDeleteStore(accountStore, tokenStore),
        config.training,
        EraseClient(config.whisperEraseUrl, serviceKey),
        EraseClient(trainingUrl, serviceKey),
        TrainingTry((config.training as? TrainingPart.NeverUsed)?.eraseUrl, serviceKey),
    ) { tokenStore.usernameOf(it) }
}

/** Finishes left-over deletes at the start and then every [interval], until cancelled. */
internal suspend fun runAccountDeleteSweep(
    deleter: AccountDeleter,
    interval: Duration = ACCOUNT_DELETE_SWEEP_INTERVAL,
    pause: suspend (Duration) -> Unit = { delay(it.toMillis()) },
) {
    while (true) {
        try {
            deleter.finishLeftovers()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            logger.warning("sync-api: finishing deleted accounts failed, it is tried again")
        }
        pause(interval)
    }
}
