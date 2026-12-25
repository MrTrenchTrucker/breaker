package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the app wiring that no JVM test can run, because it lives in an Android class or behind a
 * lambda nothing calls: how BreakerApp hands the history to the root and builds the microphone
 * service controller, the switch and the tile host, the one state observer that keeps them in step
 * with the service, when the launcher activity switches the service on (only through the switch,
 * which does not arm after a switch-off the user chose), what the root's never-armed controller
 * answers, and where the server address comes from (EffectiveAddress.kt). The gate reads the real
 * BreakerApp.kt, SettingsLauncherActivity.kt, BreakerCompositionRoot.kt and EffectiveAddress.kt
 * with comments and literal text removed by the shared scanner. Each rule holds on the real file,
 * is broken by at least two edited samples, and stays quiet on harmless edits; an edit whose
 * target text is missing fails by name, so a sample cannot go quiet by a typo.
 */
internal class AppWiringGateTest {

    private val app: String = "kotlin/dev/breaker/dictation/BreakerApp.kt"
    private val activity: String = "kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt"
    private val root: String = "kotlin/dev/breaker/dictation/BreakerCompositionRoot.kt"
    private val address: String = "kotlin/dev/breaker/dictation/EffectiveAddress.kt"
    private val host: String = "kotlin/dev/breaker/dictation/host/TileHost.kt"

    /** The pattern must match the code of [file] exactly [times] times. */
    internal class Rule(val name: String, val file: String, val pattern: String, val times: Int = 1) {
        fun holds(code: String): Boolean = Regex(pattern).findAll(code).count() == times
    }

    /** An edit of [file] (old text to new text) that must break the rule named [rule]. */
    private class Sample(val rule: String, val file: String, val old: String, val new: String)

    /** An edit of [file] that leaves everything a rule reads as it was. */
    internal class Quiet(val file: String, val old: String, val new: String)

