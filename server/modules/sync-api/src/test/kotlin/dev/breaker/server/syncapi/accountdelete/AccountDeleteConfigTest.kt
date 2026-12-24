package dev.breaker.server.syncapi.accountdelete

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val ERASE = "http://train:8090/internal/v1/account-erase"

internal class AccountDeleteConfigTest {

    private fun training(switch: String?, url: String? = null, data: String? = null): TrainingPart {
        val env = listOf(
            "BREAKER_TRAINING" to switch,
            "BREAKER_SYNC_API_TRAINING_URL" to url,
            "BREAKER_SYNC_API_TRAINING_DATA" to data,
        ).mapNotNull { (name, value) -> value?.let { name to it } }.toMap()
        return AccountDeleteConfig.fromEnv(env).training
    }

    private fun whisper(health: String): String? =
        AccountDeleteConfig.fromEnv(mapOf("BREAKER_WHISPER_HEALTH_URL" to health)).whisperEraseUrl

    @Test
    fun `training that is on is asked at its address with or without the last slash`() {
        assertEquals(TrainingPart.On(ERASE), training("on", "http://train:8090/"))
        assertEquals(TrainingPart.On(ERASE), training("on", "http://train:8090", "never"))
    }

    @Test
    fun `training that is on without a usable address has no address`() {
        for (url in listOf(null, "", "train:8090", "ftp://train/", "http://user@train/", "http://train/?a=1", "http://a b/")) {
            assertEquals("$url", TrainingPart.On(null), training("on", url))
        }
    }

    @Test
    fun `only off with the word never skips training`() {
        for (switch in listOf(null, "", "off")) {
            assertEquals(TrainingPart.NeverUsed(null), training(switch, data = "never"))
            assertEquals(TrainingPart.NeverUsed(ERASE), training(switch, "http://train:8090/", "never"))
            for (data in listOf(null, "", "maybe", "NEVER", " never", "no")) {
                assertEquals("$switch $data", TrainingPart.NotKnown, training(switch, "http://train:8090/", data))
            }
        }
    }

    @Test
    fun `an unknown switch value is not known`() {
        for (switch in listOf("ON", "true", " on", "Off")) {
            assertEquals(switch, TrainingPart.NotKnown, training(switch, "http://train:8090/", "never"))
        }
    }

    @Test
    fun `the speech queue address is the health address with the other path`() {
        val expected = "http://whisper:8082/internal/v1/account-erase"
        assertEquals(expected, whisper("http://whisper:8082/health"))
        assertEquals(expected, whisper("http://whisper:8082/health/"))
        assertNull(whisper("http://whisper:8082/"))
        assertNull(whisper("whisper/health"))
        assertNull(AccountDeleteConfig.fromEnv(emptyMap()).whisperEraseUrl)
    }
}
