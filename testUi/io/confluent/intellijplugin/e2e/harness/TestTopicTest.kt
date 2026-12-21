package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

class TestTopicTest {

    private val server = FakeKafkaRest()
    private val rest = KafkaRest(server.baseUrl, KafkaApiKey("fixture-key", "fixture-secret"), requestTimeout = 5.seconds)
    private val topics = "/kafka/v3/clusters/$CLUSTER/topics"
    private val now = Instant.ofEpochSecond(1_700_000_000)

    @AfterEach
    fun stopServer() = server.close()

    private fun acceptCreate() {
        server.on("POST", topics, 201 to null)
        server.on("GET", "$topics/$TOPIC/partitions", 200 to "partitions.json")
    }

    private fun deleted(): List<String> = server.requests.filter { it.method == "DELETE" }.map { it.path.substringAfterLast('/') }

    @Test
    fun `should sweep only this suite's topics that are more than a day old`() {
        server.on("GET", topics, 200 to "topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 204 to null)
        server.on("DELETE", "$topics/$OLDER_STALE", 204 to null)
        acceptCreate()

        TestTopic.create(rest, CLUSTER, TOPIC, now)

        assertEquals(listOf(STALE, OLDER_STALE), deleted())
    }

    @Test
    fun `should keep sweeping past a topic that is already gone`() {
        server.on("GET", topics, 200 to "topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 404 to null)
        server.on("DELETE", "$topics/$OLDER_STALE", 204 to null)
        acceptCreate()

        TestTopic.create(rest, CLUSTER, TOPIC, now)

        assertEquals(listOf(STALE, OLDER_STALE), deleted())
        assertEquals(1, server.requests("POST", topics).size)
    }

    @Test
    fun `should fail when the key may not delete topics`() {
        server.on("GET", topics, 200 to "topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 403 to null)

        val error = assertThrows<KafkaRestException> { TestTopic.create(rest, CLUSTER, TOPIC, now) }

        assertEquals(403, error.status)
        assertTrue(server.requests("POST", topics).isEmpty())
    }

    @Test
    fun `should refuse to create a topic when the cluster holds too many`() {
        server.on("GET", topics, 200 to "topics-81.json")

        val error = assertThrows<IllegalStateException> { TestTopic.create(rest, CLUSTER, TOPIC, now) }

        assertEquals("the cluster $CLUSTER holds 81 topics; the test cluster should hold at most 80", error.message)
        assertTrue(server.requests("POST", topics).isEmpty())
    }

    @Test
    fun `should wait for the new topic's partition before returning`() {
        server.on("GET", topics, 200 to "topics.json")
        acceptCreate()

        val topic = TestTopic.create(rest, CLUSTER, TOPIC, now)

        assertEquals(TOPIC, topic.name)
        val calls = server.requests.map { "${it.method} ${it.path}" }
        assertEquals(listOf("GET $topics", "POST $topics", "GET $topics/$TOPIC/partitions"), calls)
    }

    @Test
    fun `should not throw when the delete fails`() {
        server.on("DELETE", "$topics/$TOPIC", 500 to null)

        assertDoesNotThrow { TestTopic.deleteByName(rest, CLUSTER, TOPIC) }

        assertEquals(listOf(TOPIC), deleted())
    }

    @Test
    fun `should skip the delete when the cluster was never found`() {
        TestTopic.deleteByName(rest, clusterId = null, name = TOPIC)

        assertTrue(server.requests.isEmpty())
    }

    private companion object {
        const val CLUSTER = "lkc-fixture1"
        const val TOPIC = "e2e-intellij-1700000000-1234abcd"
        const val STALE = "e2e-intellij-1699900000-aaaaaaaa"
        const val OLDER_STALE = "e2e-intellij-1699800000-dddddddd"
    }
}
