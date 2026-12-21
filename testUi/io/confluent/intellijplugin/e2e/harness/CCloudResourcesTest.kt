package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import kotlin.io.path.toPath
import java.util.Properties

class CCloudResourcesTest {

    private val noDotenv = Path.of("does-not-exist.env")
    private val defaults = Properties().apply {
        setProperty("environment.name", "default-env")
        setProperty("cluster.name", "default-cluster")
        setProperty("cluster.id", "lkc-default")
        setProperty("kafka.bootstrap", "default-bootstrap:9092")
        setProperty("schema-registry.endpoint", "https://default-sr")
    }

    private fun fixture(name: String): Path =
        checkNotNull(javaClass.getResource("/fixtures/dotenv/$name")) { "missing fixture $name" }.toURI().toPath()

    @Test
    fun `should use the checked-in values when nothing overrides them`() {
        val resources = CCloudResources.load(env = emptyMap(), dotenv = noDotenv, defaults = defaults)

        assertEquals("default-env", resources.environmentName)
        assertEquals("default-cluster", resources.clusterName)
        assertEquals("lkc-default", resources.clusterId)
        assertEquals("default-bootstrap:9092", resources.kafkaBootstrap)
        assertEquals("https://default-sr", resources.schemaRegistryEndpoint)
    }

    @Test
    fun `should prefer a dotenv override over the checked-in value`() {
        val dotenv = fixture("resources.dotenv")

        val resources = CCloudResources.load(env = emptyMap(), dotenv = dotenv, defaults = defaults)

        assertEquals("dotenv-env", resources.environmentName)
        assertEquals("dotenv-cluster", resources.clusterName)
        assertEquals("default-bootstrap:9092", resources.kafkaBootstrap)
    }

    @Test
    fun `should prefer a process env override over the dotenv for every resource`() {
        val env = mapOf(
            "E2E_ENVIRONMENT_NAME" to "env-env",
            "E2E_KAFKA_CLUSTER_NAME" to "env-cluster",
            "E2E_KAFKA_CLUSTER_ID" to "lkc-env",
            "E2E_KAFKA_BOOTSTRAP" to "env-bootstrap:9092",
            "E2E_SR_ENDPOINT" to "https://env-sr",
        )

        val resources = CCloudResources.load(env = env, dotenv = fixture("resources.dotenv"), defaults = defaults)

        assertEquals("env-env", resources.environmentName)
        assertEquals("env-cluster", resources.clusterName)
        assertEquals("lkc-env", resources.clusterId)
        assertEquals("env-bootstrap:9092", resources.kafkaBootstrap)
        assertEquals("https://env-sr", resources.schemaRegistryEndpoint)
    }

    @Test
    fun `should ignore a blank override`() {
        val env = mapOf("E2E_ENVIRONMENT_NAME" to " ")

        val resources = CCloudResources.load(env = env, dotenv = fixture("resources.dotenv"), defaults = defaults)

        assertEquals("dotenv-env", resources.environmentName)
    }

    @Test
    fun `should load every key from ccloud properties`() {
        val resources = CCloudResources.load(env = emptyMap(), dotenv = Path.of("does-not-exist.env"))

        val values = with(resources) { listOf(environmentName, clusterName, clusterId, kafkaBootstrap, schemaRegistryEndpoint) }

        assertTrue(values.all { it.isNotBlank() }, "values: $values")
    }

    @Test
    fun `should name the missing key`() {
        val error = assertThrows<IllegalStateException> {
            CCloudResources.requiredProperty(Properties(), "cluster.name")
        }

        assertEquals("testUi/resources/e2e/ccloud.properties has no cluster.name", error.message)
    }
}
