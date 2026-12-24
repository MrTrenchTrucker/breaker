package dev.breaker.server.whisper.worker

import java.net.InetAddress
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.stream.Stream

// The names CheckedResolverConnectTest connects to. The JDK keeps answers for a time, so each test has names of
// its own. In every mixed answer the loopback address comes first: a resolver that lets such a name through sends
// the call to the fake service of the test, and nothing leaves the machine.
private val LOOPBACK_ONLY = listOf("127.0.0.1")
private val LOOPBACK_THEN_LINK_LOCAL = listOf("127.0.0.1", "169.254.1.1")

private val MADE_UP_NAMES: Map<String, List<String>> = mapOf(
    "job-loopback.test" to LOOPBACK_ONLY,
    "job-mixed.test" to LOOPBACK_THEN_LINK_LOCAL,
    "check-loopback.test" to LOOPBACK_ONLY,
    "check-mixed.test" to LOOPBACK_THEN_LINK_LOCAL,
    "speech-line.test" to LOOPBACK_THEN_LINK_LOCAL,
    "sync-line.test" to LOOPBACK_THEN_LINK_LOCAL,
    "3com-line.test" to LOOPBACK_THEN_LINK_LOCAL,
    "good-line.test" to LOOPBACK_ONLY,
)

/** Answers the made-up names, in exactly this spelling, and leaves every other name to [builtin]. */
private class MadeUpNames(private val builtin: InetAddressResolver) : InetAddressResolver {

    // The addresses carry the name that was asked for, like the answers of the built-in resolver.
    override fun lookupByName(host: String, lookupPolicy: InetAddressResolver.LookupPolicy): Stream<InetAddress> {
        val addresses = MADE_UP_NAMES[host] ?: return builtin.lookupByName(host, lookupPolicy)
        return addresses.map { InetAddress.getByAddress(host, InetAddress.ofLiteral(it).address) }.stream()
    }

    override fun lookupByAddress(addr: ByteArray): String = builtin.lookupByAddress(addr)
}

/**
 * The resolver provider of the test run. The JDK takes the first provider on the class path, and the test
 * resources stand before the main ones. This one hands out the resolver of the real [CheckedResolverProvider] and
 * only puts the made-up names under its check.
 */
class MadeUpNamesProvider : InetAddressResolverProvider() {

    override fun get(configuration: InetAddressResolverProvider.Configuration): InetAddressResolver =
        CheckedResolverProvider { builtin -> MadeUpNames(builtin) }.get(configuration)

    override fun name(): String = "whisper-server made-up names"
}
