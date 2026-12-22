package io.confluent.intellijplugin.e2e.harness

import io.confluent.intellijplugin.e2e.harness.FakeKafkaRest.Companion.KEY
import io.confluent.intellijplugin.e2e.harness.FakeKafkaRest.Companion.deadlineAt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

class TestTopicTest {

    private val server = FakeKafkaRest()
    private val rest = KafkaRest(server.baseUrl, CLUSTER, KEY, requestTimeout = 5.seconds, env = emptyMap())
    private val cluster = "/kafka/v3/clusters/$CLUSTER"
    private val topics = "$cluster/topics"
    private val now = Instant.ofEpochSecond(1_700_000_000)

    @AfterEach
    fun stopServer() = server.close()

    private fun listTopics(fixture: String) {
        server.on("GET", cluster, 200 to "cluster.json")
        server.on("GET", topics, 200 to fixture)
    }

    private fun acceptCreate(partitions: Pair<Int, String?> = 200 to "partitions.json", delete: Pair<Int, String?> = 204 to null) {
        server.on("POST", topics, 201 to null)
        server.on("GET", "$topics/$TOPIC/partitions", partitions)
        server.on("DELETE", "$topics/$TOPIC", delete)
    }

    private fun <T> withTopic(block: (TestTopic) -> T): T = TestTopic.withNew(rest, now, TOPIC, block)

    private fun withTopic() = withTopic {}

    // a client whose CI deadline passes once expired() turns true
    private fun restExpiringWhen(expired: () -> Boolean) =
        KafkaRest(server.baseUrl, CLUSTER, KEY, env = deadlineAt(now), now = { if (expired()) now else now.minusSeconds(60) })

    private fun deleted(): List<String> = server.requests.filter { it.method == "DELETE" }.map { it.path.substringAfterLast('/') }

