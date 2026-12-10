package dev.breaker.server.training.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TrainingConfigTest {
    private val good = mapOf(
        TrainingConfig.ENV_PORT to "8095",
        TrainingConfig.ENV_DB to "/data/training.db",
        TrainingConfig.ENV_WORK_DIR to "/data/work",
        TrainingConfig.ENV_SYNC_API_URL to "http://10.0.0.2:9001/",
        TrainingConfig.ENV_SYNC_API_SERVICE_KEY to "secret-key-value",
    )

    private fun refuses(env: Map<String, String>, name: String) {
        try {
            TrainingConfig.fromEnv(env)
            fail("expected a refusal naming $name")
        } catch (e: IllegalStateException) {
            assertTrue("the message must name $name: ${e.message}", e.message!!.contains(name))
            assertFalse("the message must not carry the key", e.message!!.contains("secret-key-value"))
        }
    }

    @Test
    fun a_complete_environment_parses_with_the_defaults() {
        val c = TrainingConfig.fromEnv(good)
        assertEquals("127.0.0.1", c.bindAddress)
        assertEquals(8095, c.port)
        assertNull("no trainer unless the spool folders are named", c.spoolIn)
        assertEquals(3600, c.trainerTimeoutSeconds)
        assertTrue("the limits are on by default", c.rateLimitsOn)
    }

    @Test
    fun each_required_variable_is_refused_by_name_when_missing_or_blank() {
        for (name in good.keys) {
            refuses(good - name, name)
            refuses(good + (name to " "), name)
        }
    }

    @Test
    fun bad_values_are_refused_by_name() {
        refuses(good + (TrainingConfig.ENV_PORT to "0"), TrainingConfig.ENV_PORT)
        refuses(good + (TrainingConfig.ENV_PORT to "x"), TrainingConfig.ENV_PORT)
        refuses(good + (TrainingConfig.ENV_SYNC_API_URL to "ftp://h/"), TrainingConfig.ENV_SYNC_API_URL)
        refuses(good + (TrainingConfig.ENV_TRAINER_TIMEOUT to "0"), TrainingConfig.ENV_TRAINER_TIMEOUT)
        refuses(good + (TrainingConfig.ENV_RATE_LIMITS to "maybe"), TrainingConfig.ENV_RATE_LIMITS)
        refuses(good + (TrainingConfig.ENV_SPOOL_IN to " "), TrainingConfig.ENV_SPOOL_IN)
        refuses(good + (TrainingConfig.ENV_SPOOL_IN to "/spool/in"), TrainingConfig.ENV_SPOOL_OUT)
    }

    @Test
    fun the_limits_switch_and_the_trainer_are_read() {
        val c = TrainingConfig.fromEnv(
            good + (TrainingConfig.ENV_RATE_LIMITS to "OFF") +
                (TrainingConfig.ENV_SPOOL_IN to "/opt/t/in") + (TrainingConfig.ENV_SPOOL_OUT to "/opt/t/out"),
        )
        assertFalse(c.rateLimitsOn)
        assertEquals("/opt/t/in", c.spoolIn)
        assertEquals("/opt/t/out", c.spoolOut)
    }

    @Test
    fun the_printed_config_hides_the_service_key() {
        assertFalse(TrainingConfig.fromEnv(good).toString().contains("secret-key-value"))
    }
}
