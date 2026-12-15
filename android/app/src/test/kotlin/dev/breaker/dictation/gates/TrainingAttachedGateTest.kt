package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The source pins that attach the training screens to the rest of the app. Each rule reads the real main file with
 * comments and string literal text removed (AppSourceFiles.strip), and is proven on two samples the same rule must
 * answer: a BROKEN sample it refuses (the call moved after the wipe, the call removed) and a QUIET sample it accepts.
 * The call that is pinned is the one the rule reads; a rule that matched no text at all would fail its quiet sample.
 */
class TrainingAttachedGateTest {

    private fun code(path: String): String = AppSourceFiles.strip(AppSourceFiles.mainFile(path)).code

    private fun codeOf(text: String): String = AppSourceFiles.strip(text).code

    /** The clear fires the hook before the training folder is removed; both must be in the body of clearTrainingData. */
    private fun hookRunsBeforeWipe(code: String): Boolean {
        val start: Int = code.indexOf("fun clearTrainingData(")
        if (start < 0) return false
        val body: String = code.substring(start)
        val hook: Int = body.indexOf("TrainingClearHook.fire()")
        val wipe: Int = body.indexOf("removeFolder(")
        return hook >= 0 && wipe >= 0 && hook < wipe
    }

    /** The screens register the hook when the flow is built. */
    private fun screensRegisterHook(code: String): Boolean = code.contains("TrainingClearHook.set")

    /** The registration of the hook ends a running take too: its lambda calls takeEndedByClear before it closes. */
    private fun screensEndTakeOnClear(code: String): Boolean = Regex("TrainingClearHook\\.set\\s*\\{[^}]*takeEndedByClear\\(").containsMatchIn(code)

    /** The launcher passes the Settings training row and its open action to createSettingsView. */
    private fun launcherPassesTraining(code: String): Boolean {
        val at: Int = code.indexOf("createSettingsView(")
        if (at < 0) return false
        val call: String = code.substring(at)
        return call.contains("trainingRow =") && call.contains("onOpenTraining =")
    }

    /** The back press of the settings activity hands back to the training screens when they are shown. */
    private fun backPressHasTraining(code: String): Boolean {
        val start: Int = code.indexOf("override fun onBackPressed()")
        if (start < 0) return false
        val end: Int = code.indexOf("private fun openHistory", start)
        if (end < 0) return false
        return code.substring(start, end).contains("training.back()")
    }

    /** The application class must not name the hook: the two pinned clear calls there stay as they are. */
    private fun appNamesHook(code: String): Boolean = code.contains("TrainingClearHook")

    @Test
    fun `the clear fires the hook before the folder is removed in the real wiring`() {
        val real: String = code("kotlin/dev/breaker/dictation/wiring/TrainingWiring.kt")
        assertTrue("app: clearTrainingData does not fire the hook before it removes the folder", hookRunsBeforeWipe(real))
    }

    @Test
    fun `the hook rule refuses the clear that fires after the wipe and the clear that never fires, and accepts the real order`() {
        val after = codeOf(
            "internal fun clearTrainingData(filesDir: File, removeFolder: (File) -> Boolean, removeModel: () -> Boolean) {\n" +
                "    val folderGone: Boolean = removeFolder(File(filesDir, TRAINING_FOLDER))\n" +
                "    TrainingClearHook.fire()\n" +
                "    val modelGone: Boolean = removeModel()\n" +
                "}\n",
        )
        val removed = codeOf(
            "internal fun clearTrainingData(filesDir: File, removeFolder: (File) -> Boolean, removeModel: () -> Boolean) {\n" +
                "    val folderGone: Boolean = removeFolder(File(filesDir, TRAINING_FOLDER))\n" +
                "    val modelGone: Boolean = removeModel()\n" +
                "}\n",
        )
        val quiet = codeOf(
            "internal fun clearTrainingData(filesDir: File, removeFolder: (File) -> Boolean, removeModel: () -> Boolean) {\n" +
                "    TrainingClearHook.fire()\n" +
                "    val folderGone: Boolean = removeFolder(File(filesDir, TRAINING_FOLDER))\n" +
                "    val modelGone: Boolean = removeModel()\n" +
                "}\n",
        )
        assertFalse("app: the hook rule accepted the hook after the wipe", hookRunsBeforeWipe(after))
        assertFalse("app: the hook rule accepted a clear with no hook", hookRunsBeforeWipe(removed))
        assertTrue("app: the hook rule refused the hook before the wipe", hookRunsBeforeWipe(quiet))
    }

    @Test
    fun `the training screens register the hook in the real screens file`() {
        val real: String = code("kotlin/dev/breaker/dictation/wiring/TrainingScreens.kt")
        assertTrue("app: the training screens do not register the clear hook", screensRegisterHook(real))
    }

