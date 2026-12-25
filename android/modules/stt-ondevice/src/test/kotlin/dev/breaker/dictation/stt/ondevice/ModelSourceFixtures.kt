package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals

/**
 * Scripted answers of the two sources. The GitHub text has the shape and the values of the real answer
 * of 2026-12-24, cut down to the files a test needs; nothing here opens a socket.
 */
internal object SourceFixtures {
    const val SERVER = "https://breaker.example:8443"
    const val MANIFEST_URL = "$SERVER/v1/models/manifest.json"
    const val GITHUB_API = "https://api.github.com/repos/k2-fsa/sherpa-onnx"
    const val SPEECH_RELEASE_URL = "$GITHUB_API/releases/tags/asr-models"

    /** The file upstream uploaded again under the same name. */
    const val NEW_ID = 935_169_431L
    const val NEW_SIZE = 488_343_609L
    const val NEW_SHA = "daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8"

    /** The digest of the copy the scripted server holds. */
    val SERVER_SHA = "c0de".repeat(16)

    /** A second past a whole one, so a rounding that starts from the wrong end shows. */
    const val NOW_MILLIS = 1_798_146_000_500L
    const val NOW_SECONDS = 1_798_146_000L

    private const val UPLOADER = """{"login":"someone","id":7,"site_admin":false}"""

    /** One file of a release; [digest] is the raw JSON of the member, so a test can write null or anything else. */
    fun asset(
        name: String = ModelRegistry.PARAKEET.archiveName,
        id: Long = NEW_ID,
        size: Long = NEW_SIZE,
        digest: String = "\"sha256:$NEW_SHA\"",
        state: String = "uploaded",
    ): String =
        """{"url":"$GITHUB_API/releases/assets/$id","id":$id,"node_id":"RA_x","name":"$name","label":"","uploader":$UPLOADER,""" +
            """"content_type":"binary/octet-stream","state":"$state","size":$size,"digest":$digest,"download_count":6417,""" +
            """"created_at":"2026-12-24T15:10:21Z","updated_at":"2026-12-24T15:10:48Z"}"""

    fun release(vararg assets: String): String =
        """{"id":130628817,"author":$UPLOADER,"tag_name":"asr-models","draft":false,"assets":[${assets.joinToString(",")}],""" +
            """"body":"line one\r\nline \"two\"","reactions":{"total_count":3}}"""

    /** One copy the server holds, with the members and the order of the server's own file. */
    fun copy(
        name: String = ModelRegistry.PARAKEET.archiveName,
        sha256: String = SERVER_SHA,
        size: String = "488000000",
        path: String = "/v1/models/files/$sha256",
    ): String =
        """{"archive_name":"$name","sha256":"$sha256","size_bytes":$size,"path":"$path","previous_sha256":null,""" +
            """"digest_source":"github","upstream_release":"asr-models","upstream_asset_id":935169431,""" +
            """"upstream_updated_at":"2026-12-24T15:10:48Z","fetched_at":"2026-12-25T03:00:00Z"}"""

    fun fetching(name: String = ModelRegistry.PARAKEET.archiveName): String =
        """{"archive_name":"$name","started_at":"2026-12-25T03:00:00Z"}"""

    fun manifest(models: List<String> = emptyList(), fetching: List<String> = emptyList()): String =
        """{"format":1,"generated_at":"2026-12-25T03:00:00Z","models":[${models.joinToString(",")}],"fetching":[${fetching.joinToString(",")}]}"""

    /** The opener answers 200 with [text], as a new reply each time the step runs. */
    fun says(text: String): Step = { okBytes(text.toByteArray()) }

    /** The opener answers with [status] and a body nobody may read. */
    fun refuses(status: Int): Step = { reply(status, ThrowIfRead("the body of a $status")) }

    /** GitHub's answer that holds the new upload. */
    val newUpload: Step = says(release(asset()))
}

/** A source over [opener] with the server address [server], at a fixed time of day. */
internal fun sourceOf(opener: HttpOpener, server: String?, elapsed: FakeClock = FakeClock()): ModelSource =
    ModelSource({ server }, opener, { SourceFixtures.NOW_MILLIS }, { elapsed.now })

/** The addresses asked so far, in order. */
internal fun FakeOpener.urls(): List<String> = requests.map { it.url }

internal fun assertRefused(claim: String, reason: SourceReason, result: SourceResult, waitMinutes: Int? = null) =
    assertEquals(claim, SourceResult.Refused(reason, waitMinutes), result)

/** Fails unless [result] is the new upload on GitHub. */
internal fun assertNewUpload(claim: String, result: SourceResult, fellBack: Boolean) {
    val pin = ResolvedPin(
        "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/935169431",
        SourceFixtures.NEW_SHA,
        SourceFixtures.NEW_SIZE,
        PinSource.GITHUB,
    )
    assertEquals(claim, SourceResult.Resolved(pin, fellBack), result)
}
