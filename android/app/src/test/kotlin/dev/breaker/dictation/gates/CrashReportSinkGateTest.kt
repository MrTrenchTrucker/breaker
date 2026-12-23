package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The crash reporter's Android shell writes each report only into the app's private files folder. No public
 * Downloads entry, no MediaStore and no external-storage folder or path may appear in it. The shell needs an
 * Application, so it cannot run on a plain JVM; this is a source rule. [SharedStorageScan] reads names
 * outside comments and paths in the raw text, so the shell's documentation may use the words but not a
 * shared-storage path. The samples below show that the scan fires.
 */
class CrashReportSinkGateTest {

    private val shellFile: String = "kotlin/dev/breaker/dictation/CrashReporter.kt"

    private val shell: String = AppSourceFiles.strip(AppSourceFiles.mainFile(shellFile)).code

    private val nameSamples: List<Pair<String, String>> = listOf(
        "getExternal" to "val a = x.getExternalFilesDir(null)",
        "getExternal" to "val a = x.getExternalCacheDirs()",
        "getExternal" to "val a = x.getExternalStorageDirectory()",
        "externalCacheDir" to "val a = x.externalCacheDir",
        "externalCacheDir" to "val a = x.externalCacheDirs",
        "externalFilesDirs" to "val a = x.externalFilesDirs",
        "externalMediaDirs" to "val a = x.externalMediaDirs",
        "externalCacheDir" to "val a = \"\${x.externalCacheDir}\"",
        "Environment" to "val a = Environment.DIRECTORY_MUSIC",
        "MediaStore" to "val a = MediaStore.VOLUME_EXTERNAL",
        "Download" to "val a = x.Downloads",
        "DOWNLOAD" to "val a = x.DIRECTORY_DOWNLOADS",
        "DIRECTORY_DOCUMENTS" to "val a = x.DIRECTORY_DOCUMENTS",
        "EXTERNAL_CONTENT_URI" to "val a = x.EXTERNAL_CONTENT_URI",
        "obbDir" to "val a = x.obbDir",
        "obbDir" to "val a = x.obbDirs",
        "getObbDir" to "val a = x.getObbDir()",
        "StorageManager" to "val a = x.getSystemService(StorageManager::class.java)",
        "StorageVolume" to "val a = x.primaryStorageVolume",
        "contentResolver" to "val a = x.contentResolver.openOutputStream(uri)",
        "getenv" to "val a = System.getenv(\"EXTERNAL_STORAGE\")",
        "externalCacheDir" to "val a = x.`externalCacheDir`",
        "getExternal" to "val a = x.`getExternalFilesDir`(null)",
        "getExternal" to "val a = c.getMethod(\"getExternalFilesDir\")",
        "MODE_WORLD" to "val a = x.MODE_WORLD_READABLE",
        "MODE_WORLD" to "val a = x.MODE_WORLD_WRITEABLE",
        "setReadable(true," to "val a = f.setReadable(true, false)",
        "setWritable(true," to "val a = f.setWritable(true, false)",
        "setReadable(true," to "val a = f.setReadable( true , false)",
        "setWritable(true," to "val a = f.setWritable(\n    true, false)",
        "chmod" to "val a = Os.chmod(p, mode)",
        "FileProvider" to "val a = FileProvider.getUriForFile(c, n, f)",
        "grantUriPermission" to "val a = x.grantUriPermission(p, uri, flags)",
        "FLAG_GRANT_READ_URI_PERMISSION" to "val a = x.FLAG_GRANT_READ_URI_PERMISSION",
    )

    private val pathSamples: List<Pair<List<String>, String>> = listOf(
        listOf("/sdcard", "/sdcard/a") to "val p = File(\"/sdcard/a\")",
        listOf("/storage", "/storage/emulated/0/a") to "val p = \"/storage/emulated/0/a\"",
        listOf("/sdcard", "/mnt/sdcard", "/mnt/sdcard/a") to "val p = \"/mnt/sdcard/a\"",
        listOf("/data/media", "/data/media/0/a") to "val p = \"/data/media/0/a\"",
        listOf("file://", "file:///a") to "val p = \"file:///a\"",
        listOf("content://", "content://media/external") to "val p = \"content://media/external\"",
        listOf("Android/data", "b/Android/data/c") to "val p = \"b/Android/data/c\"",
        listOf("/sdcard", "/sdcard/raw") to "val p = \"\"\"/sdcard/raw\"\"\"",
        listOf("/storage", "/storage/a") to "val p = \"\${root}/storage/a\"",
        listOf("/sdcard", "../sdcard/a") to "val p = File(app.filesDir, \"../sdcard/a\")",
        listOf("/sdcard") to "// a copy in /sdcard/a",
        listOf("content://") to "/** a copy in content://media */",
        listOf("Android/data") to "// a copy in Android/data",
        listOf("/") to "val p = File(\"/\", \"b\")",
        listOf("/mnt/user/0/a") to "val p = \"/mnt/user/0/a\"",
    )

    @Test
    fun `the crash reporter names no public or external storage`() {
        val found: List<String> = SharedStorageScan.found(AppSourceFiles.mainFile(shellFile))
        assertEquals("app: the crash reporter names shared storage", emptyList<String>(), found)
    }

    @Test
    fun `the shared storage scan reports each forbidden name and path`() {
        for ((expected, sample) in nameSamples) {
            assertEquals("app: the scan of $sample", listOf(expected), SharedStorageScan.found(sample))
        }
        for ((expected, sample) in pathSamples) {
            assertEquals("app: the scan of $sample", expected, SharedStorageScan.found(sample))
        }
    }

    @Test
    fun `the shared storage scan is quiet on a private write and on names in comments`() {
        val clean: String = "/** MediaStore and Download */\n" +
            "// getExternalFilesDir and `obbDir`\n" +
            "val a = File(app.filesDir, name).writeText(text, Charsets.UTF_8)\n" +
            "val b = f.setReadable(true)\n" +
            "val c = \"text/plain\"\n"
        assertEquals("app: the scan of a clean sample", emptyList<String>(), SharedStorageScan.found(clean))
    }

    @Test
    fun `the crash reporter writes its reports into the app private files folder`() {
        assertTrue("app: the crash reporter must write to app.filesDir", shell.contains("writeFile(app.filesDir,"))
    }
}
