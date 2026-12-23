package dev.breaker.dictation.wiring

import android.content.Context
import android.content.pm.PackageInfo
import dev.breaker.dictation.updater.ApkVersionCodeReader
import java.io.File

/**
 * Reads the version code of one APK file through the package manager, the code the system installs that file
 * under. The archive is parsed by the platform, not by this app. Null when the platform cannot parse the file.
 *
 * This file names Android types, so the JVM cannot run it; its source pins are in ApkVersionCodeReaderGateTest.
 */
class AndroidApkVersionCodeReader(private val context: Context) : ApkVersionCodeReader {

    override fun read(apk: File): Long? {
        val info: PackageInfo = context.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return null
        return info.longVersionCode
    }
}
