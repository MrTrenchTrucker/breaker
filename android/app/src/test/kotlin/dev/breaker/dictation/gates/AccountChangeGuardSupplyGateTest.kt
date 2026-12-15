package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Pins the account-change guard supply chain that no JVM behaviour test can reach, because it
 * lives in the Android application class: the app builds the one guard from the factory over its
 * own files, hands it to the root through the .also inside the root's lazy, the root's provider
 * var defaults to the fail-closed placeholder that lives in the wiring package, and its setter
 * allows one assignment only. Each pin bites: the last two tests remove or rename the pinned
 * text on an in-memory copy and require the pin to fail, so deleting the .also line or loosening
 * the setter turns this gate red.
 */
internal class AccountChangeGuardSupplyGateTest {

    private val appCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerApp.kt")).code
    private val rootCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerCompositionRoot.kt")).code
    private val wiringCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/AuthServiceWiring.kt")).code

    private val patSupply =
        Regex("""\.also\s*\{\s*it\s*\.\s*accountChangeGuard\s*=\s*\{\s*accountChangeGuard\s*\}\s*\}""")
    private val patSupplyInLazy =
        Regex("""\bval\s+compositionRoot\b[\s\S]*?\.also\s*\{\s*it\s*\.\s*accountChangeGuard""")
    private val patFactory =
        Regex("""\blocalAccountChangeGuard\s*\(\s*filesDir\s*,\s*clearMarkers""")
    private val patPlaceholderDef =
        Regex("""\binternal\s+val\s+unsetAccountChangeGuard\s*:\s*\(\)\s*->\s*AccountChangeGuard\s*=\s*\{""")
    private val patRefuserDef =
        Regex("""\binternal\s+fun\s+refuseSecondGuardSet\(\)\s*:\s*Nothing""")
    private val patInit =
        Regex("""\binternal\s+var\s+accountChangeGuard\s*:\s*\(\)\s*->\s*AccountChangeGuard\s*=\s*unsetAccountChangeGuard\b""")
    private val patSetOnce =
        Regex("""\bset\s*\(value\)\s*\{\s*if\s*\(field\s*!==\s*unsetAccountChangeGuard\)\s*refuseSecondGuardSet\(\)""")

    @Test
    fun `the app hands the one guard to the root through the also inside the lazy`() {
        assertEquals(
            "guard supply: the also line must appear exactly once",
            1,
            patSupply.findAll(appCode).count(),
        )
        assertEquals(
            "guard supply: the also must sit on the root construction inside the lazy",
            1,
            patSupplyInLazy.findAll(appCode).count(),
        )
        assertEquals(
            "guard supply: the guard must be built from the factory over the app files",
            1,
            patFactory.findAll(appCode).count(),
        )
    }

    @Test
    fun `the root provider defaults to the fail-closed placeholder and is set once`() {
        assertEquals(
            "guard supply: the wiring must define the fail-closed placeholder",
            1,
            patPlaceholderDef.findAll(wiringCode).count(),
        )
        assertEquals(
            "guard supply: the wiring must define the second-set refusal",
            1,
            patRefuserDef.findAll(wiringCode).count(),
        )
        assertEquals(
            "guard supply: the root var must default to the wiring placeholder",
            1,
            patInit.findAll(rootCode).count(),
        )
        assertEquals(
            "guard supply: the setter must allow one assignment only",
            1,
            patSetOnce.findAll(rootCode).count(),
        )
    }

    @Test
    fun `removing the also from a copy breaks the supply pins`() {
        val mutant = patSupply.replace(appCode, "")
        assertFalse(
            "guard supply: the mutant must lose the also line",
            patSupply.containsMatchIn(mutant),
        )
        assertFalse(
            "guard supply: the mutant must lose the supply inside the lazy",
            patSupplyInLazy.containsMatchIn(mutant),
        )
    }

    @Test
    fun `renaming the placeholder or loosening the setter breaks the root pins`() {
        val renamed = rootCode.replace("unsetAccountChangeGuard", "otherPlaceholder")
        assertFalse(
            "guard supply: the renamed placeholder must break the init pin",
            patInit.containsMatchIn(renamed),
        )
        assertFalse(
            "guard supply: the renamed placeholder must break the set-once pin",
            patSetOnce.containsMatchIn(renamed),
        )
        val loosened = rootCode.replace("field !== unsetAccountChangeGuard", "field !== loosenedPlaceholder")
        assertFalse(
            "guard supply: a loosened setter must break the set-once pin",
            patSetOnce.containsMatchIn(loosened),
        )
    }
}
