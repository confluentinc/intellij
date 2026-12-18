package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Properties

class CCloudResourcesTest {

    @Test
    fun `should load every key from ccloud properties`() {
        val resources = CCloudResources

        assertEquals("intellij-test-env", resources.environmentName)
        assertEquals("aws-cluster", resources.clusterName)
        assertEquals("pkc-921jm.us-east-2.aws.confluent.cloud:9092", resources.kafkaBootstrap)
        assertEquals("https://psrc-mw2k1.us-east-2.aws.confluent.cloud", resources.schemaRegistryEndpoint)
    }

    @Test
    fun `should name the missing key`() {
        val error = assertThrows<IllegalStateException> { CCloudResources.require(Properties(), "cluster.name") }

        assertEquals("testUi/resources/e2e/ccloud.properties has no cluster.name", error.message)
    }
}
