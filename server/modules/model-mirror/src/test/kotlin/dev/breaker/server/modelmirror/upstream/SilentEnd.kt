package dev.breaker.server.modelmirror.upstream

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.net.spi.URLStreamHandlerProvider

/** The scheme of the addresses [SilentEndProvider] answers: `silent-end://body/<bytes sent>`. */
internal const val SILENT_END = "silent-end"

/** The body length every answer of [SilentEndProvider] declares. */
internal const val SILENT_END_DECLARED = 10

/**
 * A connection whose body just ends after the sent bytes, with no error of its own. The platform's own connection may
 * report a cut body itself, so over the loopback address nobody can see whether the client looks at the length too.
 * The platform finds this provider through `META-INF/services`, so the real client opens it like any other address.
 */
internal class SilentEndProvider : URLStreamHandlerProvider() {
    override fun createURLStreamHandler(protocol: String): URLStreamHandler? =
        if (protocol == SILENT_END) SilentEndHandler() else null
}

private class SilentEndHandler : URLStreamHandler() {
    override fun openConnection(url: URL): URLConnection = SilentEndConnection(url)

    override fun openConnection(url: URL, proxy: Proxy): URLConnection = SilentEndConnection(url)
}

private class SilentEndConnection(address: URL) : HttpURLConnection(address) {
    override fun connect() = Unit

    override fun disconnect() = Unit

    override fun usingProxy(): Boolean = false

    override fun getResponseCode(): Int = HTTP_OK

    override fun getContentLengthLong(): Long = SILENT_END_DECLARED.toLong()

    override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(url.path.removePrefix("/").toInt()))
}
