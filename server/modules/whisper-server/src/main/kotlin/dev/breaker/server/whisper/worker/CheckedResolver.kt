package dev.breaker.server.whisper.worker

import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.stream.Stream

// The HTTP client looks a name up by itself for each call, so a check made before the call can see another
// address than the call uses. The check sits in the resolver of the process instead: the client gets no address
// that was not checked. The URL keeps the name, so the Host header and the certificate check stay on the name.

/** True once the JDK has taken [CheckedResolverProvider] as the resolver of this process. */
@Volatile
private var providerInUse = false

/** The host names of the environment lines, each in its exact spelling. */
@Volatile
private var environmentNames: Set<String> = emptySet()

/**
 * The JDK finds this class through META-INF/services and calls [get] once, at the first name lookup of the
 * process. [over] puts a resolver between the check and the built-in one; a test uses it for made-up names.
 */
class CheckedResolverProvider internal constructor(
    private val over: (InetAddressResolver) -> InetAddressResolver,
) : InetAddressResolverProvider() {

    constructor() : this({ builtin -> builtin })

    override fun get(configuration: InetAddressResolverProvider.Configuration): InetAddressResolver {
        val checked = CheckedResolver(over(configuration.builtinResolver()))
        providerInUse = true
        return checked
    }

    override fun name(): String = "whisper-server checked names"
}

/**
 * Asks [system] and refuses a name when ANY of its addresses is refused: the client may pick any of them.
 * Only the names of the environment lines pass unchecked, since whoever writes those lines owns the machine.
 */
internal class CheckedResolver(private val system: InetAddressResolver) : InetAddressResolver {

    override fun lookupByName(host: String, lookupPolicy: InetAddressResolver.LookupPolicy): Stream<InetAddress> {
        val trusted = environmentNames
        if (host in trusted) return system.lookupByName(host, lookupPolicy)
        // Another spelling of an environment name is asked for in the environment's own spelling, because a name
        // server may tell upper and lower case apart.
        val asked = trusted.firstOrNull { it.equals(host, ignoreCase = true) } ?: host
        val addresses = system.lookupByName(asked, lookupPolicy).toList()
        if (addresses.any { isRefusedAddress(it) }) {
            throw UnknownHostException("whisper-server: the name leads to an address that is not allowed")
        }
        return addresses.stream()
    }

    override fun lookupByAddress(addr: ByteArray): String = system.lookupByAddress(addr)
}

/**
 * Stops the start when names are looked up unchecked, for example when the service file is missing from the
 * build. From then on [environmentHosts], the hosts of the environment lines as the client gets them, are let
 * through unchecked in exactly this spelling. A host that [checkedSpelling] could not spell in another way, for
 * example one without a letter, is checked like every other name.
 */
internal fun requireCheckedResolver(environmentHosts: Set<String>) {
    try {
        InetAddress.getByName("localhost")
    } catch (e: UnknownHostException) {
        // The lookup only makes the JDK load its resolver; its answer does not matter.
    }
    check(providerInUse) { "whisper-server: the checked name resolver is not in use" }
    environmentNames = environmentHosts.filter { otherSpelling(it, environmentHosts) != null }.toSet()
}

/**
 * The address to call for a SAVED service at [uri]. The resolver sees names, not who asks, and the JDK keeps its
 * answers for a time under the exact spelling of the name. A saved address with the host name of an environment
 * line therefore gets the case of one letter turned: the same name for every name server and certificate, but one
 * that is checked. Every other address comes back as it is. The Host header then shows the turned letter, so a
 * service that compares its host list letter by letter refuses the call.
 */
internal fun checkedSpelling(uri: URI): URI {
    val host = uri.host
    val trusted = environmentNames
    if (host == null || host !in trusted) return uri
    val spelled = checkNotNull(otherSpelling(host, trusted)) { "whisper-server: the name has no checked spelling" }
    val text = uri.toString()
    val hostStart = text.indexOf("://") + 3 + (uri.rawUserInfo?.let { it.length + 1 } ?: 0)
    return URI.create(text.replaceRange(hostStart, hostStart + host.length, spelled))
}

/** [host] with the case of its first possible letter turned, so that it is not in [taken]; null when there is none. */
private fun otherSpelling(host: String, taken: Set<String>): String? {
    for (at in host.indices) {
        val turned = when (val character = host[at]) {
            in 'a'..'z' -> character.uppercaseChar()
            in 'A'..'Z' -> character.lowercaseChar()
            else -> continue
        }
        val spelled = host.replaceRange(at, at + 1, turned.toString())
        if (spelled !in taken) return spelled
    }
    return null
}
