package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.LocalModelStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * What a model's Settings row asks: whether the model can be used, not only whether its archive is there. A copy that
 * cannot be used has to be offered for download, because a take answers that the model is missing.
 */
internal class ModelRowReadyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val files = listOf("encoder-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.onnx", "joiner-epoch-99-avg-1.int8.onnx", "tokens.txt")

    private fun file(path: String): File = File(tmp.root, "models/small/$path").apply { parentFile.mkdirs() }

    @Test
    fun `a copy that is there but cannot be used is not ready, and is ready again when it is whole`() {
        val store = LocalModelStore(File(tmp.root, "models"))
        val rows = StoreModelReady(store) { "parakeet" }
        file(LocalModelStore.ARCHIVE_NAME).writeText("x")
        for (name in files) file("${LocalModelStore.EXTRACTED_DIR}/$name").writeText("x")
        val answers = ArrayList<Pair<Boolean, Boolean>>()
        fun ask() = answers.add(store.isInstalled("small") to rows.isReadyFor("small"))
        ask()
        file("${LocalModelStore.EXTRACTED_DIR}/tokens.txt").writeText("")
        ask()
        file("${LocalModelStore.EXTRACTED_DIR}/tokens.txt").writeText("x")
        ask()
        assertEquals("app: the archive is there each time, the model is ready only when it is whole", listOf(true to true, true to false, true to true), answers)
    }
}
