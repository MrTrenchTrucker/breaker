package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import java.io.File

/**
 * The receipt of a stored training sample, read from the file both sides share:
 * shared/modules/api-contracts/examples/training_sample_receipt.json. The server's TrainingReceiptExampleTest proves
 * that its route writes exactly this text, so the phone's tests answer with the server's words and not with words made
 * up here. Not a test class.
 */
internal object TrainingReceiptExample {
    const val ID: String = "sample-0001"
    const val KIND: String = "wake"
    const val SIZE: Int = 64_044

    /** The body as the server's route writes it. */
    val body: String by lazy {
        val root: File = generateSequence(AppSourceFiles.moduleRoot) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("app: no folder with settings.gradle.kts at or above ${AppSourceFiles.moduleRoot}")
        File(root, "shared/modules/api-contracts/examples/training_sample_receipt.json").readText(Charsets.UTF_8).removeSuffix("\n")
    }

    /** The same body for another sample. */
    fun of(kind: String, id: String, size: Int): String =
        swap(swap(swap(body, "\"$ID\"", "\"$id\""), "\"$KIND\"", "\"$kind\""), ":$SIZE,", ":$size,")

    /** [text] with its one [from] replaced by [to]; it fails when the text does not hold [from] exactly once. */
    fun swap(text: String, from: String, to: String): String {
        check(text.split(from).size == 2) { "app: the receipt does not hold $from exactly once" }
        return text.replace(from, to)
    }
}