    internal val rules: List<Rule> = listOf(
        Rule("HISTORY_HANDED_AS_SUPPLIER", app, """\bBreakerCompositionRoot\s*\(\s*filesDir\s*=\s*filesDir\s*,\s*history\s*=\s*\{\s*historyStore\s*\}\s*,\s*serviceController\s*=\s*dictationServiceController\s*,\s*committer\s*=\s*textCommitter\s*,\s*micSource\s*=\s*realMicSource\s*,\s*background\s*=\s*OneShotBackground\s*\(\s*\)\s*,?\s*\)"""),
        Rule("CONTROLLER_BUILT_FROM_ANDROID_ADAPTERS", app, """\bDictationServiceController\s*\(\s*AndroidMicPermission\s*\(\s*applicationContext\s*\)\s*,\s*AndroidServiceLauncher\s*\(\s*applicationContext\s*\)\s*,?\s*\)"""),
        Rule("CONTROLLER_IS_BUILT_LAZILY", app, """\bval\s+dictationServiceController\s*:\s*DictationServiceController\s+by\s+lazy\s*\{"""),
        Rule("PURGE_SCOPE_FROM_FACTORY", app, """\bval\s+purgeScope\s*=\s*createPurgeScope\s*\(\s*\)(?!\s*[.(])"""),
        Rule("PURGE_SCHEDULED_ON_PURGE_SCOPE", app, """\bscheduleAppStartPurge\s*\(\s*purgeScope\s*,"""),
        Rule("PURGE_CALLS_PURGE_EXPIRED", app, """\bpurge\s*=\s*\{\s*history\s*\.\s*purgeExpired\s*\(\s*\)\s*\}"""),
        Rule("ONCREATE_CALLS_SUPER_THEN_PURGE", app, """\boverride\s+fun\s+onCreate\s*\(\s*\)\s*\{\s*super\s*\.\s*onCreate\s*\(\s*\)\s*scheduleAppStartPurge\s*\("""),
        Rule("NO_OWN_SCOPE_IN_APP", app, """\bDispatchers\b|\bCoroutineScope\s*\(""", times = 0),
        Rule("SWITCH_IS_OVER_THE_CONTROLLER_AND_THE_OFF_FILE", app, """\bval\s+armedSwitch\s*:\s*ArmedSwitch\s+by\s+lazy\s*\{\s*ArmedSwitch\s*\(\s*dictationServiceController\s*,\s*FileOffStore\s*\(\s*File\s*\(\s*filesDir\s*,\s*""\s*\)\s*\)\s*\)\s*\}"""),
        Rule("TILE_HOST_IS_LAZY_OVER_THE_ROOT", app, """\bval\s+tileHost\s*:\s*TileHost\s+by\s+lazy\s*\{\s*TileHost\s*\(\s*applicationContext\s*,\s*compositionRoot\s*,\s*armedSwitch\s*::\s*isOn\s*,?\s*\)\s*\}"""),
        Rule("OBSERVER_IS_SET_ONCE", app, """\bsetStateObserver\b"""),
        Rule("OBSERVER_IS_SET_IN_ONCREATE_AFTER_THE_PURGE", app, """\boverride\s+fun\s+onCreate\s*\(\s*\)\s*\{\s*super\s*\.\s*onCreate\s*\(\s*\)\s*scheduleAppStartPurge\s*\([\s\S]*?\)\s*dictationServiceController\s*\.\s*setStateObserver\s*\{"""),
        Rule("OBSERVER_FEEDS_THE_SWITCH", app, """\bsetStateObserver\s*\{\s*armed\s*,\s*reason\s*->\s*armedSwitch\s*\.\s*onStateChanged\s*\(\s*armed\s*,\s*reason\s*\)"""),
        Rule("OBSERVER_THEN_FEEDS_THE_TILE", app, """\barmedSwitch\s*\.\s*onStateChanged\s*\(\s*armed\s*,\s*reason\s*\)\s*tileHost\s*\.\s*onArmedChanged\s*\(\s*armed\s*\)\s*\}"""),
        Rule("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, """\boverride\s+fun\s+onStart\s*\(\s*\)\s*\{\s*super\s*\.\s*onStart\s*\(\s*\)\s*val\s+app\s*=\s*applicationContext\s+as\s+BreakerApp\s+val\s+launch\s*=\s*intent\s+iconLaunch\s*\.\s*onStart\s*\(\s*isIconLaunch\s*\(\s*launch\s*\?\s*\.\s*action\s*,\s*launch\s*\?\s*\.\s*categories\s*\.\s*orEmpty\s*\(\s*\)\s*,\s*launch\s*\?\s*\.\s*getStringExtra\s*\(\s*NotificationRoute\s*\.\s*EXTRA_ROUTE\s*\)\s*\)\s*,\s*\{\s*app\s*\.\s*armedSwitch\s*\.\s*switchOn\s*\(\s*\)\s*\}\s*,\s*\{\s*app\s*\.\s*armedSwitch\s*\.\s*armAtStart\s*\(\s*\)\s*\}\s*,\s*\{\s*sentence\s*->\s*pendingRefusal\s*=\s*sentence\s*\}\s*,?\s*\)\s*app\s*\.\s*tileHost\s*\.\s*onLauncherVisible\s*\(\s*\)\s*\}"""),
        Rule("ACTIVITY_REACHES_THE_TILE_HOST_ONLY_TO_DOWNLOAD_SHOW_AGAIN_AND_SET_THE_DOWNLOAD_LISTENER", activity, """\btileHost\s*\.\s*(?!requestDownload\b|onLauncherVisible\b|setDownloadListener\b|takeWorker\b|takeOwner\b|micBusy\b|keptOffer\b|downloadingModelId\b|deleteModel\b|setDeleteListener\b|useModel\b|recordReady\s*\.\s*refusal\s*\(|removeHomeLevelSink\s*\(|onWakeSwitchChanged\b|onSensitivityChanged\b|wake\b)\w+""", times = 0),
        Rule("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, """\bcreateSettingsView\s*\(\s*activity\s*,\s*refreshing\s*,\s*modelReady\s*=\s*\{\s*modelReady\s*\.\s*isReady\s*\(\s*\)\s*\}\s*,\s*downloadLine\s*=\s*downloadLine\s*,\s*onThemeChanged\s*=\s*dev\s*\.\s*breaker\s*\.\s*dictation\s*\.\s*wiring\s*\.\s*repaintOnThemeChange\s*\(\s*activity\s*,\s*app\s*\.\s*settingsStore\s*\)\s*,\s*onDownloadModel\s*=\s*\{\s*app\s*\.\s*tileHost\s*\.\s*requestDownload\s*\(\s*\)\s*\}\s*,\s*sessionLive\s*=\s*\{\s*app\s*\.\s*compositionRoot\s*\.\s*sessionLive\s*\.\s*liveNow\s*\(\s*\)\s*\}\s*,\s*onSignIn\s*=\s*onSignIn\s*,\s*serverAddressStatus\s*=\s*\{[^}]*\}\s*,\s*offeredModels\s*=\s*\{\s*offeredSpeechModels\s*\(\s*\)\s*\}\s*,\s*installedModel\s*=\s*\{\s*id\s*->\s*modelReady\s*\.\s*isReadyFor\s*\(\s*id\s*\)\s*\}\s*,\s*downloadingModelId\s*=\s*\{\s*app\s*\.\s*tileHost\s*\.\s*downloadingModelId\s*\(\s*\)\s*\}\s*,\s*onDownloadModelId\s*=\s*\{\s*id\s*->\s*app\s*\.\s*tileHost\s*\.\s*requestDownload\s*\(\s*id\s*,\s*selectOnDoneUnlessInUseReady\s*\(\s*modelSelectWriterFor\s*\(\s*app\s*\.\s*settingsStore\s*,\s*app\s*\.\s*compositionRoot\s*\.\s*modelStore\s*\)\s*,\s*modelReady\s*::\s*isReady\s*,\s*app\s*\.\s*sessionSync\s*::\s*redrawHome\s*\)\s*\)\s*\}\s*,\s*onDeleteModel\s*=\s*\{\s*id\s*->\s*app\s*\.\s*tileHost\s*\.\s*deleteModel\s*\(\s*id\s*\)\s*\}\s*,\s*onUseModel\s*=\s*\{\s*id\s*->\s*app\s*\.\s*tileHost\s*\.\s*useModel\s*\(\s*id\s*\)\s*\}\s*,?\s*(?:trainingRow\s*=\s*\{\s*dev\s*\.\s*breaker\s*\.\s*dictation\s*\.\s*wiring\s*\.\s*trainingRowFor\s*\(\s*app\s*\)\s*\}\s*,?\s*onOpenTraining\s*=\s*onOpenTraining\s*,?\s*)?\)"""),
        Rule("ARM_AT_START_IS_CALLED_ONCE", activity, """\barmAtStart\s*\("""),
        Rule("SWITCH_IS_REACHED_IN_THE_TWO_BRANCHES_AND_BY_THE_HOME_ADAPTER", activity, """\barmedSwitch\b""", times = 4),
        Rule("SWITCH_ON_IS_CALLED_ONCE", activity, """\bswitchOn\s*\("""),
        Rule("NO_UNCONDITIONAL_ARM_IN_THE_ACTIVITY", activity, """\barm\s*\(""", times = 0),
        Rule("CONTROLLER_IS_NOT_REACHED_BY_THE_ACTIVITY", activity, """\bdictationServiceController\b""", times = 0),
        Rule("NEVER_ARMED_PERMISSION_IS_OFF", root, """\bpermission\s*=\s*MicPermission\s*\{\s*false\s*\}"""),
        Rule("NEVER_ARMED_LAUNCH_REFUSES", root, """\boverride\s+fun\s+launch\s*\(\s*\)\s*:\s*LaunchResult\s*=\s*LaunchResult\s*\.\s*Refused\b"""),
        Rule("THREE_ARGUMENT_CONSTRUCTOR_NEVER_ARMED", root, """\bthis\s*\(\s*filesDir\s*,\s*historyStore\s*,\s*neverArmedController\s*\(\s*\)\s*,\s*committer\s*,\s*serverEngineFactory\s*=\s*serverEngineFactory\s*,?\s*\)"""),
        Rule("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, """\bthis\s*\(\s*filesDir\s*,\s*LazyHistoryStore\s*\(\s*history\s*\)\s*,\s*serviceController\s*,\s*committer\s*,\s*micSource\s*,\s*serverEngineFactory\s*,\s*background\s*=\s*background\s*\)"""),
        Rule("SERVER_ADDRESS_IS_THE_SAVED_ONE", address, """\bval\s*serverUrl\s*:\s*\(\)\s*->\s*String\s*=\s*\{\s*effectiveServerUrl\s*\(\s*settingsStore\s*\.\s*load\s*\(\s*\)\s*\)\s*\{\s*address\s*->\s*probe\s*\.\s*cachedAnswer\s*\(\s*address\s*\)\s*==\s*true\s*\}\s*\}[\s\S]*?\bserverUrlProvider\s*=\s*serverUrl\s*,"""),
        Rule("COMPONENT_GETS_ROOT_HISTORY", root, """\bhistory\s*=\s*historyStore(?=\s*,)"""),
        Rule("COMPONENT_GETS_SERVICE_CONTROLLER", root, """\bcontroller\s*=\s*serviceController(?=\s*[,)])"""),
        Rule("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER", activity, """\boverride\s+fun\s+onResume\s*\(\s*\)\s*\{\s*super\s*\.\s*onResume\s*\(\s*\)\s*val\s+app\s*=\s*applicationContext\s+as\s+BreakerApp\s+app\s*\.\s*tileHost\s*\.\s*setDownloadListener\s*\(\s*this\s*\)\s*"""),
        Rule("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER_AND_REFRESHES", activity, """\boverride\s+fun\s+onResume\s*\(\s*\)\s*\{\s*super\s*\.\s*onResume\s*\(\s*\)\s*val\s+app\s*=\s*applicationContext\s+as\s+BreakerApp\s+app\s*\.\s*tileHost\s*\.\s*setDownloadListener\s*\(\s*this\s*\)[\s\S]*?\bsettingsShown\s*->\s*downloadControlOf\s*\(\s*false\s*,\s*firstRunView\s*,\s*settingsView\s*\)\s*\?\.\s*refresh\s*\(\s*\)"""),
        Rule("ONPAUSE_CLEARS_THE_DOWNLOAD_LISTENER", activity, """\boverride\s+fun\s+onPause\s*\(\s*\)\s*\{\s*super\s*\.\s*onPause\s*\(\s*\)\s*val\s+app\s*=\s*applicationContext\s+as\s+BreakerApp\s+app\s*\.\s*tileHost\s*\.\s*setDownloadListener\s*\(\s*null\s*\)\s*app\s*\.\s*tileHost\s*\.\s*setDeleteListener\s*\(\s*null\s*\)\s*app\s*\.\s*serviceStatusHome\s*\(\s*\)\s*\.\s*onPause\s*\(\s*\)\s*\}"""),
        Rule("TILE_HOST_WIRES_ONCLOSE_REQUESTED", host, """\bonCloseRequested\s*=\s*\{\s*toCoordinator\s*\{\s*it\s*\.\s*onCloseRequested\s*\(\s*\)\s*\}\s*\}"""),
    )

    private val onStartArm = "app.armedSwitch.armAtStart()"
    private val stopSwitch = "override fun onStop() {\n        (applicationContext as BreakerApp).armedSwitch.switchOff()\n    }\n\n    override fun onStart() {"
    private val firing: List<Sample> = listOf(
        Sample("HISTORY_HANDED_AS_SUPPLIER", app, "{ historyStore }", "history"),
        Sample("HISTORY_HANDED_AS_SUPPLIER", app, "{ historyStore }", "{ history.also { } }"),
        Sample("HISTORY_HANDED_AS_SUPPLIER", app, "{ historyStore }", "{ other }"),
        Sample("HISTORY_HANDED_AS_SUPPLIER", app, "serviceController = dictationServiceController,", "serviceController = dictationServiceController"),
        Sample("HISTORY_HANDED_AS_SUPPLIER", app, "filesDir = filesDir,", "filesDir = cacheDir,"),
        Sample("HISTORY_HANDED_AS_SUPPLIER", app, "micSource = realMicSource,", "micSource = otherMic,"), Sample("HISTORY_HANDED_AS_SUPPLIER", app, "            background = OneShotBackground(),\n", ""), Sample("HISTORY_HANDED_AS_SUPPLIER", app, "OneShotBackground()", "InlineBackground"),
        Sample("CONTROLLER_BUILT_FROM_ANDROID_ADAPTERS", app, "AndroidMicPermission(applicationContext)", "MicPermission { true }"),
        Sample("CONTROLLER_BUILT_FROM_ANDROID_ADAPTERS", app, "AndroidServiceLauncher(applicationContext)", "NoLauncher()"),
        Sample("CONTROLLER_BUILT_FROM_ANDROID_ADAPTERS", app, "AndroidMicPermission(applicationContext)", "AndroidMicPermission(applicationContext).also { }"),
        Sample(
            "CONTROLLER_BUILT_FROM_ANDROID_ADAPTERS",
            app,
            "AndroidMicPermission(applicationContext),\n            AndroidServiceLauncher(applicationContext),",
            "AndroidServiceLauncher(applicationContext),\n            AndroidMicPermission(applicationContext),",
        ),
        Sample("CONTROLLER_IS_BUILT_LAZILY", app, "DictationServiceController by lazy {", "DictationServiceController = run {"),
        Sample("CONTROLLER_IS_BUILT_LAZILY", app, "val dictationServiceController:", "val serviceController:"),
        Sample("PURGE_SCOPE_FROM_FACTORY", app, "createPurgeScope()", "CoroutineScope(Dispatchers.Default)"),
        Sample("PURGE_SCOPE_FROM_FACTORY", app, "createPurgeScope()", "createPurgeScope().also { }"),
        Sample("PURGE_SCOPE_FROM_FACTORY", app, "private val purgeScope", "private val scope"),
        Sample("PURGE_SCHEDULED_ON_PURGE_SCOPE", app, "purgeScope,", "otherScope,"),
        Sample("PURGE_SCHEDULED_ON_PURGE_SCOPE", app, "purgeScope,", "CoroutineScope(Dispatchers.Default),"),
        Sample("PURGE_CALLS_PURGE_EXPIRED", app, "history.purgeExpired()", "Unit"),
        Sample("PURGE_CALLS_PURGE_EXPIRED", app, "history.purgeExpired()", "history.purgeExpired().also { }"),
        Sample("ONCREATE_CALLS_SUPER_THEN_PURGE", app, "super.onCreate()", ""),
        Sample("ONCREATE_CALLS_SUPER_THEN_PURGE", app, "super.onCreate()", "super.onCreate()\n        history.hashCode()"),
        Sample("ONCREATE_CALLS_SUPER_THEN_PURGE", app, "scheduleAppStartPurge(", "launchPurge("),
        Sample("ONCREATE_CALLS_SUPER_THEN_PURGE", app, "override fun onCreate()", "fun onCreateLater()"),
        Sample("NO_OWN_SCOPE_IN_APP", app, "createPurgeScope()", "CoroutineScope(Dispatchers.Default)"),
        Sample("NO_OWN_SCOPE_IN_APP", app, "override fun onCreate() {", "private val extra = Dispatchers.IO\n\n    override fun onCreate() {"),
        Sample("SWITCH_IS_OVER_THE_CONTROLLER_AND_THE_OFF_FILE", app, "ArmedSwitch(dictationServiceController,", "ArmedSwitch(neverArmed,"),
        Sample("SWITCH_IS_OVER_THE_CONTROLLER_AND_THE_OFF_FILE", app, "File(filesDir, \"dictation-off\")", "File(cacheDir, \"dictation-off\")"),
        Sample("SWITCH_IS_OVER_THE_CONTROLLER_AND_THE_OFF_FILE", app, "FileOffStore(", "MemoryOffStore("),
        Sample("TILE_HOST_IS_LAZY_OVER_THE_ROOT", app, "TileHost(applicationContext, compositionRoot, armedSwitch::isOn)", "TileHost(this, compositionRoot, armedSwitch::isOn)"),
        Sample("TILE_HOST_IS_LAZY_OVER_THE_ROOT", app, "armedSwitch::isOn", "armedSwitch::switchOn"),
        Sample("TILE_HOST_IS_LAZY_OVER_THE_ROOT", app, ", armedSwitch::isOn)", ", { true })"),
        Sample("TILE_HOST_IS_LAZY_OVER_THE_ROOT", app, "compositionRoot, armedSwitch::isOn)", "compositionRoot)"),
        Sample("TILE_HOST_IS_LAZY_OVER_THE_ROOT", app, "TileHost by lazy {", "TileHost = run {"),
        Sample("OBSERVER_IS_SET_ONCE", app, "dictationServiceController.setStateObserver {", "dictationServiceController.setEndedListener {"),
        Sample("OBSERVER_IS_SET_ONCE", app, "scheduleAppStartPurge(\n            purgeScope,", "dictationServiceController.setStateObserver { _, _ -> }\n        scheduleAppStartPurge(\n            purgeScope,"),
        Sample("OBSERVER_IS_SET_IN_ONCREATE_AFTER_THE_PURGE", app, "dictationServiceController.setStateObserver {", "compositionRoot.setStateObserver {"),
        Sample("OBSERVER_IS_SET_IN_ONCREATE_AFTER_THE_PURGE", app, "scheduleAppStartPurge(", "launchPurge("),
        Sample("OBSERVER_IS_SET_IN_ONCREATE_AFTER_THE_PURGE", app, "super.onCreate()", "super.onCreate()\n        history.hashCode()"),
        Sample("OBSERVER_FEEDS_THE_SWITCH", app, "armedSwitch.onStateChanged(armed, reason)", "armedSwitch.onStateChanged(reason, armed)"),
        Sample("OBSERVER_FEEDS_THE_SWITCH", app, "armedSwitch.onStateChanged(armed, reason)", "armedSwitch.switchOff()"),
        Sample("OBSERVER_FEEDS_THE_SWITCH", app, "{ armed, reason ->", "{ armed, _ ->"),
        Sample("OBSERVER_THEN_FEEDS_THE_TILE", app, "tileHost.onArmedChanged(armed)", "tileHost.onArmedChanged(true)"),
        Sample("OBSERVER_THEN_FEEDS_THE_TILE", app, "            tileHost.onArmedChanged(armed)\n", ""),
        Sample("OBSERVER_THEN_FEEDS_THE_TILE", app, "armedSwitch.onStateChanged(armed, reason)\n            tileHost.onArmedChanged(armed)", "tileHost.onArmedChanged(armed)\n            armedSwitch.onStateChanged(armed, reason)"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, onStartArm, ""),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "super.onStart()", ""),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "super.onStart()\n        val app = applicationContext as BreakerApp\n", "val app = applicationContext as BreakerApp\n        super.onStart()\n"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "app.tileHost.onLauncherVisible()", ""),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "app.tileHost.onLauncherVisible()", "app.tileHost.onArmedChanged(true)"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "val launch = intent\n", "val launch = intent\n        app.tileHost.onLauncherVisible()\n"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "app.tileHost.onLauncherVisible()", "if (app.armedSwitch.isOn()) app.tileHost.onLauncherVisible()"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "override fun onStart()", "override fun onResume()"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "armedSwitch.armAtStart()", "armedSwitch.switchOn()"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "app.armedSwitch.switchOn()", "app.armedSwitch.armAtStart()"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "isIconLaunch(launch?.action", "!isIconLaunch(launch?.action"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "launch?.getStringExtra(NotificationRoute.EXTRA_ROUTE)", "null"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "launch?.action", "launch?.type"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "iconLaunch.onStart(", "run {\n        iconLaunch.onStart("),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "val launch = intent", "val launch = intent.also { }"),
        Sample("SWITCH_ON_IS_CALLED_ONCE", activity, "super.onCreate(savedInstanceState)", "super.onCreate(savedInstanceState)\n        (applicationContext as BreakerApp).armedSwitch.switchOn()"),
        Sample("SWITCH_ON_IS_CALLED_ONCE", activity, "app.armedSwitch.armAtStart()", "app.armedSwitch.switchOn()"),
        Sample("SWITCH_ON_IS_CALLED_ONCE", activity, "app.armedSwitch.switchOn()", "app.armedSwitch"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "armedSwitch.armAtStart()", "armedSwitch.armAtStart().also { }"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "armedSwitch.armAtStart()", "dictationServiceController.arm()"),
        Sample("ARM_AT_START_IS_CALLED_ONCE", activity, "super.onCreate(savedInstanceState)", "super.onCreate(savedInstanceState)\n        $onStartArm"),
        Sample("ARM_AT_START_IS_CALLED_ONCE", activity, "override fun onStart() {", "override fun onResume() {\n        $onStartArm\n    }\n\n    override fun onStart() {"),
        Sample("ARM_AT_START_IS_CALLED_ONCE", activity, "armedSwitch.armAtStart()", "armedSwitch"),
        Sample("ACTIVITY_REACHES_THE_TILE_HOST_ONLY_TO_DOWNLOAD_SHOW_AGAIN_AND_SET_THE_DOWNLOAD_LISTENER", activity, "app.tileHost.onLauncherVisible()", "app.tileHost.onArmedChanged(true)"),
        Sample("ACTIVITY_REACHES_THE_TILE_HOST_ONLY_TO_DOWNLOAD_SHOW_AGAIN_AND_SET_THE_DOWNLOAD_LISTENER", activity, "super.onCreate(savedInstanceState)", "super.onCreate(savedInstanceState)\n        (applicationContext as BreakerApp).tileHost.onArmedChanged(true)"),
        Sample("ACTIVITY_REACHES_THE_TILE_HOST_ONLY_TO_DOWNLOAD_SHOW_AGAIN_AND_SET_THE_DOWNLOAD_LISTENER", activity, "app.tileHost.requestDownload()", "app.tileHost.openLauncher(null)"),
        Sample("SWITCH_IS_REACHED_IN_THE_TWO_BRANCHES_AND_BY_THE_HOME_ADAPTER", activity, "override fun onStart() {", stopSwitch),
        Sample("SWITCH_IS_REACHED_IN_THE_TWO_BRANCHES_AND_BY_THE_HOME_ADAPTER", activity, "super.onCreate(savedInstanceState)", "super.onCreate(savedInstanceState)\n        $onStartArm.hashCode()"),
        Sample("SWITCH_IS_REACHED_IN_THE_TWO_BRANCHES_AND_BY_THE_HOME_ADAPTER", activity, "BreakerSwitchAdapter(app.armedSwitch),\n            modelReady = { modelReady.isReady() },\n            lastDictation", "modelReady = { modelReady.isReady() },\n            lastDictation"),
        Sample("NO_UNCONDITIONAL_ARM_IN_THE_ACTIVITY", activity, "super.onCreate(savedInstanceState)", "super.onCreate(savedInstanceState)\n        arm()"),
        Sample("NO_UNCONDITIONAL_ARM_IN_THE_ACTIVITY", activity, "armedSwitch.armAtStart()", "armedSwitch.armAtStart()\n        controller.arm()"),
        Sample("CONTROLLER_IS_NOT_REACHED_BY_THE_ACTIVITY", activity, "override fun onStart() {", "override fun onStop() {\n        (applicationContext as BreakerApp).dictationServiceController.disarm(null)\n    }\n\n    override fun onStart() {"),
        Sample("CONTROLLER_IS_NOT_REACHED_BY_THE_ACTIVITY", activity, "super.onCreate(savedInstanceState)", "super.onCreate(savedInstanceState)\n        (applicationContext as BreakerApp).dictationServiceController.isArmed"),
        Sample("NEVER_ARMED_PERMISSION_IS_OFF", root, "MicPermission { false }", "MicPermission { true }"),
        Sample("NEVER_ARMED_PERMISSION_IS_OFF", root, "MicPermission { false }", "MicPermission { granted }"),
        Sample("NEVER_ARMED_PERMISSION_IS_OFF", root, "permission = MicPermission { false },", ""),
        Sample("NEVER_ARMED_LAUNCH_REFUSES", root, "LaunchResult = LaunchResult.Refused", "LaunchResult = LaunchResult.Launched"),
        Sample("NEVER_ARMED_LAUNCH_REFUSES", root, "LaunchResult = LaunchResult.Refused", "LaunchResult = launched()"),
        Sample("THREE_ARGUMENT_CONSTRUCTOR_NEVER_ARMED", root, "neverArmedController(),\n            committer,", "armedController(),\n            committer,"),
        Sample("THREE_ARGUMENT_CONSTRUCTOR_NEVER_ARMED", root, "neverArmedController(),\n            committer,", "serviceFromElsewhere,\n            committer,"),
        Sample("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, "LazyHistoryStore(history)", "history()"),
        Sample("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, "LazyHistoryStore(history)", "LazyHistoryStore(history())"),
        Sample("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, "LazyHistoryStore(history), serviceController, committer, micSource, serverEngineFactory,", "LazyHistoryStore(history), neverArmedController(), committer, micSource, serverEngineFactory,"),
        Sample("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, "LazyHistoryStore(history), serviceController, committer, micSource, serverEngineFactory,", "LazyHistoryStore(history), serviceController, committer, serverEngineFactory,"), Sample("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, "serverEngineFactory,\n            background = background)", "serverEngineFactory)"), Sample("SUPPLIER_CONSTRUCTOR_WRAPS_LAZY", root, "background = background)", "background = InlineBackground)"),
        Sample("SERVER_ADDRESS_IS_THE_SAVED_ONE", address, "effectiveServerUrl(settingsStore.load()) { address -> probe.cachedAnswer(address) == true }", "{ \"https://example.invalid\" }"),
        Sample("SERVER_ADDRESS_IS_THE_SAVED_ONE", address, "effectiveServerUrl(settingsStore.load()) { address -> probe.cachedAnswer(address) == true }", "{ settingsStore.load().modelSize }"),
        Sample("SERVER_ADDRESS_IS_THE_SAVED_ONE", address, "serverUrlProvider = serverUrl,", "serverUrlProvider = fixedUrl,"),
        Sample("COMPONENT_GETS_ROOT_HISTORY", root, "history = historyStore,", "history = RecordingHistoryStore(),"),
        Sample("COMPONENT_GETS_ROOT_HISTORY", root, "history = historyStore,", "history = LazyHistoryStore { historyStore },"),
        Sample("COMPONENT_GETS_ROOT_HISTORY", root, "history = historyStore,", "history = otherStore,"),
        Sample("COMPONENT_GETS_SERVICE_CONTROLLER", root, "controller = serviceController,", "controller = neverArmedController(),"),
        Sample("COMPONENT_GETS_SERVICE_CONTROLLER", root, "controller = serviceController,", "controller = other,"),
        Sample("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER_AND_REFRESHES", activity, "app.tileHost.setDownloadListener(this)", "app.tileHost.setDownloadListener(null)"),
        Sample("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER_AND_REFRESHES", activity, "override fun onResume() {", "override fun onResumeLater() {"),
        Sample("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER_AND_REFRESHES", activity, "settingsShown -> downloadControlOf(false, firstRunView, settingsView)?.refresh()", "settingsShown -> Unit"),
        Sample("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, "downloadLine = downloadLine,\n            onThemeChanged = dev.breaker.dictation.wiring.repaintOnThemeChange(activity, app.settingsStore),\n            onDownloadModel", "onDownloadModel"),
        Sample("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, "onDownloadModel = { app.tileHost.requestDownload() }", "onDownloadModel = { }"),
        Sample("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, "refreshing,\n            modelReady = { modelReady.isReady() }", "InMemorySettingsStore(),\n            modelReady = { true }"),
        Sample("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, "serverAddressStatus = { app.compositionRoot.serverAddressStatus() },", ""), Sample("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, "onOpenTraining = onOpenTraining,", "onOpenTraining = { },"), Sample("CREATE_SETTINGS_VIEW_ARGUMENTS_IN_ORDER", activity, "trainingRow = { dev.breaker.dictation.wiring.trainingRowFor(app) },", "trainingRow = { 0 },"),

        Sample("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER", activity, "app.tileHost.setDownloadListener(this)", "app.tileHost.setDownloadListener(null)"),
        Sample("ONRESUME_REGISTERS_THE_DOWNLOAD_LISTENER", activity, "override fun onResume() {", "override fun onResumeLater() {"),
        Sample("ONPAUSE_CLEARS_THE_DOWNLOAD_LISTENER", activity, "app.tileHost.setDownloadListener(null)", "app.tileHost.setDownloadListener(this)"),
        Sample("ONSTART_SWITCHES_ON_FOR_THE_ICON_AND_ARMS_AT_START_OTHERWISE", activity, "{ sentence -> pendingRefusal = sentence }", "{ sentence -> }"),
        Sample("ONPAUSE_CLEARS_THE_DOWNLOAD_LISTENER", activity, "override fun onPause() {", "override fun onPauseLater() {"),
        Sample("TILE_HOST_WIRES_ONCLOSE_REQUESTED", host, "onCloseRequested = { toCoordinator { it.onCloseRequested() } },\n", ""),
        Sample("TILE_HOST_WIRES_ONCLOSE_REQUESTED", host, "onCloseRequested = { toCoordinator { it.onCloseRequested() } }", "onCloseRequested = { toCoordinator { it.onCancel() } }"),
    )

    internal val quiet: List<Quiet> = listOf(
        Quiet(app, "{ historyStore }", "{   historyStore   }"),
        Quiet(app, "createPurgeScope()", "createPurgeScope( ) // Dispatchers CoroutineScope( history }"),
        Quiet(app, "super.onCreate()", "super . onCreate ( )"),
        Quiet(app, "AndroidServiceLauncher(applicationContext),", "AndroidServiceLauncher(applicationContext), /* arm( throw */"),
        Quiet(app, "purge = { history.purgeExpired() },", "purge = {\n                history.purgeExpired()\n            },"),
        Quiet(app, "\"start-up purge failed\"", "\"start-up purge failed Dispatchers CoroutineScope(\""),
        Quiet(activity, "super.onStart()", "super . onStart ( )"),
        Quiet(activity, "app.tileHost.onLauncherVisible()", "app\n            .tileHost\n            .onLauncherVisible()"),
        Quiet(activity, "app.tileHost.onLauncherVisible()", "app.tileHost.onLauncherVisible() // tileHost.onArmedChanged(true)"),
        Quiet(app, "armedSwitch::isOn", "armedSwitch :: isOn /* armedSwitch::switchOn */"),
        Quiet(activity, "armedSwitch.armAtStart()", "armedSwitch\n            .armAtStart()"),
        Quiet(activity, "app.armedSwitch.switchOn()", "app.armedSwitch\n                .switchOn()"),
        Quiet(activity, "launch?.action,", "launch ?. action ,"),
        Quiet(activity, "super.onStart()", "super.onStart() // switchOn( armedSwitch isIconLaunch("),
        Quiet(activity, "super.onStart()", "super.onStart() // arm( dictationServiceController armedSwitch armAtStart("),
        Quiet(activity, "override fun onStart() {", "override fun onStart() { /* arm( dictationServiceController */"),
        Quiet(app, "armedSwitch.onStateChanged(armed, reason)", "armedSwitch.onStateChanged( armed, reason ) // setStateObserver"),
        Quiet(app, "tileHost.onArmedChanged(armed)", "tileHost\n                .onArmedChanged(armed)"),
        Quiet(app, "\"dictation-off\"", "\"dictation-off setStateObserver tileHost\""),
        Quiet(root, "MicPermission { false }", "MicPermission {\n            false\n        }"),
        Quiet(root, "history = historyStore,", "history =\n            historyStore, // the store"),
        Quiet(root, "controller = serviceController,", "controller = serviceController, // the controller"),
        Quiet(address, "effectiveServerUrl(settingsStore.load()) { address -> probe.cachedAnswer(address) == true }", "effectiveServerUrl( settingsStore.load() ) { address -> probe.cachedAnswer( address ) == true }"),
        Quiet(root, "LazyHistoryStore(history)", "LazyHistoryStore( history )"),
        Quiet(root, "\"credential-ref\"", "\"credential-ref permission = MicPermission { true } controller = other,\""),
        Quiet(root, "LaunchResult = LaunchResult.Refused", "LaunchResult =\n                LaunchResult.Refused"),
    )

    /** [old] replaced by [new] at its first place; fails by name when it is not there. */
    private fun edit(text: String, old: String, new: String): String {
        val at = text.indexOf(old)
        check(at >= 0) { "app: a gate sample lost its text '$old'" }
        return text.substring(0, at) + new + text.substring(at + old.length)
    }

    internal fun codeOf(file: String, old: String? = null, new: String = ""): String {
        val text = if (file == activity) AppSourceFiles.launcherCode() else AppSourceFiles.mainFile(file)
        return AppSourceFiles.strip(if (old == null) text else edit(text, old, new)).code
    }

    @Test
    fun `every rule holds on the real files`() {
        for (file in listOf(app, activity, root, host)) {
            assertTrue("app: $file was read as empty", codeOf(file).isNotBlank())
        }
        for (rule in rules) {
            assertTrue("app: ${rule.file} breaks rule ${rule.name}", rule.holds(codeOf(rule.file)))
        }
    }

    @Test
    fun `the firing samples cover each rule at least twice and use its own file`() {
        val names = rules.map { it.name }
        assertEquals("app: a rule name is used twice", names.toSet().size, names.size)
        assertEquals("app: a firing sample belongs to an unknown rule or a rule has none", names.toSet(), firing.map { it.rule }.toSet())
        for (rule in rules) {
            val samples = firing.filter { it.rule == rule.name }
            assertTrue("app: rule ${rule.name} needs at least two firing samples, has ${samples.size}", samples.size >= 2)
            for (sample in samples) {
                assertEquals("app: a sample of rule ${rule.name} edits another file", rule.file, sample.file)
            }
        }
    }

    @Test
    fun `every rule fires on each of its edited samples`() {
        val byName = rules.associateBy { it.name }
        for (sample in firing) {
            assertFalse(
                "app: rule ${sample.rule} must fire on the edit '${sample.old}' => '${sample.new}'",
                byName.getValue(sample.rule).holds(codeOf(sample.file, sample.old, sample.new)),
            )
        }
    }

    @Test
    fun `no rule fires on a harmless edit`() {
        for (sample in quiet) {
            for (rule in rules.filter { it.file == sample.file }) {
                assertTrue(
                    "app: rule ${rule.name} must stay quiet on the harmless edit '${sample.old}' => '${sample.new}'",
                    rule.holds(codeOf(sample.file, sample.old, sample.new)),
                )
            }
        }
    }

    @Test
    fun `the off file is the one named dictation-off and a rename is seen`() {
        val named = AppSourceFiles.strip(AppSourceFiles.mainFile(app)).literals
        assertTrue("app: BreakerApp.kt does not name the off file dictation-off, its texts are $named", "dictation-off" in named)
        val renamed = AppSourceFiles.strip(edit(AppSourceFiles.mainFile(app), "\"dictation-off\"", "\"switch-off\"")).literals
        assertFalse("app: a renamed off file was still read as dictation-off", "dictation-off" in renamed)
    }

    @Test
    fun `a sample whose target text is missing fails by name`() {
        val thrown = assertThrows("app: a missing target must fail", IllegalStateException::class.java) {
            edit("val a = 1", "no such text", "x")
        }
        assertTrue("app: the failure must name the lost text, got ${thrown.message}", thrown.message!!.contains("no such text"))
    }
}
