package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The `language` part of the upload: a usable language tag is stored with the job as its primary
 * subtag in lower case; absent, blank or `auto` (any case) means "let the service detect it" and
 * stores none; anything else means detect (no 400 for language).
 */
internal class TranscriptionLanguageRouteTest {

    private val opened = ArrayList<TempDatabase>()

    private fun openStore(): JobStore {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    @After
    fun closeDatabases() {
        for (temp in opened) temp.close()
    }

    private suspend fun HttpClient.postAudio(body: MultiPartFormDataContent): HttpResponse =
        post("/v1/audio/transcriptions") {
            header("Authorization", "Bearer test-token")
            setBody(body)
        }

    /** Posts one upload with [language] and answers the stored language of the job it made. */
    private fun storedLanguage(language: String?): String? {
        val store = openStore()
        var stored: String? = "<not read>"
        withTranscriptionApi(store) { client ->
            val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m", language = language))
            assertEquals("whisper-server: language '$language' must be accepted", 202, response.status.value)
            stored = runBlocking { store.claimNext() }!!.language
        }
        return stored
    }

    @Test
    fun `a two letter language is stored as sent`() {
        assertEquals("whisper-server: 'en' must be stored", "en", storedLanguage("en"))
    }

    @Test
    fun `a language is stored in lower case with surrounding space trimmed`() {
        assertEquals("whisper-server: ' DE ' must be stored as 'de'", "de", storedLanguage(" DE "))
    }

    @Test
    fun `a three letter language is stored`() {
        assertEquals("whisper-server: 'yue' must be stored", "yue", storedLanguage("yue"))
    }

    @Test
    fun `a region or script subtag is dropped and the primary language is stored`() {
        assertEquals("whisper-server: 'en-US' must be stored as 'en'", "en", storedLanguage("en-US"))
        assertEquals("whisper-server: 'zh-Hant' must be stored as 'zh'", "zh", storedLanguage("zh-Hant"))
    }

    @Test
    fun `a tag with several subtags keeps the primary subtag`() {
        assertEquals("whisper-server: 'zh-Hans-CN' must be stored as 'zh'", "zh", storedLanguage("zh-Hans-CN"))
        assertEquals("whisper-server: 'sr-Latn-RS' must be stored as 'sr'", "sr", storedLanguage("sr-Latn-RS"))
        assertEquals("whisper-server: 'en-US-x' must be stored as 'en'", "en", storedLanguage("en-US-x"))
    }

    @Test
    fun `no language part means detect and stores none`() {
        assertNull("whisper-server: an upload without a language must store none", storedLanguage(null))
    }

    @Test
    fun `a blank language means detect and stores none`() {
        assertNull("whisper-server: a blank language must store none", storedLanguage("   "))
    }

    @Test
    fun `auto in any case means detect and stores none`() {
        assertNull("whisper-server: 'auto' must store none", storedLanguage("auto"))
        assertNull("whisper-server: 'AUTO' must store none", storedLanguage("AUTO"))
    }

    @Test
    fun `an unusable language means detect and is accepted`() {
        for (bad in listOf("english", "e", "en_US", "en-", "12", "en-toolongsubtag", "én", "en\nUS")) {
            val store = openStore()
            withTranscriptionApi(store) { client ->
                val response = client.postAudio(multipartBody(file = JobFixtures.audio(1), model = "m", language = bad))
                assertEquals("whisper-server: language '$bad' must be accepted (detect)", 202, response.status.value)
                assertNull("whisper-server: nothing must be stored for '$bad'", runBlocking { store.claimNext() }!!.language)
            }
        }
    }

    @Test
    fun `a missing file is still the first refusal when the language is also unusable`() {
        val store = openStore()
        withTranscriptionApi(store) { client ->
            val response = client.postAudio(multipartBody(file = null, model = "m", language = "english"))
            assertEquals("whisper-server: the file check answers before the language check", 400, response.status.value)
            assertEquals("{\"error\":\"the file part is required\"}", response.bodyAsText())
        }
    }
}
