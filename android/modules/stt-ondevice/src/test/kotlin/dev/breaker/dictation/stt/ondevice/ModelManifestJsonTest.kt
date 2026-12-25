package dev.breaker.dictation.stt.ondevice

import dev.breaker.dictation.stt.ondevice.SourceFixtures.SERVER_SHA
import dev.breaker.dictation.stt.ondevice.SourceFixtures.copy
import dev.breaker.dictation.stt.ondevice.SourceFixtures.fetching
import dev.breaker.dictation.stt.ondevice.SourceFixtures.manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The strict reader of the server's list of models. */
class ModelManifestJsonTest {

    private fun decode(text: String): ServedModels? = ModelManifestJson.decode(text.toByteArray())

    private fun assertRead(what: String, text: String) = assertNotNull("$what is read: $text", decode(text))

    private fun assertRefused(what: String, text: String) = assertNull("$what is refused: $text", decode(text))

    /** The one-copy manifest with [old] replaced; it fails when [old] is not there, so no case tests the good text by mistake. */
    private fun changed(old: String, new: String): String {
        val good = manifest(listOf(copy()), listOf(fetching()))
        check(good.contains(old)) { "'$old' is not in the manifest" }
        return good.replaceFirst(old, new)
    }

    @Test
    fun `every member the phone uses is read`() {
        val served = decode(manifest(listOf(copy("a.tar.bz2", size = "7"), copy("b.tar.bz2")), listOf(fetching("c.tar.bz2"), fetching("a.tar.bz2"))))!!
        assertEquals("names in order", listOf("a.tar.bz2", "b.tar.bz2"), served.models.map { it.archiveName })
        assertEquals("size", listOf(7L, 488_000_000L), served.models.map { it.sizeBytes })
        assertEquals("digest", SERVER_SHA, served.models[0].sha256)
        assertEquals("path", "/v1/models/files/$SERVER_SHA", served.models[0].path)
        assertEquals("fetching", setOf("a.tar.bz2", "c.tar.bz2"), served.fetching)
    }

    @Test
    fun `a manifest with no fetching member reads as nothing being fetched`() {
        val served = decode("""{"format":1,"models":[${copy()}]}""")!!
        assertEquals("the copy is there", 1, served.models.size)
        assertEquals("nothing is fetched", emptySet<String>(), served.fetching)
    }

    @Test
    fun `members the phone does not know are ignored`() {
        assertRead("an extra member", changed("\"format\":1,", "\"format\":1,\"extra\":{\"a\":[1,{\"b\":null}]},"))
        assertRead("an extra member of a copy", changed("{\"archive_name\"", "{\"extra\":true,\"archive_name\""))
    }

    @Test
    fun `any format but 1 is refused`() {
        for (format in listOf("0", "2", "1.0", "-1", "01", "\"1\"", "null", "true")) {
            assertRefused("format $format", changed("\"format\":1", "\"format\":$format"))
        }
        assertRefused("no format", changed("\"format\":1,", ""))
    }

    @Test
    fun `a models member that is missing or no list of objects is refused`() {
        assertRefused("no models", """{"format":1,"fetching":[]}""")
        for (models in listOf("null", "{}", "\"x\"", "[1]", "[null]", "[[]]", "[${copy()},7]")) {
            assertRefused("models $models", """{"format":1,"models":$models,"fetching":[]}""")
        }
    }

    @Test
    fun `an archive name that is missing, blank or holds a slash is refused`() {
        for (name in listOf("", "  ", "a/b.tar.bz2", "/a")) {
            assertRefused("name '$name'", manifest(listOf(copy(name = name))))
        }
        assertRefused("no name", changed("\"archive_name\"", "\"other\""))
        assertRefused("a number as name", manifest(listOf(copy(name = "a.tar.bz2").replace("\"a.tar.bz2\"", "7"))))
    }

    @Test
    fun `a digest that is not 64 lowercase hex digits is refused`() {
        for (digest in listOf("", SERVER_SHA.dropLast(1), SERVER_SHA + "0", SERVER_SHA.uppercase(), "g".repeat(64))) {
            assertRefused("digest '$digest'", manifest(listOf(copy(sha256 = digest))))
        }
        assertRefused("no digest", changed("\"sha256\"", "\"other\""))
    }

    @Test
    fun `a size is a whole number from 1 to two to the power of 53`() {
        for (size in listOf("1", "9007199254740992")) assertRead("size $size", manifest(listOf(copy(size = size))))
        for (size in listOf("0", "-1", "9007199254740993", "1.5", "1e3", "007", "\"7\"", "null", "9".repeat(40))) {
            assertRefused("size $size", manifest(listOf(copy(size = size))))
        }
        assertRefused("no size", changed("\"size_bytes\"", "\"other\""))
    }

    @Test
    fun `only the route of the copy's own digest is accepted as its path`() {
        val paths = listOf(
            "", SERVER_SHA, "/v1/models/files/", "/v1/models/files/" + "ab".repeat(32), "/v1/models/files/$SERVER_SHA/", "//evil.example/$SERVER_SHA",
            "https://evil.example/v1/models/files/$SERVER_SHA", "@evil.example/v1/models/files/$SERVER_SHA", "/v1/models/files/../files/$SERVER_SHA",
        )
        for (path in paths) assertRefused("path '$path'", manifest(listOf(copy(path = path))))
        assertRefused("no path", changed("\"path\"", "\"other\""))
    }

    @Test
    fun `two copies of one archive name are refused, whichever model is asked for`() {
        assertRefused("two of one name", manifest(listOf(copy(), copy(sha256 = "ab".repeat(32)))))
        assertRead("two names with one digest", manifest(listOf(copy("a.tar.bz2"), copy("b.tar.bz2"))))
    }

    @Test
    fun `a fetching member that is no list of names with a start is refused`() {
        for (fetching in listOf("null", "{}", "\"x\"", "[1]", "[{}]", """[{"archive_name":"a"}]""", """[{"started_at":"t"}]""",
            """[{"archive_name":7,"started_at":"t"}]""", """[{"archive_name":"a","started_at":7}]""")) {
            assertRefused("fetching $fetching", """{"format":1,"models":[],"fetching":$fetching}""")
        }
        assertRead("an empty list", """{"format":1,"models":[],"fetching":[]}""")
    }
}
