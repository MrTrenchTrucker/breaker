package dev.breaker.dictation.auth.client

import dev.breaker.shared.api.LoginRequest
import dev.breaker.shared.api.LoginResponse

/**
 * The password sign-ins of one service call. The device name is read once, when the call starts.
 * A name is sent only when the phone's own rule accepts it: one to 64 code points, no control
 * character, no unpaired surrogate and at least one character that is not white space, the same
 * rule the request type applies. When the server answers 400 with the bad_request body to a
 * sign-in that carried the name, that same sign-in is sent once more without it. The fallback
 * happens at most once in a call: every later sign-in of the call goes without the name, and a 400
 * to one of those is an ordinary refusal. The instance is made for one call and is not kept.
 */
internal class LoginSender(
    private val url: String,
    nameOf: () -> String?,
    private val post: (String, ByteArray) -> AuthHttpReply,
) {
    private var name: String? = readName(nameOf)

    /** One sign-in to [url]. The reply is mapped by [ServerAuthReplies.login], the only status mapper. */
    fun login(username: String, verifier: String): LoginResponse {
        val sent = name
        val reply = post(url, RequestEncoder.encodeLogin(LoginRequest(username, verifier, sent)))
        if (sent == null || !isBadRequest(reply)) return ServerAuthReplies.login(reply)
        name = null
        return ServerAuthReplies.login(post(url, RequestEncoder.encodeLogin(LoginRequest(username, verifier, null))))
    }

    private fun readName(nameOf: () -> String?): String? {
        val raw = (try { nameOf() } catch (provider: Exception) { null }) ?: return null
        val accepted = isValidDeviceName(raw) && raw.isNotBlank()
        return if (accepted) raw else null
    }

    /** True for a 400 whose body is a JSON object with the member error set to bad_request. Any other body is not. */
    private fun isBadRequest(reply: AuthHttpReply): Boolean {
        if (reply.status != 400) return false
        return try {
            val tree = JsonValue.parse(String(reply.body, Charsets.UTF_8))
            tree is JsonValue.Obj && tree.map["error"] == JsonValue.Str("bad_request")
        } catch (malformed: Exception) {
            false
        }
    }
}
