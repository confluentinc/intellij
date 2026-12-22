package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assumptions
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.readText

/** The CCloud test user. Not a data class, so its values never reach a log through `toString`. */
class CCloudUser(val username: String, val password: String) {
    override fun toString() = "CCloudUser(<redacted>)"
}

/** A CCloud Kafka API key. Not a data class, so its values never reach a log through `toString`. */
class KafkaApiKey(val key: String, val secret: String) {
    override fun toString() = "KafkaApiKey(<redacted>)"
}

private const val USERNAME = "E2E_USERNAME"
private const val PASSWORD = "E2E_PASSWORD"
private const val KAFKA_API_KEY = "E2E_KAFKA_API_KEY"
private const val KAFKA_API_SECRET = "E2E_KAFKA_API_SECRET"

/** Every secret the CCloud tests read; the IDE under test must never see them. */
val E2E_SECRET_NAMES: List<String> = listOf(
    USERNAME, PASSWORD,
    KAFKA_API_KEY, KAFKA_API_SECRET,
    "E2E_SR_API_KEY", "E2E_SR_API_SECRET",
)

/** Parses `KEY=VALUE` lines; errors cite the line number only, since a bad line may hold a secret. */
internal fun parseDotEnv(text: String): Map<String, String> =
    text.lines().withIndex()
        .filter { (_, line) -> line.isNotBlank() && !line.trimStart().startsWith("#") }
        .associate { (index, line) ->
            val separator = line.indexOf('=')
            require(separator > 0) { "malformed .env line ${index + 1}" }
            line.substring(0, separator).trim().removePrefix("export ").trim() to
                unquote(line.substring(separator + 1).trim())
        }

private fun unquote(value: String): String =
    if (value.length >= 2 && value.first() == value.last() && value.first() in "'\"") {
        value.substring(1, value.length - 1)
    } else {
        value
    }

object E2eCredentials {
    /** Every secret value a test has loaded, for the artifact scan; the username is accepted in artifacts. */
    fun loadedSecrets(): Set<String> = loaded

    private val loaded: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Reads the CCloud user from the environment, then the repo-root `.env`. When either is missing, fails on
     * CI (so a broken secrets fetch can't pass with no coverage) and skips the test elsewhere.
     */
    fun ccloudUser(env: Map<String, String> = System.getenv(), dotenv: Path = Path.of(".env")): CCloudUser {
        val values = resolve(listOf(USERNAME, PASSWORD), env, dotenv)
        loaded += values.getValue(PASSWORD)
        return CCloudUser(values.getValue(USERNAME), values.getValue(PASSWORD))
    }

    /** Reads the Kafka API key the same way as [ccloudUser]; records both values, since the key names an account. */
    fun kafkaKey(env: Map<String, String> = System.getenv(), dotenv: Path = Path.of(".env")): KafkaApiKey {
        val values = resolve(listOf(KAFKA_API_KEY, KAFKA_API_SECRET), env, dotenv)
        loaded += values.values
        return KafkaApiKey(values.getValue(KAFKA_API_KEY), values.getValue(KAFKA_API_SECRET))
    }

    private fun resolve(names: List<String>, env: Map<String, String>, dotenv: Path): Map<String, String> {
        val fromFile by lazy { if (dotenv.exists()) parseDotEnv(dotenv.readText()) else emptyMap() }
        val values = names.associateWith { name -> env[name]?.takeIf { it.isNotBlank() } ?: fromFile[name] }
        val missing = values.filterValues { it.isNullOrBlank() }.keys
        if (missing.isNotEmpty()) {
            val missingNames = missing.joinToString()
            if (E2eConfig.isCi(env)) error("missing E2E credentials: $missingNames; the CI secrets fetch should set them")
            val file = dotenv.toAbsolutePath().let { if (dotenv.exists()) "$it lacks them" else "$it not found" }
            Assumptions.abort<Nothing>("E2E credentials not set ($missingNames; $file); see CONTRIBUTING.md, \"CCloud tests\"")
        }
        return values.mapValues { (_, value) -> value!! }
    }
}
