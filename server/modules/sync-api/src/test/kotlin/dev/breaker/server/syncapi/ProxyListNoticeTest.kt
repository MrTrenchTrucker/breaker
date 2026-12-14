package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.parseTrustedProxies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyListNoticeTest {

    @Test
    fun `an empty list with the limits on returns the notice`() {
        assertEquals(PROXY_LIST_NOTICE, proxyListNotice(parseTrustedProxies(null), true))
    }

    @Test
    fun `an empty list with the limits off returns no notice`() {
        assertNull(proxyListNotice(parseTrustedProxies(null), false))
    }

    @Test
    fun `a list with one entry and the limits on returns no notice`() {
        assertNull(proxyListNotice(parseTrustedProxies("10.0.0.1"), true))
    }

    @Test
    fun `a list with one entry and the limits off returns no notice`() {
        assertNull(proxyListNotice(parseTrustedProxies("10.0.0.1"), false))
    }

    @Test
    fun `the notice names the variable and holds no digit`() {
        assertTrue("sync-api: the notice names the variable", PROXY_LIST_NOTICE.contains("BREAKER_TRUSTED_PROXIES"))
        assertTrue("sync-api: the notice holds no digit", PROXY_LIST_NOTICE.none { it.isDigit() })
    }
}
