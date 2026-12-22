package io.confluent.intellijplugin.e2e.harness

import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.readText

/** The non-secret CCloud resources the tests expect to find; anyone can point them at their own org. */
class CCloudResources(
    val environmentName: String,
    val clusterName: String,
    val clusterId: String,
    val kafkaBootstrap: String,
    val schemaRegistryEndpoint: String,
) {
    companion object {
        private const val FILE = "testUi/resources/e2e/ccloud.properties"

        /**
         * Reads each resource from its `E2E_*` override in the environment, then the repo-root `.env`, then
         * [defaults] (the checked-in `ccloud.properties`).
         */
        fun load(
            env: Map<String, String> = System.getenv(),
            dotenv: Path = Path.of(".env"),
            defaults: Properties = bundled(),
        ): CCloudResources {
            val fromFile by lazy { if (dotenv.exists()) parseDotEnv(dotenv.readText()) else emptyMap() }
            fun value(key: String, override: String): String =
                env[override]?.takeIf { it.isNotBlank() }
                    ?: fromFile[override]?.takeIf { it.isNotBlank() }
                    ?: requiredProperty(defaults, key)
            return CCloudResources(
                environmentName = value("environment.name", "E2E_ENVIRONMENT_NAME"),
                clusterName = value("cluster.name", "E2E_KAFKA_CLUSTER_NAME"),
                clusterId = value("cluster.id", "E2E_KAFKA_CLUSTER_ID"),
                kafkaBootstrap = value("kafka.bootstrap", "E2E_KAFKA_BOOTSTRAP"),
                schemaRegistryEndpoint = value("schema-registry.endpoint", "E2E_SR_ENDPOINT"),
            )
        }

        private fun bundled(): Properties = Properties().apply {
            val stream = checkNotNull(CCloudResources::class.java.getResourceAsStream("/e2e/ccloud.properties")) {
                "$FILE is missing"
            }
            stream.use { load(it) }
        }

        internal fun requiredProperty(props: Properties, key: String): String =
            props.getProperty(key)?.takeIf { it.isNotBlank() } ?: error("$FILE has no $key")
    }
}