    @Test
    fun `the screens rule refuses a screens file with no registration and accepts one that registers`() {
        val removed = codeOf("internal class TrainingScreens {\n    fun open() {\n        flow.open()\n    }\n}\n")
        val quiet = codeOf("internal class TrainingScreens {\n    val flow = lazy {\n        TrainingClearHook.set { wiring.forgetSession() }\n    }\n}\n")
        assertFalse("app: the screens rule accepted a screens file with no registration", screensRegisterHook(removed))
        assertTrue("app: the screens rule refused a registration", screensRegisterHook(quiet))
    }

    @Test
    fun `the training screens end a running take on the clear in the real screens file`() {
        val real: String = code("kotlin/dev/breaker/dictation/wiring/TrainingScreens.kt")
        assertTrue("app: the training screens do not end a running take on the clear", screensEndTakeOnClear(real))
    }

    @Test
    fun `the take rule refuses a registration that does not end the take and accepts one that does`() {
        val removed = codeOf("internal class TrainingScreens {\n    val flow = lazy {\n        TrainingClearHook.set { wiring.forgetSession() }\n    }\n}\n")
        val quiet = codeOf("internal class TrainingScreens {\n    val flow = lazy {\n        TrainingClearHook.set { wiring.forgetSession(); created.takeEndedByClear() }\n    }\n}\n")
        assertFalse("app: the take rule accepted a registration that does not end the take", screensEndTakeOnClear(removed))
        assertTrue("app: the take rule refused a registration that ends the take", screensEndTakeOnClear(quiet))
    }

    @Test
    fun `the launcher passes the training row and its open action to the settings view`() {
        val real: String = code("kotlin/dev/breaker/dictation/host/LauncherEntry.kt")
        assertTrue("app: the launcher does not pass the training row and open action", launcherPassesTraining(real))
    }

    @Test
    fun `the launcher rule refuses a settings call with no training row and accepts the full call`() {
        val removed = codeOf("val view = createSettingsView(activity, refreshing, onOpenTraining = onOpenTraining,)\n")
        val quiet = codeOf("val view = createSettingsView(activity, refreshing, trainingRow = { 0 }, onOpenTraining = onOpenTraining,)\n")
        assertFalse("app: the launcher rule accepted a call with no training row", launcherPassesTraining(removed))
        assertTrue("app: the launcher rule refused the full call", launcherPassesTraining(quiet))
    }

    @Test
    fun `the settings activity hands the back press to the training screens in onBackPressed`() {
        val real: String = code("kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt")
        assertTrue("app: onBackPressed does not hand back to the training screens", backPressHasTraining(real))
    }

    @Test
    fun `the back press rule refuses an onBackPressed with no training branch and accepts one that has it`() {
        val removed = codeOf(
            "    override fun onBackPressed() {\n" +
                "        super.onBackPressed()\n" +
                "    }\n" +
                "    private fun openHistory() {\n" +
                "    }\n",
        )
        val quiet = codeOf(
            "    override fun onBackPressed() {\n" +
                "        when {\n" +
                "            training.isShown() -> training.back()\n" +
                "            else -> super.onBackPressed()\n" +
                "        }\n" +
                "    }\n" +
                "    private fun openHistory() {\n" +
                "    }\n",
        )
        val elsewhere = codeOf(
            "    override fun onBackPressed() {\n" +
                "        super.onBackPressed()\n" +
                "    }\n" +
                "    private fun openHistory() {\n" +
                "        training.back()\n" +
                "    }\n",
        )
        assertFalse("app: the back press rule accepted an onBackPressed with no training branch", backPressHasTraining(removed))
        assertFalse("app: the back press rule accepted a training call that sits in another function", backPressHasTraining(elsewhere))
        assertTrue("app: the back press rule refused the training branch", backPressHasTraining(quiet))
    }

    @Test
    fun `the application class does not name the training clear hook`() {
        val real: String = code("kotlin/dev/breaker/dictation/BreakerApp.kt")
        assertFalse("app: BreakerApp names the training clear hook", appNamesHook(real))
    }

    @Test
    fun `the application rule refuses a class that names the hook and accepts one that does not`() {
        val named = codeOf("class BreakerApp {\n    fun start() {\n        TrainingClearHook.set { }\n    }\n}\n")
        val quiet = codeOf("class BreakerApp {\n    fun start() {\n        val ready = true\n    }\n}\n")
        assertTrue("app: the application rule accepted a class that names the hook", appNamesHook(named))
        assertFalse("app: the application rule refused a class that does not name the hook", appNamesHook(quiet))
    }
}
