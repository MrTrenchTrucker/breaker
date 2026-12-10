package dev.breaker.server.training.model

import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.Fixtures.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchiveCheckTest {

    private fun refusal(entries: List<Entry>) = ArchiveCheck.check(Fixtures.archive(entries))

    @Test
    fun the_phone_layout_passes() {
        assertNull("four files one folder deep with the phrase tokens must pass", refusal(Fixtures.goodEntries()))
    }

    @Test
    fun a_model_file_at_the_top_or_two_folders_deep_is_missing_for_the_phone() {
        val flat = Fixtures.goodEntries().filterNot { it.dir }.map { it.copy(name = it.name.substringAfter('/')) }
        // spec: ModelExtractor.kt line 125 (the "fewer than two segments" refusal, OUTSIDE_TOP); the archive is still refused, only the reason is the phone's.
        assertEquals("the phone only takes <folder>/<name>", ArchiveCheck.Refusal.OUTSIDE_TOP, refusal(flat))
        val deep = Fixtures.goodEntries().map { it.copy(name = "a/" + it.name) }
        assertEquals(ArchiveCheck.Refusal.MISSING_FILE, refusal(deep))
    }

    @Test
    fun a_missing_or_empty_model_file_is_refused() {
        assertEquals(ArchiveCheck.Refusal.MISSING_FILE, refusal(Fixtures.goodEntries().filterNot { it.name.endsWith(ArchiveCheck.JOINER) }))
        val empty = Fixtures.goodEntries().map { if (it.name.endsWith(ArchiveCheck.DECODER)) it.copy(bytes = ByteArray(0)) else it }
        assertEquals(ArchiveCheck.Refusal.MISSING_FILE, refusal(empty))
    }

    @Test
    fun links_and_unsafe_names_are_refused() {
        assertEquals(ArchiveCheck.Refusal.SYMLINK, refusal(Fixtures.goodEntries() + Entry("user-kws/evil", link = "/etc/passwd")))
        assertEquals(ArchiveCheck.Refusal.PARENT_SEGMENT, refusal(Fixtures.goodEntries() + Entry("user-kws/../x", ByteArray(1))))
        assertEquals(ArchiveCheck.Refusal.ABSOLUTE_PATH, refusal(Fixtures.goodEntries() + Entry("/abs", ByteArray(1))))
        assertEquals(ArchiveCheck.Refusal.TOO_DEEP, refusal(Fixtures.goodEntries() + Entry("a/b/c/d/e", ByteArray(1))))
        assertEquals(ArchiveCheck.Refusal.PATH_TOO_LONG, refusal(Fixtures.goodEntries() + Entry("x".repeat(129), ByteArray(1))))
    }

    @Test
    fun too_many_entries_are_refused() {
        val many = Fixtures.goodEntries() + (1..28).map { Entry("user-kws/extra$it", ByteArray(1)) }
        assertEquals(ArchiveCheck.Refusal.TOO_MANY_ENTRIES, refusal(many))
    }

    @Test
    fun model_files_over_eight_mebibytes_together_are_refused() {
        val big = Fixtures.goodEntries().map { if (it.name.endsWith(ArchiveCheck.ENCODER)) it.copy(bytes = ByteArray(8 * 1_048_576)) else it }
        assertEquals(ArchiveCheck.Refusal.WRITTEN_TOO_LARGE, refusal(big))
    }

    @Test
    fun a_token_table_without_the_phrase_tokens_is_refused() {
        val partial = Fixtures.tokensText(ArchiveCheck.PHRASE_TOKENS - "▁GO").toByteArray()
        val entries = Fixtures.goodEntries().map { if (it.name.endsWith(ArchiveCheck.TOKENS)) it.copy(bytes = partial) else it }
        assertEquals(ArchiveCheck.Refusal.TOKENS_MISSING, refusal(entries))
    }

    @Test
    fun bytes_that_are_not_a_bzip2_tar_are_refused() {
        assertEquals(ArchiveCheck.Refusal.STREAM_ERROR, ArchiveCheck.check("not an archive".toByteArray()))
        val good = Fixtures.archive()
        assertEquals("a cut archive is refused", ArchiveCheck.Refusal.TRUNCATED, ArchiveCheck.check(good.copyOf(good.size - 8)))
    }

    @Test
    fun the_token_rule_is_the_phones() {
        assertEquals(setOf("ER", "a b"), ArchiveCheck.tokensOf("ER 1\nbad\n 2\nX y\na b 3\n"))
    }
}
