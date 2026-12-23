package dev.breaker.dictation.commit.accessibility

import dev.breaker.dictation.commit.FieldCommit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A field that hands out its hint as its text while its hint flag is off: the hint must not end up
 * in front of the dictated text, and the user's own words must never be taken for it.
 *
 * The first tests hold the pure rule, the others the resolver over the node double. "Type here" is
 * the hint, 9 units long, and "Hi" is the dictated text, 2 units long.
 */
internal class HintReturnedAsTextTest {

    private companion object {
        const val HINT: String = "Type here"
    }

    /** A field over a fresh node, with the hint flag off, that writes to one call list. */
    private class Rig(text: String?, start: Int, end: Int, hint: String?) {
        val calls: MutableList<String> = ArrayList()
        val node: FakeFieldNode = FakeFieldNode(calls)
        val finder: FakeFocusedNodeFinder = FakeFocusedNodeFinder(node, calls)
        val field: NodeFocusedField = NodeFocusedField(finder, "com.breaker.own")

        init {
            node.holdText(text)
            node.selectionStart = start
            node.selectionEnd = end
            node.hintText = hint
        }
    }

    /** Commit "Hi" and assert it is accepted with exactly [expectedText] and the cursor at [expectedCursor]. */
    private fun expectText(label: String, rig: Rig, expectedText: String, expectedCursor: Int) {
        val result: FieldCommit = rig.field.commitText("Hi")
        assertEquals("commit/accessibility: " + label + ": the insert must be accepted", FieldCommit.ACCEPTED, result)
        assertEquals("commit/accessibility: " + label + ": wrong new text", listOf(expectedText), rig.node.setTextArguments)
        assertEquals(
            "commit/accessibility: " + label + ": wrong cursor",
            listOf(Pair(expectedCursor, expectedCursor)),
            rig.node.setSelectionArguments,
        )
    }

    @Test
    fun `a text equal to the hint is the hint when no selection is reported`() {
        for ((start, end) in listOf(Pair(-1, -1), Pair(-1, 0), Pair(0, -1), Pair(3, -1), Pair(Int.MIN_VALUE, 9))) {
            assertTrue(
                "commit/accessibility: no selection as " + start + " and " + end + " must count as the hint",
                InsertPlan.isHint(HINT, start, end, HINT),
            )
        }
    }

    @Test
    fun `a text equal to the hint is the hint when the cursor is at zero`() {
        assertTrue("commit/accessibility: a cursor at 0 must count as the hint", InsertPlan.isHint(HINT, 0, 0, HINT))
    }

    @Test
    fun `a text equal to the hint is the user's own with any other cursor or selection`() {
        for ((start, end) in listOf(Pair(9, 9), Pair(1, 1), Pair(0, 9), Pair(9, 0), Pair(8, 9))) {
            assertFalse(
                "commit/accessibility: " + start + " to " + end + " must count as the user's own words",
                InsertPlan.isHint(HINT, start, end, HINT),
            )
        }
    }

    @Test
    fun `a text equal to the hint is the hint when a start or an end lies behind the text`() {
        // The text is 9 units long, so 10 is the first position that cannot belong to it.
        val behind = listOf(Pair(10, 10), Pair(99, 99), Pair(0, 10), Pair(10, 0), Pair(9, 10), Pair(10, 9), Pair(Int.MAX_VALUE, Int.MAX_VALUE))
        for ((start, end) in behind) {
            assertTrue(
                "commit/accessibility: " + start + " to " + end + " lies behind the text and must count as the hint",
                InsertPlan.isHint(HINT, start, end, HINT),
            )
        }
    }

    @Test
    fun `only a text exactly equal to the hint is the hint`() {
        for (text in listOf("Type", "Type here ", "type here", "Type here Hi", "abc")) {
            assertFalse("commit/accessibility: the text '" + text + "' must not count as the hint", InsertPlan.isHint(text, -1, -1, HINT))
        }
    }

    @Test
    fun `a missing or an empty hint matches no text`() {
        assertFalse("commit/accessibility: a missing hint must not match a text", InsertPlan.isHint("abc", -1, -1, null))
        assertFalse("commit/accessibility: an empty hint must not match a text", InsertPlan.isHint("abc", -1, -1, ""))
        assertFalse("commit/accessibility: an empty text must not count as an empty hint", InsertPlan.isHint("", 0, 0, ""))
    }

