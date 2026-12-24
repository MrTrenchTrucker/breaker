package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.Role
import dev.breaker.server.syncapi.admin.adminDeleteAccountRoute
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.tokens.AgentScope
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.util.Collections
import kotlinx.coroutines.runBlocking

/** A server part that records what it is asked and answers what [answer] says. */
internal class FakePart(
    var answer: suspend (accountId: Long, gone: Boolean) -> Boolean = { _, _ -> true },
) : PartEraser {
    val calls: MutableList<Pair<Long, Boolean>> = Collections.synchronizedList(ArrayList())

    override suspend fun erase(accountId: Long, gone: Boolean): Boolean {
        calls.add(accountId to gone)
        return answer(accountId, gone)
    }
}

internal const val TARGET = "zebrafinch"
internal const val TARGET_ID = 7_340_017L

internal fun deleteBody(name: String, confirm: String = name): String = """{"username":"$name","confirm":"$confirm"}"""

/** An admin `root`, the account [TARGET] with the number [TARGET_ID], and the two server parts as fakes. */
internal class DeleteRig(val temp: TempDatabase) {
    val accounts: AccountStore = AccountFixtures.newStore(temp)
    val tokens: TokenStore = TokenFixtures.tokenStore(temp, MutableClock(TokenFixtures.START))
    val store = AccountDeleteStore(accounts, tokens)
    val speech = FakePart()
    val training = FakePart()

    fun register(name: String, seed: Int): Long = TokenFixtures.register(temp, name, seed).accountId

    /** Registers root and the target. */
    fun seed(): Pair<Long, Long> {
        val root = register("root", 1)
        sql("UPDATE sqlite_sequence SET seq = ${TARGET_ID - 1} WHERE name = 'accounts'")
        return root to register(TARGET, 2)
    }

    fun admin(name: String, seed: Int): Long =
        register(name, seed).also { TokenFixtures.setRole(temp, it, Role.ADMIN) }

    fun session(accountId: Long): String = SyncRouteTestSupport.sessionToken(tokens, accountId)

    fun agent(accountId: Long): String = SyncRouteTestSupport.agentToken(tokens, accountId)

    fun adminAgent(accountId: Long): String = runBlocking {
        TokenFixtures.issuedOf(tokens.issueAgent(accountId, AgentScope.ADMIN, "helper", null)).secret.reveal()
    }

    fun live(token: String): Boolean = runBlocking { tokens.resolve(token) } != null

    fun exists(name: String): Boolean = runBlocking { accounts.accountIdOfFolded(name) } != null

    fun sql(text: String) {
        runBlocking { temp.db.transaction { connection -> connection.createStatement().use { it.execute(text) } } }
    }

    fun unfinished(): List<Long> = runBlocking { store.unfinished() }

    fun deleter(
        part: TrainingPart = TrainingPart.On("unused"),
        speechPart: PartEraser = speech,
        trainingEraser: PartEraser = training,
        look: OneTry = OneTry { _, _ -> Tried.NOBODY },
    ) = AccountDeleter(store, part, speechPart, trainingEraser, look) { tokens.usernameOf(it) }

    /** One call of the route: status and whole body. */
    fun post(bearer: String?, body: String, deleter: AccountDeleter = deleter()): Pair<Int, String> {
        var answer: Pair<Int, String>? = null
        runBlocking {
            testApplication {
                application { adminDeleteAccountRoute(tokens, deleter) }
                val response = client.post("/v1/admin/delete-account") {
                    if (bearer != null) header(HttpHeaders.Authorization, "Bearer $bearer")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                answer = response.status.value to response.bodyAsText()
            }
        }
        return checkNotNull(answer)
    }

    /** Every row of every table of the database, each as its cells: numbers as numbers, the rest as text. */
    fun rows(): Map<String, List<List<Any?>>> = runBlocking {
        temp.db.transaction { connection ->
            TestDatabases.tableNames(connection).associateWith { table ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT * FROM \"$table\"").use { result ->
                        val rows = ArrayList<List<Any?>>()
                        while (result.next()) {
                            rows.add(
                                (1..result.metaData.columnCount).map { column ->
                                    when (val value = result.getObject(column)) {
                                        is ByteArray -> String(value, Charsets.ISO_8859_1)
                                        is Number -> value.toLong()
                                        else -> value
                                    }
                                },
                            )
                        }
                        rows
                    }
                }
            }
        }
    }
}
