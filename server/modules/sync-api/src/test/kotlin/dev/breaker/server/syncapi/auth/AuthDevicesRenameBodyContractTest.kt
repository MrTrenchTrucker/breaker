package dev.breaker.server.syncapi.auth

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rename 400 example of the openapi contract and the body the rename route answers must say the
 * same message. The route reads BAD_NAME_BODY and the contract carries its own copy of the text, so
 * a change to one of them that leaves the other behind fails here.
 */
internal class AuthDevicesRenameBodyContractTest {

    /** The openapi spec, found from wherever the test runs by walking up to the checkout root. */
    private fun openapiText(): String {
        var dir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("tools/kotlin_test_classes.txt"))) {
            dir = dir.parent
        }
        check(dir != null) { "sync-api test: the checkout root was not found" }
        return Files.readString(dir.resolve("shared/modules/api-contracts/openapi.yaml"))
    }

    @Test
    fun `the rename 400 example and the refused-name body say the same message`() {
        val text = openapiText()
        val sectionStart = text.indexOf("/v1/auth/devices/{id}:")
        assertTrue("the rename path is missing from the contract", sectionStart >= 0)
        val nextPath = text.indexOf("\n  /", sectionStart + 1)
        val section = text.substring(sectionStart, if (nextPath < 0) text.length else nextPath)
        val status400 = section.indexOf("\"400\":")
        assertTrue("the rename 400 is missing from the contract", status400 >= 0)
        val message = Regex("message: \"([^\"]+)\"").find(section.substring(status400))
            ?: throw AssertionError("the rename 400 example carries no message line")
        assertEquals(
            "the refused-name body and the rename 400 example must agree",
            BAD_NAME_BODY,
            "{\"error\":\"bad_request\",\"message\":\"${message.groupValues[1]}\"}",
        )
    }
}
