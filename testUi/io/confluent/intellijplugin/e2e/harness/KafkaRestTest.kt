package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.URI
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

class KafkaRestTest {

    private val server = FakeKafkaRest()
    private val rest = KafkaRest(server.baseUrl, KafkaApiKey("fixture-key", "fixture-secret"), requestTimeout = 5.seconds)
    private val topics = "/kafka/v3/clusters/$CLUSTER/topics"

    @AfterEach
    fun stopServer() = server.close()

    @Test
    fun `should send REST calls to port 443 of the bootstrap host`() {
        val url = KafkaRest.baseUrl("pkc-abc12.us-east-2.aws.confluent.cloud:9092")

        assertEquals(URI("https://pkc-abc12.us-east-2.aws.confluent.cloud:443"), url)
    }

    @Test
    fun `should find the cluster the key belongs to`() {
        server.on("GET", "/kafka/v3/clusters", 200 to "clusters.json")

        val clusterId = rest.clusterId()

        assertEquals(CLUSTER, clusterId)
    }

    @Test
    fun `should fail when the key sees more than one cluster`() {
        server.on("GET", "/kafka/v3/clusters", 200 to "clusters-two.json")

        val error = assertThrows<IllegalStateException> { rest.clusterId() }

        assertTrue(error.message!!.contains("2 clusters"), error.message)
    }

    @Test
    fun `should authenticate with the key and secret`() {
        server.on("GET", "/kafka/v3/clusters", 200 to "clusters.json")

        rest.clusterId()

        val expected = "Basic " + Base64.getEncoder().encodeToString("fixture-key:fixture-secret".toByteArray())
        assertEquals(expected, server.requests.single().authorization)
    }

    @Test
    fun `should list topic names`() {
        server.on("GET", topics, 200 to "topics.json")

        val names = rest.topicNames(CLUSTER)

        assertEquals(listOf("orders", "e2e-intellij-1700000000-1234abcd"), names)
    }

    @Test
    fun `should create a topic with one partition`() {
        server.on("POST", topics, 201 to null)

        rest.createTopic(CLUSTER, TOPIC)

        val body = server.requests("POST", topics).single().body
        assertTrue(body.contains("\"topic_name\":\"$TOPIC\""), body)
        assertTrue(body.contains("\"partitions_count\":1"), body)
    }

    @Test
    fun `should keep polling until the new topic's partition exists`() {
        server.on("GET", "$topics/$TOPIC/partitions", 404 to null, 404 to null, 200 to "partitions.json")

        rest.awaitPartition(CLUSTER, TOPIC, timeout = 10.seconds)

        assertEquals(3, server.requests("GET", "$topics/$TOPIC/partitions").size)
    }

    @Test
    fun `should give up waiting for the partition after the timeout`() {
        server.on("GET", "$topics/$TOPIC/partitions", 404 to null)

        val error = assertThrows<KafkaRestException> { rest.awaitPartition(CLUSTER, TOPIC, timeout = 2.seconds) }

        assertEquals(404, error.status)
    }

    @Test
    fun `should produce a string key and value to partition 0`() {
        server.on("POST", "$topics/$TOPIC/records", 200 to "produce-ok.json")

        rest.produce(CLUSTER, TOPIC, key = "the-key", value = "the-value")

        val body = server.requests("POST", "$topics/$TOPIC/records").single().body
        assertTrue(body.contains("\"partition_id\":0"), body)
        assertTrue(body.contains("\"key\":{\"type\":\"STRING\",\"data\":\"the-key\"}"), body)
        assertTrue(body.contains("\"value\":{\"type\":\"STRING\",\"data\":\"the-value\"}"), body)
    }

    @Test
    fun `should fail a produce whose result carries an error code`() {
        server.on("POST", "$topics/$TOPIC/records", 200 to "produce-error.json")

        val error = assertThrows<KafkaRestException> { rest.produce(CLUSTER, TOPIC, key = "k", value = "v") }

        assertEquals(400, error.status)
    }

    @Test
    fun `should report a delete of a missing topic as not deleted`() {
        server.on("DELETE", "$topics/$TOPIC", 404 to null)

        val deleted = rest.deleteTopic(CLUSTER, TOPIC)

        assertFalse(deleted)
    }

    @Test
    fun `should report a delete that succeeded`() {
        server.on("DELETE", "$topics/$TOPIC", 204 to null)

        val deleted = rest.deleteTopic(CLUSTER, TOPIC)

        assertTrue(deleted)
    }

    @Test
    fun `should name the missing ACL on a 403`() {
        server.on("POST", topics, 403 to "error-with-marker.json")

        val error = assertThrows<KafkaRestException> { rest.createTopic(CLUSTER, TOPIC) }

        assertEquals("Kafka REST create topic failed: HTTP 403; the E2E Kafka API key lacks an ACL for this", error.message)
    }

    @Test
    fun `should not quote the response body in a failure`() {
        server.on("GET", topics, 500 to "error-with-marker.json")

        val error = assertThrows<KafkaRestException> { rest.topicNames(CLUSTER) }

        assertFalse(error.stackTraceToString().contains("MARKER"), error.stackTraceToString())
    }

    private companion object {
        const val CLUSTER = "lkc-fixture1"
        const val TOPIC = "e2e-intellij-1700000000-1234abcd"
    }
}
