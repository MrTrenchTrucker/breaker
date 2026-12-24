package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.admin.adminDeleteAccountRoute
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.syncApiModule
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `main` needs sockets, so its lines are pinned by text, and the two installs are run side by side. */
internal class AccountDeleteWiringTest : TempDatabaseTest() {

    private val main = File("src/main/kotlin/dev/breaker/server/syncapi/SyncApiMain.kt").readText()

    @Test
    fun `main builds the deleter and mounts the route on the public server`() {
        assertTrue("val accountDeleter = accountDeleter(System.getenv(), accountStore, tokenStore, serviceKey)" in main)
        val public = main.substringAfter("val publicServer").substringBefore("publicServer.start")
        assertTrue("syncApiModule(" in public.substringBefore("adminDeleteAccountRoute(tokenStore, accountDeleter)"))
        assertTrue("adminDeleteAccountRoute(tokenStore, accountDeleter)" in public)
    }

    @Test
    fun `main clears old bytes after the open and before the listeners`() {
        val between = main.substringAfter("val db = SqliteDatabase.open(").substringBefore("internalServer.start")
        assertTrue("runBlocking { clearOldBytes(db, config.dbPath) }" in between)
    }

    @Test
    fun `main starts the sweep on the job that stops with the others`() {
        assertTrue("CoroutineScope(Dispatchers.Default + sweepJob).launch { runAccountDeleteSweep(accountDeleter) }" in main)
    }

    @Test
    fun `the route stands beside the public module`() {
        val rig = DeleteRig(openTemp())
        val (rootId, _) = rig.seed()
        val admin = rig.session(rootId)
        runBlocking {
            testApplication {
                application {
                    syncApiModule(
                        rig.accounts,
                        rig.tokens,
                        SyncRouteTestSupport.newStore(rig.temp),
                        HandoffFixtures.handoffStore(rig.temp, rig.tokens, AccountFixtures.fixedClock),
                    )
                    adminDeleteAccountRoute(rig.tokens, rig.deleter())
                }
                val deleted = client.post("/v1/admin/delete-account") {
                    header(HttpHeaders.Authorization, "Bearer $admin")
                    contentType(ContentType.Application.Json)
                    setBody(deleteBody(TARGET))
                }
                assertEquals(HttpStatusCode.OK, deleted.status)
            }
        }
    }
}
