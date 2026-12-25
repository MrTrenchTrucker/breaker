package dev.breaker.dictation.stt.ondevice

import dev.breaker.dictation.stt.ondevice.SourceFixtures.asset
import dev.breaker.dictation.stt.ondevice.SourceFixtures.release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The strict reader of GitHub's answer for one release. */
class GitHubReleaseJsonTest {

    private fun decode(text: String): List<GitHubAsset>? = GitHubReleaseJson.decode(text.toByteArray())

    /** One file with [old] replaced; it fails when [old] is not there, so no case tests the good text by mistake. */
    private fun changed(old: String, new: String): String {
        val good = asset(name = "a.tar.bz2", id = 5L, size = 7L)
        check(good.contains(old)) { "'$old' is not in the file" }
        return release(good.replaceFirst(old, new))
    }

    @Test
    fun `every member the phone uses is read, in GitHub's order`() {
        val files = decode(release(asset("b", 5L, 0L, "null", "starter"), asset("a", 6L, 7L, "\"sha256:x\"")))!!
        val read = files.map { listOf(it.name, it.id, it.size, it.digest, it.state) }
        assertEquals(listOf(listOf("b", 5L, 0L, null, "starter"), listOf("a", 6L, 7L, "sha256:x", "uploaded")), read)
        assertEquals("a release with no file", 0, decode(release())!!.size)
    }

    @Test
    fun `a digest that is absent reads like one that is null`() {
        assertNull("absent", decode(changed("\"digest\"", "\"other\""))!!.single().digest)
    }

    @Test
    fun `one file that does not hold what it must refuses the whole answer`() {
        assertNotNull("control, the unchanged file is read", decode(changed("\"size\":7", "\"size\":7")))
        val changes = listOf(
            "\"id\":5" to "\"id\":\"5\"", "\"id\":5" to "\"id\":5.0", "\"id\":5" to "\"id\":-5", "\"id\":5" to "\"other\":5",
            "\"name\":\"a.tar.bz2\"" to "\"name\":7", "\"name\":\"a.tar.bz2\"" to "\"name\":null", "\"name\":" to "\"other\":",
            "\"size\":7" to "\"size\":\"7\"", "\"size\":7" to "\"size\":7e0", "\"size\":7" to "\"other\":7",
            "\"state\":\"uploaded\"" to "\"state\":true", "\"state\":" to "\"other\":",
            "\"digest\":\"" to "\"digest\":7,\"other\":\"", "\"digest\":\"" to "\"digest\":false,\"other\":\"",
            "\"digest\":\"" to "\"digest\":{},\"other\":\"",
        )
        for ((old, new) in changes) {
            assertNull("$old -> $new", decode(changed(old, new)))
        }
    }

    @Test
    fun `an answer that is not a release with a list of files is refused`() {
        for (text in listOf("", "[]", "{}", "{\"message\":\"Not Found\"}", "{\"assets\":null}", "{\"assets\":{}}", "{\"assets\":[1]}", "{\"assets\":[null]}")) {
            assertNull("'$text'", decode(text))
        }
    }
}
