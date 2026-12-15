package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * One test per case of [isPlainHttpAddress]. An address is plain http only when its scheme is http (any letter case) and it
 * has a host; a blank, unparseable or host-less address is not plain http. The answers are booleans, so no TrainingControl
 * constant applies here.
 */
class TrainingOutcomesPlainHttpTest {

    @Test
    fun `an http address with a host is plain http`() {
        assertEquals("app: http://host is not plain http", true, isPlainHttpAddress("http://host"))
    }

    @Test
    fun `the scheme is read in any letter case and the port and path do not matter`() {
        assertEquals("app: HTTP://host:8080/x is not plain http", true, isPlainHttpAddress("HTTP://host:8080/x"))
    }

    @Test
    fun `an https address is not plain http`() {
        assertEquals("app: https://host counted as plain http", false, isPlainHttpAddress("https://host"))
    }

    @Test
    fun `an empty address is not plain http`() {
        assertEquals("app: an empty address counted as plain http", false, isPlainHttpAddress(""))
    }

    @Test
    fun `a blank address is not plain http`() {
        assertEquals("app: a blank address counted as plain http", false, isPlainHttpAddress("   "))
    }

    @Test
    fun `text that is not a url is not plain http`() {
        assertEquals("app: not a url counted as plain http", false, isPlainHttpAddress("not a url"))
    }

    @Test
    fun `an http address with no host after the scheme is not plain http`() {
        assertEquals("app: http:// counted as plain http", false, isPlainHttpAddress("http://"))
    }

    @Test
    fun `an http address with an empty authority and a path is not plain http`() {
        assertEquals("app: http:///path counted as plain http", false, isPlainHttpAddress("http:///path"))
    }

    @Test
    fun `another scheme is not plain http`() {
        assertEquals("app: ftp://host counted as plain http", false, isPlainHttpAddress("ftp://host"))
    }

    @Test
    fun `surrounding spaces are trimmed before the address is read`() {
        assertEquals("app: a padded http address is not plain http", true, isPlainHttpAddress(" http://host "))
    }

    @Test
    fun `a space inside the host makes the address unparseable and not plain http`() {
        assertEquals("app: an unparseable host counted as plain http", false, isPlainHttpAddress("http://ho st"))
    }
}
