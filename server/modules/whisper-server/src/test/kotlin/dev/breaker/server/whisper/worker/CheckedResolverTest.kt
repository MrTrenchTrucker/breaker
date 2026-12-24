package dev.breaker.server.whisper.worker

import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.spi.InetAddressResolver
import java.util.stream.Stream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A name service that gives [addresses] for every name, or fails with [failure], and records what it is asked. */
private class FakeNameService(
    private val addresses: List<InetAddress> = emptyList(),
    private val failure: UnknownHostException? = null,
) : InetAddressResolver {
    val names = ArrayList<String>()
    val reverse = ArrayList<List<Byte>>()

    override fun lookupByName(host: String, lookupPolicy: InetAddressResolver.LookupPolicy): Stream<InetAddress> {
        names.add(host)
        if (failure != null) throw failure
        return addresses.stream()
    }

    override fun lookupByAddress(addr: ByteArray): String {
        reverse.add(addr.toList())
        return "reverse.test"
    }
}

internal class CheckedResolverTest {

    private val policy = InetAddressResolver.LookupPolicy.of(InetAddressResolver.LookupPolicy.IPV4)

    @After
    fun forgetTheEnvironmentNames() {
        requireCheckedResolver(emptySet())
    }

    private fun named(vararg literals: String): List<InetAddress> =
        literals.map { InetAddress.getByAddress("any.test", InetAddress.ofLiteral(it).address) }

    private fun lookup(service: FakeNameService, host: String): List<InetAddress> =
        CheckedResolver(service).lookupByName(host, policy).toList()

    private fun assertRefusedName(host: String, vararg literals: String) {
        val seen = runCatching { lookup(FakeNameService(named(*literals)), host) }
        val error = seen.exceptionOrNull()
        assertTrue(
            "whisper-server: $host leading to ${literals.toList()} must be refused, seen $seen",
            error is UnknownHostException,
        )
        val text = error.toString()
        assertFalse("whisper-server: the error text must hold no address: $text", literals.any { text.contains(it) })
        assertFalse("whisper-server: the error text must hold no name: $text", text.contains(host))
    }

    @Test
    fun `one refused address refuses the name wherever it stands in the answer`() {
        assertRefusedName("any.test", "169.254.1.1")
        assertRefusedName("any.test", "169.254.1.1", "127.0.0.1")
        assertRefusedName("any.test", "127.0.0.1", "169.254.1.1")
        assertRefusedName("any.test", "10.1.2.3", "127.0.0.1", "fe80::1")
    }

    @Test
    fun `allowed addresses are handed on as the same objects in the same order`() {
        // TLS checks the certificate against the name inside the address object, so a copy would not do.
        val addresses = named("10.1.2.3", "127.0.0.1", "192.168.1.1", "::1")
        val seen = lookup(FakeNameService(addresses), "any.test")
        assertEquals("whisper-server: the same number of addresses", addresses.size, seen.size)
        for (i in addresses.indices) assertSame("whisper-server: address $i", addresses[i], seen[i])
    }

    @Test
    fun `a lookup that fails stays the same failure`() {
        val failure = UnknownHostException("no such name")
        val seen = runCatching { lookup(FakeNameService(failure = failure), "any.test") }.exceptionOrNull()
        assertSame("whisper-server: the failure of the name service is handed on", failure, seen)
    }

    @Test
    fun `an empty answer stays empty`() {
        assertEquals(emptyList<InetAddress>(), lookup(FakeNameService(), "any.test"))
    }

    @Test
    fun `reverse lookups go through unchanged`() {
        val service = FakeNameService()
        val linkLocal = byteArrayOf(169.toByte(), 254.toByte(), 1, 1)
        assertEquals("reverse.test", CheckedResolver(service).lookupByAddress(linkLocal))
        assertEquals(listOf(linkLocal.toList()), service.reverse)
    }

    @Test
    fun `the names of the environment lines pass unchecked and every other name is checked`() {
        requireCheckedResolver(setOf("speech.test", "sync.test"))
        for (host in listOf("speech.test", "sync.test")) {
            val addresses = named("169.254.1.1")
            assertSame("whisper-server: $host passes", addresses[0], lookup(FakeNameService(addresses), host).single())
        }
        for (host in listOf("Speech.test", "SYNC.TEST", "speech.test.", "other.test")) assertRefusedName(host, "169.254.1.1")
    }

    @Test
    fun `another spelling of an environment name is asked for in the spelling of the environment`() {
        requireCheckedResolver(setOf("speech.test"))
        val service = FakeNameService(named("127.0.0.1"))
        lookup(service, "Speech.test")
        lookup(service, "Other.test")
        assertEquals(listOf("speech.test", "Other.test"), service.names)
    }

    @Test
    fun `a saved address with an environment name gets a spelling that is checked`() {
        val names = setOf("speech.test", "3com.test", "Two.test", "two.test")
        requireCheckedResolver(names)
        for (name in names) {
            val spelled = checkedSpelling(URI.create("http://$name:8000/v1")).host
            assertTrue("whisper-server: $spelled must be the same name as $name", spelled.equals(name, ignoreCase = true))
            assertFalse("whisper-server: $spelled must not be a name that passes unchecked", spelled in names)
            assertRefusedName(spelled, "169.254.1.1")
        }
    }

    @Test
    fun `only the host of a saved address is spelled in another way`() {
        requireCheckedResolver(setOf("speech.test"))
        assertEquals(
            "https://Speech.test:8443/speech.test/v1?speech.test",
            checkedSpelling(URI.create("https://speech.test:8443/speech.test/v1?speech.test")).toString(),
        )
        assertEquals(
            "http://speech.test@Speech.test/",
            checkedSpelling(URI.create("http://speech.test@speech.test/")).toString(),
        )
    }

    @Test
    fun `an address with any other host comes back as it is`() {
        requireCheckedResolver(setOf("speech.test"))
        for (text in listOf("http://other.test:8000/v1", "http://SPEECH.test/", "http://10.1.2.3/", "http://[fd00::1]:8000/")) {
            val uri = URI.create(text)
            assertSame("whisper-server: $text must stay as it is", uri, checkedSpelling(uri))
        }
    }

    @Test
    fun `a name that has no other spelling is checked although it stands in the environment`() {
        requireCheckedResolver(setOf("1-2", "7q", "7Q"))
        for (host in listOf("1-2", "7q", "7Q")) assertRefusedName(host, "169.254.1.1")
    }

    @Test
    fun `localhost is found through the checked resolver`() {
        requireCheckedResolver(emptySet())
        assertNotNull(InetAddress.getByName("localhost"))
    }
}
