package dev.breaker.dictation.audio

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The reason an open was refused, from the two facts the platform gives:
 * whether the permission is missing, and whether the microphone did not start
 * recording. Permission is named first; a microphone that did not start is in
 * use; anything else is a device failure.
 */
class OpenRefusalReasonTest {

    @Test
    fun `a refused permission gives the permission reason`() {
        assertEquals(
            "audio: a refused permission must give the permission reason",
            MicSourceException.Reason.PERMISSION_DENIED,
            openRefusalReason(permissionRefused = true, notRecording = false),
        )
    }

    @Test
    fun `a microphone that did not start gives the in-use reason`() {
        assertEquals(
            "audio: a microphone that did not start must give the in-use reason",
            MicSourceException.Reason.IN_USE_AT_OPEN,
            openRefusalReason(permissionRefused = false, notRecording = true),
        )
    }

    @Test
    fun `neither fact is a device failure`() {
        assertEquals(
            "audio: neither fact must be a device failure",
            MicSourceException.Reason.DEVICE_FAILED,
            openRefusalReason(permissionRefused = false, notRecording = false),
        )
    }

    @Test
    fun `permission is named first when both facts hold`() {
        assertEquals(
            "audio: permission must be named first when both facts hold",
            MicSourceException.Reason.PERMISSION_DENIED,
            openRefusalReason(permissionRefused = true, notRecording = true),
        )
    }
}
