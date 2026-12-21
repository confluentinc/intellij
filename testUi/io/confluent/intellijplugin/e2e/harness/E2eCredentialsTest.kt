package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.opentest4j.TestAbortedException
import java.nio.file.Path
import kotlin.io.path.toPath

class E2eCredentialsTest {

    private fun fixture(name: String): Path =
        checkNotNull(javaClass.getResource("/fixtures/dotenv/$name")) { "missing fixture $name" }.toURI().toPath()

    private fun text(name: String): String = fixture(name).toFile().readText()

    @Nested
    inner class ParseDotEnv {

        @Test
        fun `should keep everything after the first equals sign`() {
            val parsed = parseDotEnv(text("complete.dotenv"))

            assertEquals("SENTINEL-pass=with#chars", parsed["E2E_PASSWORD"])
        }

        @Test
        fun `should strip surrounding quotes`() {
            val parsed = parseDotEnv("A='single'\nB=\"double\"\nC=\"unbalanced")

            assertEquals("single", parsed["A"])
            assertEquals("double", parsed["B"])
            assertEquals("\"unbalanced", parsed["C"])
        }

        @Test
        fun `should skip comments and blank lines`() {
            val parsed = parseDotEnv(text("complete.dotenv"))

            assertEquals(setOf("E2E_USERNAME", "E2E_PASSWORD"), parsed.keys)
        }

        @Test
        fun `should drop a leading export from the key`() {
            val parsed = parseDotEnv(text("shell-style.dotenv"))

            assertEquals("sentinel-user@example.com", parsed["E2E_USERNAME"])
        }

        @Test
        fun `should keep an unquoted value with equals and hash signs whole`() {
            val parsed = parseDotEnv(text("shell-style.dotenv"))

            assertEquals("SENTINEL-a=b#c", parsed["E2E_PASSWORD"])
        }

        @Test
        fun `should report a malformed line by number without its content`() {
            val error = assertThrows<IllegalArgumentException> { parseDotEnv(text("malformed.dotenv")) }

            assertEquals("malformed .env line 2", error.message)
            assertFalse(error.stackTraceToString().contains("SENTINEL"))
        }
    }

    @Nested
    inner class CCloudUser {

        // on CI a resolution bug fails the test; elsewhere it would only skip
        private val ON_CI = mapOf("CI" to "true")

        @Test
        fun `should read the user from the dotenv file`() {
            val user = E2eCredentials.ccloudUser(env = ON_CI, dotenv = fixture("complete.dotenv"))

            assertEquals("sentinel-user@example.com", user.username)
            assertEquals("SENTINEL-pass=with#chars", user.password)
        }

        @Test
        fun `should prefer process env over the dotenv file`() {
            val env = ON_CI + mapOf("E2E_PASSWORD" to "from-env")

            val user = E2eCredentials.ccloudUser(env = env, dotenv = fixture("complete.dotenv"))

            assertEquals("from-env", user.password)
        }

        @Test
        fun `should read the user from process env when there is no dotenv file`() {
            val env = ON_CI + mapOf("E2E_USERNAME" to "u", "E2E_PASSWORD" to "p")

            val user = E2eCredentials.ccloudUser(env = env, dotenv = Path.of("does-not-exist.env"))

            assertEquals("u", user.username)
        }

        @Test
        fun `should fail naming missing vars when CI is true`() {
            val env = mapOf("CI" to "true")

            val error = assertThrows<IllegalStateException> {
                E2eCredentials.ccloudUser(env = env, dotenv = fixture("partial.dotenv"))
            }

            assertTrue(error.message!!.contains("E2E_PASSWORD"))
            assertFalse(error.message!!.contains("E2E_USERNAME"))
            assertFalse(error.message!!.contains("sentinel"))
        }

        @Test
        fun `should abort instead of failing when not on CI`() {
            assertThrows<TestAbortedException> {
                E2eCredentials.ccloudUser(env = emptyMap(), dotenv = fixture("partial.dotenv"))
            }
        }

        @Test
        fun `should name the dotenv file it looked for when skipping`() {
            val missing = Path.of("does-not-exist.env")

            val skip = assertThrows<TestAbortedException> { E2eCredentials.ccloudUser(env = emptyMap(), dotenv = missing) }

            assertTrue(skip.message!!.contains("${missing.toAbsolutePath()} not found"), skip.message)
        }

        @Test
        fun `should treat a blank value as missing`() {
            val env = mapOf("CI" to "true", "E2E_USERNAME" to "u", "E2E_PASSWORD" to " ")

            val error = assertThrows<IllegalStateException> {
                E2eCredentials.ccloudUser(env = env, dotenv = Path.of("does-not-exist.env"))
            }

            assertTrue(error.message!!.contains("E2E_PASSWORD"))
        }

        @Test
        fun `should record the password for the artifact scan but not the username`() {
            val env = mapOf("CI" to "true", "E2E_USERNAME" to "recorded-user", "E2E_PASSWORD" to "recorded-password")

            E2eCredentials.ccloudUser(env = env, dotenv = Path.of("does-not-exist.env"))

            assertTrue("recorded-password" in E2eCredentials.loadedSecrets())
            assertFalse("recorded-user" in E2eCredentials.loadedSecrets())
        }

        @Test
        fun `should not print values in toString`() {
            val user = E2eCredentials.ccloudUser(env = ON_CI, dotenv = fixture("complete.dotenv"))

            val printed = user.toString()

            assertFalse(printed.contains("sentinel-user"))
            assertFalse(printed.contains("SENTINEL"))
        }
    }

    @Nested
    inner class KafkaKey {

        private val keyEnv = mapOf("CI" to "true", "E2E_KAFKA_API_KEY" to "SENTINEL-kafka-key", "E2E_KAFKA_API_SECRET" to "SENTINEL-kafka-secret")
        private val noDotenv = Path.of("does-not-exist.env")

        @Test
        fun `should read the key and secret from the environment`() {
            val key = E2eCredentials.kafkaKey(env = keyEnv, dotenv = noDotenv)

            assertEquals("SENTINEL-kafka-key", key.key)
            assertEquals("SENTINEL-kafka-secret", key.secret)
        }

        @Test
        fun `should record both values for the artifact scan`() {
            val env = mapOf("CI" to "true", "E2E_KAFKA_API_KEY" to "recorded-key", "E2E_KAFKA_API_SECRET" to "recorded-secret")

            E2eCredentials.kafkaKey(env = env, dotenv = noDotenv)

            assertTrue("recorded-key" in E2eCredentials.loadedSecrets())
            assertTrue("recorded-secret" in E2eCredentials.loadedSecrets())
        }

        @Test
        fun `should fail naming the missing secret when CI is true`() {
            val env = mapOf("CI" to "true", "E2E_KAFKA_API_KEY" to "SENTINEL-kafka-key")

            val error = assertThrows<IllegalStateException> { E2eCredentials.kafkaKey(env = env, dotenv = noDotenv) }

            assertTrue(error.message!!.contains("E2E_KAFKA_API_SECRET"), error.message)
            assertFalse(error.message!!.contains("SENTINEL-kafka-key"))
        }

        @Test
        fun `should not print values in toString`() {
            val printed = E2eCredentials.kafkaKey(env = keyEnv, dotenv = noDotenv).toString()

            assertFalse(printed.contains("SENTINEL-kafka-key"))
            assertFalse(printed.contains("SENTINEL-kafka-secret"))
        }
    }
}
