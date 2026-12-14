package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.RateLimitResult
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The open rule of [orGoOn]: a block that says the limit could not be checked ([LimitBlock.StoreDown]) goes away on a
 * route that is open, and stays on a route that is closed. Every other block is kept on both kinds of route.
 */
internal class RateLimitOpenRuleTest {

    @Test
    fun `a store down block goes on when the route is open`() {
        assertNull("sync-api: a store down block is no block on an open route", LimitBlock.StoreDown.orGoOn(false))
    }

    @Test
    fun `a store down block stays when the route is closed`() {
        assertSame(
            "sync-api: a store down block stays on a closed route",
            LimitBlock.StoreDown,
            LimitBlock.StoreDown.orGoOn(true),
        )
    }

    @Test
    fun `an over block stays on an open route`() {
        val over = LimitBlock.Over(RateLimitResult.Refused(5))
        assertSame("sync-api: a refusal is kept on an open route", over, over.orGoOn(false))
    }

    @Test
    fun `no block stays no block`() {
        val none: LimitBlock? = null
        assertNull("sync-api: no block on an open route", none.orGoOn(false))
        assertNull("sync-api: no block on a closed route", none.orGoOn(true))
    }
}
