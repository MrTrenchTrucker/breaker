package dev.breaker.server.whisper

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Structural fence for the sealed-box opener, in more spellings than SealedBoxOpenFenceTest matches
// with its one literal. whisper-server seals a copy and never opens a box, so a call that opens one is
// wrong whatever it is spelled like: a constructor call, a chain split over lines, an instance name, or
// an opener held in a variable of any name. The first rule reads the call pattern; the second rule
// reports any file that names SealedBox and calls .open( anywhere. Each rule has a sample it must report.
internal class SealedBoxOpenSpellingFenceTest {

    // The opening call with the sealer's name in front of it: SealedBox.open, SealedBox().open, a line
    // break between the parts, and a lower-case instance such as sealedBox.open.
    private val openingCall = Regex("""[Ss]ealedBox\s*(\(\s*\))?\s*\.\s*open\s*\(""")

    // Gradle runs tests with the module folder as the working directory.
    private val sourceRoot = File("src/main/kotlin/dev/breaker/server/whisper")

    /** Pairs of the path below the source root (with forward slashes) and the file text. */
    private fun readSources(): List<Pair<String, String>> {
        assertTrue("whisper-server: the source folder must exist: ${sourceRoot.absolutePath}", sourceRoot.isDirectory)
        val files = sourceRoot.walkTopDown().filter { file -> file.isFile && file.name.endsWith(".kt") }.toList()
        assertTrue("whisper-server: expected at least 12 Kotlin files, found ${files.size}", files.size >= 12)
        return files.map { file -> file.relativeTo(sourceRoot).invariantSeparatorsPath to file.readText() }
    }

    /** One entry per rule hit: the call pattern, or a file that names the sealer and calls open on anything. */
    private fun violations(sources: List<Pair<String, String>>): List<String> {
        val found = ArrayList<String>()
        for ((path, text) in sources) {
            if (openingCall.containsMatchIn(text)) {
                found.add("$path opens a sealed box by a constructor or instance spelling")
            }
            if (text.contains("SealedBox") && text.contains(".open(")) {
                found.add("$path names SealedBox and calls .open(")
            }
        }
        return found
    }

    @Test
    fun `no main file opens a sealed box under any spelling the fence knows`() {
        assertEquals(
            "whisper-server: a main file opens a sealed box under a spelling the literal fence does not match",
            emptyList<String>(),
            violations(readSources()),
        )
    }

    @Test
    fun `the spelling fence reports each opening spelling and passes the seal call and the database open`() {
        val constructorCall = "val plain = SealedBox().open(box, recipientPrivateKey)"
        val splitChain = "val plain = SealedBox()\n        .open(box, recipientPrivateKey)"
        val instanceCall = "val plain = sealedBox.open(box, recipientPrivateKey)"
        val heldInVariable = "val opener = SealedBox()\nval plain = opener.open(box, recipientPrivateKey)"

        for (sample in listOf(constructorCall, splitChain, instanceCall, heldInVariable)) {
            val found = violations(listOf("worker/Box.kt" to sample))
            assertTrue("whisper-server: the fence must report an opening sample: $sample, found $found", found.isNotEmpty())
        }
        assertTrue(
            "whisper-server: the call pattern must report the constructor spelling: " +
                violations(listOf("worker/Box.kt" to constructorCall)),
            violations(listOf("worker/Box.kt" to constructorCall)).any { hit -> hit.contains("constructor or instance spelling") },
        )
        // Lower-case instance name, line break before the dot: no capital SealedBox token, so only the call
        // pattern (rule 1) can report it. The exact list proves rule 2 stays silent.
        val lowerCaseSplit = "val plain = sealedBox\n        .open(box, recipientPrivateKey)"
        assertEquals(
            "whisper-server: a split lower-case instance call must be caught by the call pattern alone",
            listOf("worker/Box.kt opens a sealed box by a constructor or instance spelling"),
            violations(listOf("worker/Box.kt" to lowerCaseSplit)),
        )
        assertEquals(
            "whisper-server: the seal call must not be reported",
            emptyList<String>(),
            violations(listOf("worker/Sealer.kt" to "val sealed = SealedBox().seal(ownerPublic, plaintext, cap)")),
        )
        assertEquals(
            "whisper-server: the bare import of the sealer must not be reported",
            emptyList<String>(),
            violations(listOf("worker/Sealer.kt" to "import dev.breaker.dictation.seal.SealedBox")),
        )
        assertEquals(
            "whisper-server: a database open in a file without the sealer must not be reported",
            emptyList<String>(),
            violations(listOf("WhisperServer.kt" to "val db = SqliteDatabase.open(config.databasePath)")),
        )
    }
}
