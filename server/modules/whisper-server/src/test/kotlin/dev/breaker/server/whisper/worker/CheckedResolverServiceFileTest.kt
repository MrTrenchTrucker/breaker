package dev.breaker.server.whisper.worker

import java.io.File
import java.net.spi.InetAddressResolverProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// In a test run the provider of the test resources is the one the JDK takes, so no connection can show that the
// main service file is right. It is read here instead. Gradle runs tests with the module folder as the working
// directory.
internal class CheckedResolverServiceFileTest {

    private val serviceFile = "META-INF/services/java.net.spi.InetAddressResolverProvider"

    private fun providersIn(resources: String): List<String> {
        val file = File(resources, serviceFile)
        assertTrue("whisper-server: the service file must exist: ${file.absolutePath}", file.isFile)
        return file.readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
    }

    @Test
    fun `the main service file names the checked resolver and nothing else`() {
        assertEquals(
            "whisper-server: without this line every name is looked up unchecked",
            listOf(CheckedResolverProvider::class.java.name),
            providersIn("src/main/resources"),
        )
    }

    @Test
    fun `the named class can be made the way the JDK makes it`() {
        val provider = Class.forName(providersIn("src/main/resources").single()).getConstructor().newInstance()
        assertTrue("whisper-server: it must be a resolver provider", provider is InetAddressResolverProvider)
    }

    @Test
    fun `the test service file names the made-up names`() {
        assertEquals(listOf(MadeUpNamesProvider::class.java.name), providersIn("src/test/resources"))
    }
}
