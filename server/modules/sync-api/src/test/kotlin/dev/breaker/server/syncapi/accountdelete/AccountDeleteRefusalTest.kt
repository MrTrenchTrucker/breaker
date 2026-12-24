package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.db.TempDatabaseTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val UNAUTHORIZED = """{"error":"unauthorized","message":"Invalid or missing token"}"""
private const val FORBIDDEN = """{"error":"forbidden","message":"Admin role required"}"""
private const val BAD_REQUEST = """{"error":"bad_request","message":"Invalid request body"}"""
private const val NOT_FOUND = """{"error":"not_found","message":"Account not found"}"""
private const val OWN = """{"error":"own_account","message":"You can not delete your own account."}"""
private const val IS_ADMIN = """{"error":"is_admin","message":"Take away the admin role first."}"""
private const val TRAINING_OFF =
    """{"error":"training_off","message":"Training is switched off, so recordings can not be removed. Switch it on, then delete."}"""

/** The checks that answer before anything is changed: status, whole body, and nothing touched. */
internal class AccountDeleteRefusalTest : TempDatabaseTest() {

    private lateinit var rig: DeleteRig
    private var rootId = 0L
    private var targetId = 0L
    private lateinit var admin: String
    private lateinit var targetSession: String

    @Before
    fun setUp() {
        rig = DeleteRig(openTemp())
        val ids = rig.seed()
        rootId = ids.first
        targetId = ids.second
        admin = rig.session(rootId)
        targetSession = rig.session(targetId)
    }

    private fun refused(status: Int, body: String, bearer: String?, request: String, deleter: AccountDeleter = rig.deleter()) {
        val before = rig.rows()
        assertEquals("answer to $request", status to body, rig.post(bearer, request, deleter))
        assertEquals("no table changed", before, rig.rows())
        assertTrue("no server part is asked", rig.speech.calls.isEmpty() && rig.training.calls.isEmpty())
    }

    @Test
    fun `a token store that fails answers the fixed 503`() {
        val deleter = rig.deleter()
        rig.temp.db.close()
        assertEquals(
            503 to """{"error":"unavailable","message":"The service is unavailable, try again later"}""",
            rig.post(admin, deleteBody(TARGET), deleter),
        )
        assertTrue(rig.speech.calls.isEmpty())
    }

    @Test
    fun `no live token answers 401`() {
        refused(401, UNAUTHORIZED, null, deleteBody(TARGET))
        refused(401, UNAUTHORIZED, "not-a-token", deleteBody(TARGET))
    }

    @Test
    fun `a user or an agent without the admin scope answers 403`() {
        val plain = rig.session(rig.register("plain", 3))
        refused(403, FORBIDDEN, plain, deleteBody(TARGET))
        refused(403, FORBIDDEN, rig.agent(rootId), deleteBody(TARGET))
    }

    @Test
    fun `a body over the cap answers 413`() {
        refused(
            413,
            """{"error":"payload_too_large","message":"Request body exceeds maximum allowed size"}""",
            admin,
            deleteBody("a".repeat(4096)),
        )
    }

    @Test
    fun `a body of another shape or a confirm that differs answers 400`() {
        val bodies = listOf(
            deleteBody(TARGET, TARGET.uppercase()),
            deleteBody(TARGET, "root"),
            """{"username":"$TARGET"}""",
            """{"username":"$TARGET","confirm":"$TARGET","more":"x"}""",
            """{"username":7,"confirm":7}""",
            """{"username":null,"confirm":null}""",
            """{"username":"$TARGET","confirm":null}""",
            "[]",
            "",
        )
        for (body in bodies) refused(400, BAD_REQUEST, admin, body)
    }

    @Test
    fun `a name that is not valid or has no account answers 404`() {
        refused(404, NOT_FOUND, admin, deleteBody("no such name"))
        refused(404, NOT_FOUND, admin, deleteBody("nobody"))
    }

    @Test
    fun `the own account answers 409 by name in any case and through an agent token`() {
        refused(409, OWN, admin, deleteBody("root"))
        refused(409, OWN, admin, deleteBody("ROOT"))
        val carol = rig.admin("carol", 4)
        refused(409, OWN, rig.adminAgent(carol), deleteBody("carol"))
    }

    @Test
    fun `an admin account answers 409 and keeps its sessions`() {
        val other = rig.admin("other", 5)
        val session = rig.session(other)
        refused(409, IS_ADMIN, admin, deleteBody("other"))
        assertTrue(rig.live(session))
    }

    @Test
    fun `training that is off with recordings possible answers 409 and ends no session`() {
        refused(409, TRAINING_OFF, admin, deleteBody(TARGET), rig.deleter(TrainingPart.NotKnown))
        assertTrue(rig.live(targetSession))
    }
}
