package dev.breaker.dictation.gates

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pins for the version code read of a downloaded APK: the reader in wiring/AndroidApkVersionCodeReader.kt
 * names the package manager call, and wiring/AppUpdater.kt passes that reader into the updater. Each pin reads
 * the real file, with comments and string text blanked before the check.
 */
internal class ApkVersionCodeReaderGateTest {

    private val readerFile: String = "kotlin/dev/breaker/dictation/wiring/AndroidApkVersionCodeReader.kt"
    private val updaterFile: String = "kotlin/dev/breaker/dictation/wiring/AppUpdater.kt"

    @Test
    fun `the reader asks the package manager for the archive info and its long version code`() {
        val code: String = AppSourceFiles.strip(AppSourceFiles.mainFile(readerFile)).code
        assertTrue("app: the archive info call", code.contains("packageManager.getPackageArchiveInfo("))
        assertTrue("app: the long version code", code.contains("longVersionCode"))
    }

    @Test
    fun `the app passes the reader into the updater`() {
        val code: String = AppSourceFiles.strip(AppSourceFiles.mainFile(updaterFile)).code
        assertTrue("app: the reader is wired", code.contains("apkVersionCode = AndroidApkVersionCodeReader(app),"))
    }
}