    @Test
    fun `a hint returned as text with no selection is not kept`() {
        // The base is "": "" + "Hi" + ""; the cursor is 0 + 2.
        expectText("no selection", Rig(HINT, -1, -1, HINT), "Hi", 2)
    }

    @Test
    fun `a hint returned as text with the cursor at zero is not kept`() {
        expectText("cursor at zero", Rig(HINT, 0, 0, HINT), "Hi", 2)
    }

    @Test
    fun `a hint returned as text with the cursor behind it is not kept`() {
        expectText("one behind the end", Rig(HINT, 10, 10, HINT), "Hi", 2)
        expectText("far behind the end", Rig(HINT, 42, 42, HINT), "Hi", 2)
    }

    @Test
    fun `another text stays with the cursor behind it and the insert goes to its end`() {
        // "abc" + "Hi"; the cursor is 3 + 2. The hint is read once and does not match.
        val rig = Rig("abc", 42, 42, HINT)
        expectText("another text, cursor behind it", rig, "abcHi", 5)
        assertEquals("commit/accessibility: the hint must be read once", 1, rig.node.hintTextReads)
    }

    @Test
    fun `the hint is not in the sent text`() {
        for ((start, end) in listOf(Pair(-1, -1), Pair(0, 0), Pair(10, 10), Pair(0, 42), Pair(42, 0))) {
            val rig = Rig(HINT, start, end, HINT)
            rig.field.commitText("Hi")
            assertEquals("commit/accessibility: one text must be sent for " + start + " to " + end, 1, rig.node.setTextCalls)
            assertFalse(
                "commit/accessibility: the sent text must not hold the hint for " + start + " to " + end,
                rig.node.setTextArguments.any { it.contains(HINT) },
            )
        }
    }

    @Test
    fun `the hint is not in the log`() {
        // Each place that names the hint is pinned: its declaration, its one read and the comparison.
        // `PrivacyScanTest` refuses every log, print and message call in the same files.
        val names = Regex("""\b(hint|hintText)\b""")
        val sources: Map<String, String> = SourceFiles.mainSources()
        val found: Map<String, Int> = sources.mapValues { SourceFiles.countIn(it.value, names) }.filterValues { it > 0 }
        val pinned: Map<String, Int> =
            mapOf("FieldNode.kt" to 1, "InsertPlan.kt" to 2, "NodeFocusedField.kt" to 3, "adapter/AndroidFieldNode.kt" to 2)
        assertEquals("commit/accessibility: the hint is named in a place that is not pinned", pinned, found)

        val planted: String = sources.getValue("NodeFocusedField.kt") + "\nfun planted(hint: String) { Log.d(TAG, hint) }\n"
        assertEquals("commit/accessibility: a logged hint must be counted", 5, SourceFiles.countIn(planted, names))
    }

    @Test
    fun `the user's own words equal to the hint stay when the cursor is at the end`() {
        // "Type here" + "Hi"; the cursor is 9 + 2. The hint is not even read.
        val rig = Rig(HINT, 9, 9, HINT)
        expectText("own words", rig, "Type hereHi", 11)
        assertEquals("commit/accessibility: the hint must not be read when the cursor rules it out", 0, rig.node.hintTextReads)
    }

    @Test
    fun `another text stays with no selection and with the cursor at zero`() {
        // "abc" + "Hi", cursor 3 + 2; and "Hi" + "abc", cursor 0 + 2.
        expectText("another text, no selection", Rig("abc", -1, -1, HINT), "abcHi", 5)
        expectText("another text, cursor at zero", Rig("abc", 0, 0, HINT), "Hiabc", 2)
    }

    @Test
    fun `a missing hint leaves the text as it is and asks for no second refresh`() {
        val rig = Rig("abc", -1, -1, null)
        expectText("missing hint", rig, "abcHi", 5)
        assertEquals("commit/accessibility: the node must be refreshed once", 1, rig.node.refreshCalls)
        assertEquals("commit/accessibility: the text must be read once", 1, rig.node.textReads)
        assertEquals("commit/accessibility: the hint must be read once", 1, rig.node.hintTextReads)
        assertTrue(
            "commit/accessibility: the refresh must come before the hint read",
            rig.calls.indexOf(FakeFieldNode.REFRESH) < rig.calls.indexOf(FakeFieldNode.READ_HINT_TEXT),
        )
    }