    @Test
    fun `should sweep only this suite's topics that are more than a day old`() {
        listTopics("topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 204 to null)
        server.on("DELETE", "$topics/$OLDER_STALE", 204 to null)
        acceptCreate()

        withTopic()

        assertEquals(listOf(STALE, OLDER_STALE, TOPIC), deleted())
    }

    @Test
    fun `should keep sweeping past a topic that is already gone`() {
        listTopics("topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 404 to null)
        server.on("DELETE", "$topics/$OLDER_STALE", 204 to null)
        acceptCreate()

        withTopic()

        assertEquals(listOf(STALE, OLDER_STALE, TOPIC), deleted())
        assertEquals(1, server.requests("POST", topics).size)
    }

    @Test
    fun `should keep sweeping past a topic whose delete fails`() {
        listTopics("topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 500 to null)
        server.on("DELETE", "$topics/$OLDER_STALE", 204 to null)
        acceptCreate()

        withTopic()

        assertEquals(listOf(STALE, OLDER_STALE, TOPIC), deleted())
    }

    @Test
    fun `should fail when the key may not delete topics`() {
        listTopics("topics-sweep.json")
        server.on("DELETE", "$topics/$STALE", 403 to null)

        val error = assertThrows<KafkaRestException> { withTopic() }

        assertEquals(403, error.status)
        assertTrue(server.requests("POST", topics).isEmpty())
    }

    @Test
    fun `should stop the sweep with the CI deadline's reason once the deadline passes`() {
        listTopics("topics-81-one-stale.json")
        acceptCreate()
        val late = restExpiringWhen { server.requests("GET", topics).isNotEmpty() }

        val error = assertThrows<IllegalStateException> { TestTopic.withNew(late, now, TOPIC) {} }

        assertEquals("the CI job has 0s left, too little to start the Kafka REST step 'delete topic'", error.message)
        assertTrue(deleted().isEmpty())
    }

    @Test
    fun `should keep a passing test's result when the CI deadline stops its cleanup`() {
        listTopics("topics.json")
        acceptCreate()
        var blockRan = false
        val late = restExpiringWhen { blockRan }

        val result = TestTopic.withNew(late, now, TOPIC) { blockRan = true; "passed" }

        assertEquals("passed", result)
        assertTrue(deleted().isEmpty())
    }

    @Test
    fun `should refuse to create a topic when too many test topics remain`() {
        listTopics("topics-81-test.json")

        val error = assertThrows<IllegalStateException> { withTopic() }

        assertEquals(
            "81 test topics younger than a day remain on $CLUSTER; at most ${TestTopic.MAX_TOPICS} may, so the tool " +
                "window, which lists 100 topics per cluster, still shows the new one",
            error.message,
        )
        assertTrue(server.requests("POST", topics).isEmpty())
    }

    @Test
    fun `should create a topic when the sweep brings the count down to the cap`() {
        listTopics("topics-81-one-stale.json")
        server.on("DELETE", "$topics/$STALE", 204 to null)
        acceptCreate()

        withTopic()

        assertEquals(1, server.requests("POST", topics).size)
    }

    @Test
    fun `should not count topics from outside the suite against the cap`() {
        listTopics("topics-81.json")
        acceptCreate()

        withTopic()

        assertEquals(1, server.requests("POST", topics).size)
    }

    @Test
    fun `should not touch topics when the key cannot reach the cluster`() {
        server.on("GET", cluster, 401 to null)

        assertThrows<KafkaRestException> { withTopic() }

        assertEquals(listOf("GET $cluster"), server.requests.map { "${it.method} ${it.path}" })
    }

    @Test
    fun `should run the block once the new topic has a partition, then delete the topic`() {
        listTopics("topics.json")
        acceptCreate()

        val calls = withTopic { topic ->
            assertEquals(TOPIC, topic.name)
            server.requests.map { "${it.method} ${it.path}" }
        }

        assertEquals(listOf("GET $cluster", "GET $topics", "POST $topics", "GET $topics/$TOPIC/partitions"), calls)
        assertEquals(listOf(TOPIC), deleted())
    }

    @Test
    fun `should delete the topic when the block fails`() {
        listTopics("topics.json")
        acceptCreate()

        assertThrows<IllegalStateException> { withTopic { error("the test failed") } }

        assertEquals(listOf(TOPIC), deleted())
    }

    @Test
    fun `should delete a topic the broker made when waiting for its partition fails`() {
        listTopics("topics.json")
        acceptCreate(partitions = 500 to null)

        assertThrows<KafkaRestException> { withTopic() }

        assertEquals(listOf(TOPIC), deleted())
    }

    @Test
    fun `should keep the block's result when deleting the topic fails`() {
        listTopics("topics.json")
        acceptCreate(delete = 500 to null)

        val result = withTopic { "the block ran" }

        assertEquals("the block ran", result)
        assertEquals(listOf(TOPIC), deleted())
    }

    @Test
    fun `should fail a passing test whose topic the key may not delete`() {
        listTopics("topics.json")
        acceptCreate(delete = 403 to null)

        val error = assertThrows<KafkaRestException> { withTopic {} }

        assertEquals(403, error.status)
    }

    @Test
    fun `should keep the block's result when cleanup is interrupted`() {
        listTopics("topics.json")
        acceptCreate()

        val result = withTopic {
            Thread.currentThread().interrupt()
            "the block ran"
        }

        assertEquals("the block ran", result)
        assertTrue(Thread.interrupted(), "the interrupt is restored")
    }

    @Test
    fun `should keep the block's result when the server is gone at cleanup`() {
        listTopics("topics.json")
        acceptCreate()

        val result = withTopic {
            server.close()
            "the block ran"
        }

        assertEquals("the block ran", result)
    }

    @Test
    fun `should refuse a name a later sweep could not recognize`() {
        val error = assertThrows<IllegalArgumentException> { TestTopic.withNew(rest, now, "orders-copy") {} }

        assertEquals("orders-copy isn't a name from TestTopicName, so a later sweep could not delete it", error.message)
        assertTrue(server.requests.isEmpty())
    }

    private companion object {
        const val CLUSTER = "lkc-fixture1"
        const val TOPIC = "e2e-intellij-1700000000-1234abcd"
        const val STALE = "e2e-intellij-1699900000-aaaaaaaa"
        const val OLDER_STALE = "e2e-intellij-1699800000-dddddddd"
    }
}
