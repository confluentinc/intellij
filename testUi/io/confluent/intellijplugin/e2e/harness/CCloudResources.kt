package io.confluent.intellijplugin.e2e.harness

import java.util.Properties

/** Non-secret CCloud test resources, from the checked-in `testUi/resources/e2e/ccloud.properties`. */
object CCloudResources {
    private val props = Properties().apply {
        val stream = checkNotNull(CCloudResources::class.java.getResourceAsStream("/e2e/ccloud.properties")) {
            "testUi/resources/e2e/ccloud.properties is missing"
        }
        stream.use { load(it) }
    }

    val environmentName: String = requiredProperty(props, "environment.name")
    val clusterName: String = requiredProperty(props, "cluster.name")
    val kafkaBootstrap: String = requiredProperty(props, "kafka.bootstrap")
    val schemaRegistryEndpoint: String = requiredProperty(props, "schema-registry.endpoint")

    internal fun requiredProperty(props: Properties, key: String): String =
        props.getProperty(key)?.takeIf { it.isNotBlank() }
            ?: error("testUi/resources/e2e/ccloud.properties has no $key")
}