    @Test
    fun `an empty hint changes nothing and an empty text asks for no hint`() {
        expectText("empty hint", Rig("abc", -1, -1, ""), "abcHi", 5)
        val empty = Rig("", 0, 0, HINT)
        expectText("empty text", empty, "Hi", 2)
        assertEquals("commit/accessibility: an empty text must not have the hint read", 0, empty.node.hintTextReads)
    }

    @Test
    fun `the length limit does not count a hint returned as text`() {
        // "Hi" is 2 units and the limit is 2; with the hint kept it would be 11 units and refused.
        val rig = Rig(HINT, -1, -1, HINT)
        rig.node.maxTextLength = 2
        expectText("limit of two", rig, "Hi", 2)
    }

    @Test
    fun `with the hint flag on neither the text nor the hint is read`() {
        val rig = Rig(HINT, -1, -1, HINT)
        rig.node.isShowingHint = true
        expectText("flag on", rig, "Hi", 2)
        assertEquals("commit/accessibility: the text must not be read with the flag on", 0, rig.node.textReads)
        assertEquals("commit/accessibility: the hint must not be read with the flag on", 0, rig.node.hintTextReads)
    }

    @Test
    fun `a password field has neither its text nor its hint read`() {
        val rig = Rig(HINT, -1, -1, HINT)
        rig.node.isPassword = true
        assertEquals("commit/accessibility: a password field must be refused", FieldCommit.REFUSED, rig.field.commitText("Hi"))
        assertEquals("commit/accessibility: a password field's text must not be read", 0, rig.node.textReads)
        assertEquals("commit/accessibility: a password field's hint must not be read", 0, rig.node.hintTextReads)
        assertEquals("commit/accessibility: a password field must not be written to", 0, rig.node.setTextCalls)
    }

    @Test
    fun `a hint read that throws is a refusal and the node goes back once`() {
        val inner: FakeFieldNode = Rig(HINT, -1, -1, HINT).node
        val failing = FailingMemberNode(inner, setOf(FakeFieldNode.READ_HINT_TEXT))
        val field = NodeFocusedField(FakeFocusedNodeFinder(failing), "com.breaker.own")

        assertEquals("commit/accessibility: a throwing hint read must be a refusal", FieldCommit.REFUSED, field.commitText("Hi"))
        assertEquals("commit/accessibility: the hint read must have been reached", 1, inner.hintTextReads)
        assertEquals("commit/accessibility: nothing may be written after it", 0, inner.setTextCalls)
        assertEquals("commit/accessibility: the node must be given back once", 1, inner.releaseCalls)
    }

    @Test
    fun `a field that is turned away has neither its text nor its hint read`() {
        val turnedAway: Map<String, (FakeFieldNode) -> Unit> = mapOf(
            "own package" to { node: FakeFieldNode -> node.packageName = "com.breaker.own" },
            "not editable" to { node: FakeFieldNode -> node.isEditable = false },
            "not enabled" to { node: FakeFieldNode -> node.isEnabled = false },
            "refresh answers false" to { node: FakeFieldNode -> node.refreshResult = false },
        )
        for ((label, configure) in turnedAway) {
            val rig = Rig(HINT, -1, -1, HINT)
            configure(rig.node)
            assertEquals("commit/accessibility: " + label + ": the field must be refused", FieldCommit.REFUSED, rig.field.commitText("Hi"))
            assertEquals("commit/accessibility: " + label + ": the text must not be read", 0, rig.node.textReads)
            assertEquals("commit/accessibility: " + label + ": the hint must not be read", 0, rig.node.hintTextReads)
        }
    }

    @Test
    fun `reading the hint of the double moves only its own counter`() {
        val node = FakeFieldNode()
        node.hintText = HINT
        assertEquals("commit/accessibility: setting the hint must not count as a read", 0, node.hintTextReads)

        assertEquals("commit/accessibility: the hint read must return the hint that is set", HINT, node.hintText)
        assertEquals("commit/accessibility: the hint counter must move by one", 1, node.hintTextReads)
        assertEquals("commit/accessibility: no other counter may move", List(13) { 0 }, node.counts())
        assertEquals("commit/accessibility: the call list must name the hint read", listOf(FakeFieldNode.READ_HINT_TEXT), node.calls)
    }
}
