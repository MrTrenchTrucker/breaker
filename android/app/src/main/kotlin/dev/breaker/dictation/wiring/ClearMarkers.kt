package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import java.io.File

/**
 * The sign-out and sign-in clear markers: two plain files in the app's files directory. Each is set
 * before a clear and removed after; a start-up that finds a marker set finishes the interrupted
 * clear. The sign-out marker guards the tombstones, the cursor, the installed model and a queue without
 * an owner; the sign-in marker guards the
 * queue, cursor, history rows, tombstones and the owner file.
 */
class ClearMarkers(private val filesDir: File) {
    private val signOutMarkerFile: File = File(filesDir, "signout-clear-marker")
    internal val signInMarkerFile: File = File(filesDir, "signin-clear-marker")

    fun setSignOutClearMarker() {
        signOutMarkerFile.writeText("")
    }

    fun clearSignOutClearMarker() {
        signOutMarkerFile.delete()
    }

    fun signOutClearMarkerIsSet(): Boolean = signOutMarkerFile.exists()

    fun setSignInClearMarker() {
        signInMarkerFile.writeText("")
    }

    fun clearSignInClearMarker() {
        signInMarkerFile.delete()
    }

    fun signInClearMarkerIsSet(): Boolean = signInMarkerFile.exists()

    /**
     * D6 gate: the session gate the sync worker drains through. While the sign-in clear is in
     * flight the marker is set and the gate reads null, so no pull or push runs over the
     * half-cleared state; once the marker clears, the session reads again.
     */
    fun sessionGate(addressedSession: () -> AuthSession?): () -> AuthSession? =
        { if (signInClearMarkerIsSet()) null else addressedSession() }
}