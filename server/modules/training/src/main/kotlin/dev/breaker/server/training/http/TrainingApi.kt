package dev.breaker.server.training.http

import dev.breaker.server.training.store.TrainingStore
import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking

/**
 * The module's public type (modules.toml `public = "TrainingApi"`): the six training operations of
 * openapi.yaml, `GET /health` and the internal erase, closed without an [eraser]. [limits] null: off.
 */
class TrainingApi internal constructor(
    private val store: TrainingStore,
    private val tokens: TokenCheck = FailClosedTokenCheck,
    private val limits: RateLimits? = null,
    private val eraser: AccountEraser = NoAccountEraser,
    private val wakeWorker: () -> Unit = {},
) {
    fun install(app: Application) {
        app.routing { trainingRoutes(store, tokens, limits, wakeWorker); accountEraseRoute(eraser) }
    }
}

/** Starts the Ktor engine. Every io.ktor import of the module lives in this package. */
internal object TrainingEngine {
    fun start(api: TrainingApi, host: String, port: Int, onShutdown: suspend () -> Unit): EmbeddedServer<*, *> {
        val server = embeddedServer(CIO, port = port, host = host) { api.install(this) }
        // The JVM's shutdown hook API takes a Thread; this is the only one, and it runs the
        // coroutine shutdown and returns.
        Runtime.getRuntime().addShutdownHook(Thread { runBlocking { onShutdown() } })
        server.start(wait = false)
        return server
    }
}
