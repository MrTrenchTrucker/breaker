package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.DeviceRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The device rows as list items: the fields, the current row, the order, and the phone's date text for the last-seen time. */
class DevicesItemsTest {

    private val rows = listOf(
        DeviceRow(id = 11L, name = "Kitchen tablet", lastSeenMs = 1_000L, current = false),
        DeviceRow(id = 12L, name = null, lastSeenMs = 2_000L, current = true),
        DeviceRow(id = 13L, name = "Office", lastSeenMs = 3_000L, current = false),
    )

    private val dateText: (Long) -> String = { millis -> "day-$millis" }

    @Test
    fun `each item keeps its id and its name and gets the date text of its own last-seen time`() {
        val first = itemsOf(rows, dateText)[0]

        assertEquals(11L, first.id)
        assertEquals("Kitchen tablet", first.name)
        assertEquals("day-1000", first.lastSeenText)
    }

    @Test
    fun `the date text is taken from the last-seen time and not from the id`() {
        assertEquals(listOf("day-1000", "day-2000", "day-3000"), itemsOf(rows, dateText).map { it.lastSeenText })
    }

    @Test
    fun `the current row is the phone's own row and no other row is marked`() {
        assertEquals(listOf(false, true, false), itemsOf(rows, dateText).map { it.thisPhone })
    }

    @Test
    fun `the order of the rows is kept`() {
        assertEquals(listOf(11L, 12L, 13L), itemsOf(rows, dateText).map { it.id })
    }

    @Test
    fun `a null name is kept as null`() {
        assertNull(itemsOf(rows, dateText)[1].name)
    }

    @Test
    fun `a row with a created time gets the date text of that time as its created text`() {
        val created = listOf(DeviceRow(id = 21L, name = null, lastSeenMs = 1_000L, current = false, createdAtMs = 5_000L))
        assertEquals("day-5000", itemsOf(created, dateText)[0].createdText)
    }

    @Test
    fun `a row without a created time has no created text`() {
        assertEquals(listOf<String?>(null, null, null), itemsOf(rows, dateText).map { it.createdText })
    }
}
