package dev.breaker.server.modelmirror.upstream

import java.net.URI
import java.time.Duration

/** The one repository the models come from. */
internal const val UPSTREAM_REPO = "k2-fsa/sherpa-onnx"

internal const val API_HOST = "api.github.com"

/** Where the API sends a download on to. */
internal const val ASSET_HOST = "release-assets.githubusercontent.com"

internal const val RELEASES_URL = "https://$API_HOST/repos/$UPSTREAM_REPO/releases"

private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(15)
private val READ_TIMEOUT: Duration = Duration.ofSeconds(60)

/** A request to the upstream with [headers] and the name this program goes by. It never holds a token. */
internal fun upstreamRequest(url: String, headers: Map<String, String>): UpstreamRequest =
    UpstreamRequest(url, headers + ("User-Agent" to "breaker-model-mirror"), CONNECT_TIMEOUT, READ_TIMEOUT)

/**
 * Whether a download may ask [address]: https on port 443 with no user-info, and the host of its turn, which is the API
 * for the first request ([redirects] = 0) and the asset host for every one after it.
 */
internal fun isUpstreamAddress(address: URI, redirects: Int): Boolean =
    address.scheme == "https" &&
        address.host == (if (redirects == 0) API_HOST else ASSET_HOST) &&
        address.rawUserInfo == null &&
        (address.port == -1 || address.port == 443)
