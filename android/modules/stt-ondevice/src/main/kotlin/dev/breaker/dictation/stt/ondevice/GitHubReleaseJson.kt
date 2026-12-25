package dev.breaker.dictation.stt.ondevice

/** One file of a GitHub release. [digest] is the text GitHub publishes, or null when it publishes none. */
internal class GitHubAsset(val id: Long, val name: String, val size: Long, val state: String, val digest: String?)

/**
 * Reads the files out of GitHub's answer for one release, strictly: one file that does not hold what it must
 * refuses the whole answer. Members not named here are ignored.
 */
internal object GitHubReleaseJson {

    /** The files of the release in [bytes], in GitHub's order, or null when the answer is not a release. */
    fun decode(bytes: ByteArray): List<GitHubAsset>? {
        val root = StrictJson.readObject(bytes) ?: return null
        val listed = (root["assets"] as? JsonValue.Items)?.items ?: return null
        return listed.map { assetOf(it) ?: return null }
    }

    private fun assetOf(value: JsonValue): GitHubAsset? {
        val item = value as? JsonValue.Members ?: return null
        val digest = when (val published = item["digest"]) {
            null, JsonValue.Null -> null
            else -> published.asText() ?: return null
        }
        return GitHubAsset(
            id = item["id"].asWholeNumber() ?: return null,
            name = item["name"].asText() ?: return null,
            size = item["size"].asWholeNumber() ?: return null,
            state = item["state"].asText() ?: return null,
            digest = digest,
        )
    }
}
