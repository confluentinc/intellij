package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Properties

class CCloudResourcesTest {

    @Test
    fun `should load every key from ccloud properties`() {
        val resources = CCloudResources

        val values = listOf(resources.environmentName, resources.clusterName, resources.kafkaBootstrap, resources.schemaRegistryEndpoint)

        assertTrue(values.all { it.isNotBlank() }, "values: $values")
    }

    @Test
    fun `should name the missing key`() {
        val error = assertThrows<IllegalStateException> { CCloudResources.requiredProperty(Properties(), "cluster.name") }

        assertEquals("testUi/resources/e2e/ccloud.properties has no cluster.name", error.message)
    }
}
