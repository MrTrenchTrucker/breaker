package dev.breaker.dictation.gates

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the UpdaterNotifications logic in the app's service file.
 * Each rule holds on the real file and is broken by an edited sample.
 */
internal class UpdaterNotificationsGateTest {

    private val file: String = "service/UpdaterNotifications.kt"

    private class Rule(val name: String, val holds: (Stripped) -> Boolean)
    private class Sample(val rule: String, val old: String, val new: String)

    private val rules: List<Rule> = listOf(
        Rule("POST_CHECKS_ALREADY_TOLD") { stripped ->
            stripped.code.contains("val lastNotified = store.get()") &&
            stripped.code.contains("lastNotified != null && lastNotified == release.version") &&
            stripped.code.contains("lastNotified == release.version) return")
        },
        Rule("POST_CREATES_CHANNEL_AND_NOTIFICATION") { stripped ->
            stripped.code.contains("manager.createNotificationChannel") &&
            stripped.code.contains("Notification.Builder(context, CHANNEL_ID)") &&
            stripped.code.contains("manager.notify(NOTIFICATION_ID, notification.build())")
        },
        Rule("POST_RECORDS_VERSION_AFTER_NOTIFY") { stripped ->
            val idxNotify = stripped.code.indexOf("manager.notify")
            val idxStore = stripped.code.indexOf("store.set(release.version)")
            idxNotify != -1 && idxStore != -1 && idxStore > idxNotify
        },
        Rule("POST_SKIPS_WHEN_DISABLED") { stripped ->
            stripped.code.contains("if (!manager.areNotificationsEnabled()) return")
        },
        Rule("POST_CATCHES_RUNTIME_EXCEPTION") { stripped ->
            stripped.code.contains("catch (e: RuntimeException)")
        },
        Rule("OPEN_LAUNCHER_CREATES_INTENT_WITH_ROUTE_ABOUT") { stripped ->
            stripped.code.contains("Intent(context, SettingsLauncherActivity::class.java)") &&
            stripped.code.contains("NotificationRoute.EXTRA_ROUTE") &&
            stripped.code.contains("NotificationRoute.ROUTE_ABOUT") &&
            stripped.code.contains("PendingIntent.FLAG_IMMUTABLE")
        },
        Rule("TEXT_FOR_MATCHES_SPEC_WORDS") { stripped ->
            stripped.literals.any { it.contains("Version") && it.contains("is available") && it.contains("Tap to install") }
        },
    )

    private val samples: List<Sample> = listOf(
        Sample("POST_CHECKS_ALREADY_TOLD", "lastNotified != null && lastNotified == release.version", "lastNotified != null"),
        Sample("POST_CHECKS_ALREADY_TOLD", "if (lastNotified != null && lastNotified == release.version) return", "// early return removed"),
        Sample("POST_CREATES_CHANNEL_AND_NOTIFICATION", "manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT))", "// channel creation removed"),
        Sample("POST_RECORDS_VERSION_AFTER_NOTIFY", "store.set(release.version)", "// store.set removed"),
        Sample("POST_SKIPS_WHEN_DISABLED", "if (!manager.areNotificationsEnabled()) return", "// disabled check removed"),
        Sample("POST_CATCHES_RUNTIME_EXCEPTION", "catch (e: RuntimeException) {", "catch (e: Exception) {"),
        Sample("OPEN_LAUNCHER_CREATES_INTENT_WITH_ROUTE_ABOUT", "putExtra(NotificationRoute.EXTRA_ROUTE, NotificationRoute.ROUTE_ABOUT)", "putExtra(NotificationRoute.EXTRA_ROUTE, \"about\")"),
        Sample("TEXT_FOR_MATCHES_SPEC_WORDS", "Version \$version is available. Tap to install.", "Version \$version available"),
    )

    private val postCallbackRule: Rule = Rule("APP_UPDATER_PASSES_THE_POST_CALLBACK") { stripped ->
        stripped.code.contains("UpdaterNotifications(app).post(release)")
    }

    private fun strippedOf(file: String, old: String? = null, new: String = ""): Stripped {
        val text: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/" + file)
        val changed: String = if (old == null) text else edit(text, old, new)
        return AppSourceFiles.strip(changed)
    }

    private fun edit(text: String, old: String, new: String): String {
        val first: Int = text.indexOf(old)
        require(first != -1) { "Sample old text not found: $old" }
        require(text.indexOf(old, first + old.length) == -1) { "Sample old text occurs more than once: $old" }
        return text.substring(0, first) + new + text.substring(first + old.length)
    }

    @Test
    fun rulesHoldOnRealFile() {
        val stripped = strippedOf(file)
        for (rule in rules) {
            assertTrue("Rule ${rule.name} must hold on real file", rule.holds(stripped))
        }
    }

    @Test
    fun samplesBreakTheirRule() {
        for (sample in samples) {
            val stripped = strippedOf(file, sample.old, sample.new)
            val rule = rules.first { it.name == sample.rule }
            assertFalse("Sample for ${sample.rule} must break its rule", rule.holds(stripped))
        }
    }

    @Test
    fun appUpdaterPostCallbackHoldsOnRealFileAndSampleBreaksIt() {
        val real = strippedOf("wiring/AppUpdater.kt")
        assertTrue("Rule ${postCallbackRule.name} must hold on real file", postCallbackRule.holds(real))
        val broken = strippedOf("wiring/AppUpdater.kt",
            "onUpdateAvailable = { release -> UpdaterNotifications(app).post(release) },",
            "onUpdateAvailable = { },")
        assertFalse("Sample for ${postCallbackRule.name} must break its rule", postCallbackRule.holds(broken))
    }

    @Test
    fun updaterConfigOnUpdateAvailableHasNoDefaultAndBothDefaultSamplesBreakIt() {
        val configFile: File = File(AppSourceFiles.moduleRoot.parentFile, "modules/updater/src/main/kotlin/dev/breaker/dictation/updater/UpdaterConfig.kt")
        val text: String = configFile.readText(Charsets.UTF_8)
        val needle = "val onUpdateAvailable: (ReleaseInfo) -> Unit,"
        assertTrue("app: UpdaterConfig must declare onUpdateAvailable with no default value", AppSourceFiles.strip(text).code.contains(needle))
        val braceDefault: String = edit(text, needle, "val onUpdateAvailable: (ReleaseInfo) -> Unit = { },")
        assertFalse("app: a { } default on onUpdateAvailable must be refused", AppSourceFiles.strip(braceDefault).code.contains(needle))
        val braceDefaultNoSpace: String = edit(text, needle, "val onUpdateAvailable: (ReleaseInfo) -> Unit = {},")
        assertFalse("app: a {} default on onUpdateAvailable must be refused", AppSourceFiles.strip(braceDefaultNoSpace).code.contains(needle))
    }
}
