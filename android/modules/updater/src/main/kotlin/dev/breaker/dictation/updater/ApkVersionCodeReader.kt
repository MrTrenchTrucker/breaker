package dev.breaker.dictation.updater

import java.io.File

/**
 * Reads the version code written inside one APK file, the code the system installs that file under. The
 * Android adapter implements it. It may throw, and it answers null when the file has no readable code; the
 * caller turns a throw or a null into a refusal, so nothing above this port sees the exception.
 */
public fun interface ApkVersionCodeReader {
    fun read(apk: File): Long?
}
