package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.stt.ondevice.UserInstall
import dev.breaker.dictation.stt.ondevice.UserKeywordReason
import dev.breaker.dictation.stt.ondevice.UserKeywordStore
import java.io.File

/** What one install of the user keyword model ended as. No text and no path is carried. */
internal sealed class UserModelInstallResult {
    /** The model is installed; [unchanged] is true when the same model already was and nothing was written. */
    data class Installed(val unchanged: Boolean) : UserModelInstallResult()

    /** The store refused the model for [reason]; the previous model, if any, is untouched. */
    data class Refused(val reason: UserKeywordReason) : UserModelInstallResult()

    /** The install could not finish; [reason] is null when the store threw instead of answering. */
    data class Failed(val reason: UserKeywordReason?) : UserModelInstallResult()

    /** A take was running, so nothing was touched. */
    data object Busy : UserModelInstallResult()
}

/** What one removal of the user keyword model ended as. */
internal enum class UserModelRemoval { REMOVED, FAILED, BUSY }

/** The user keyword model of the phone as the install bridge sees it: put one in, take it out. */
internal interface UserKeywordSlot {
    /** Installs [model]; answers the store's own result. */
    fun install(model: TrainedPhraseModel): UserInstall

    /** Removes the installed model and every leftover; true when all of it is gone. */
    fun remove(): Boolean
}

/** The slot over the real store of the app. */
internal class StoreUserKeywordSlot(private val store: UserKeywordStore) : UserKeywordSlot {
    override fun install(model: TrainedPhraseModel): UserInstall = store.install(model)

    override fun remove(): Boolean = store.remove()
}

/**
 * Puts a verified user keyword model in its folder, or takes it out, on the take worker.
 *
 * Both calls run their work as one block of [background], the worker the takes run on, so an install never runs
 * beside a begin, a cancel or a finish. Around the work, [pauseIdle] lets idle listening go of the microphone and
 * stops its detector, the way a take's begin does, and [resumeIdle] is always called afterwards, also when the store
 * throws, so idle listening is checked again. The next stream then reads the folder as it is. [busy] is asked first:
 * while it answers true nothing is touched and the answer is Busy. [done] is called on the worker with the answer;
 * the caller moves it to the main thread when it needs to.
 *
 * Nothing here is a sign-out hook, downloads anything or shows anything. No caller exists yet: the flow that fetches
 * a model hands it here.
 */
internal class UserModelInstall(
    private val background: Background,
    private val slot: UserKeywordSlot,
    private val pauseIdle: () -> Unit,
    private val resumeIdle: () -> Unit,
    private val busy: () -> Boolean = { false },
) {

    /** Installs [model] and calls [done] with the answer. When [busy] throws nothing is touched and the answer is Failed. */
    fun install(model: TrainedPhraseModel, done: (UserModelInstallResult) -> Unit) {
        background.submit { done(installNow(model)) }
    }

    /** Removes the installed model and calls [done] with the answer. When [busy] throws nothing is touched and the answer is Failed. */
    fun remove(done: (UserModelRemoval) -> Unit) {
        background.submit { done(removeNow()) }
    }

    private fun installNow(model: TrainedPhraseModel): UserModelInstallResult {
        val takeRuns: Boolean = try { busy() } catch (e: Exception) { return UserModelInstallResult.Failed(null) }
        if (takeRuns) return UserModelInstallResult.Busy
        return try {
            pauseIdle()
            when (val answer: UserInstall = slot.install(model)) {
                is UserInstall.Installed -> UserModelInstallResult.Installed(answer.unchanged)
                is UserInstall.Refused -> UserModelInstallResult.Refused(answer.reason)
                is UserInstall.Failed -> UserModelInstallResult.Failed(answer.reason)
            }
        } catch (e: Exception) {
            UserModelInstallResult.Failed(null)
        } finally {
            resume()
        }
    }

    private fun removeNow(): UserModelRemoval {
        val takeRuns: Boolean = try { busy() } catch (e: Exception) { return UserModelRemoval.FAILED }
        if (takeRuns) return UserModelRemoval.BUSY
        return try {
            pauseIdle()
            if (slot.remove()) UserModelRemoval.REMOVED else UserModelRemoval.FAILED
        } catch (e: Exception) {
            UserModelRemoval.FAILED
        } finally {
            resume()
        }
    }

    private fun resume() {
        try {
            resumeIdle()
        } catch (e: Exception) {
            // idle listening is checked again by the next nudge; the answer of the install stands
        }
    }
}

/**
 * The install bridge of the app over the take worker [background], the phrase handler [phrase] and the private files
 * folder [filesDir]. The store is the one the keyword source reads, made by [userKeywordStore], so a model installed
 * here is the one the next stream loads. [busy] answers true while a take runs.
 */
internal fun userModelInstallFor(
    background: Background,
    phrase: PhraseSendHandler,
    filesDir: File,
    busy: () -> Boolean = { false },
): UserModelInstall = UserModelInstall(
    background,
    StoreUserKeywordSlot(userKeywordStore(filesDir)),
    { phrase.beforeBegin() },
    { phrase.afterTake() },
    busy,
)
