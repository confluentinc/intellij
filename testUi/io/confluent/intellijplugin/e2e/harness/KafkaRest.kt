package io.confluent.intellijplugin.e2e.harness

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.toJavaDuration

/** A failed Kafka REST call, named by its step and status only: the response body may quote the request. */
class KafkaRestException(val step: String, val status: Int) : RuntimeException(
    "Kafka REST $step failed: HTTP $status" + when (status) {
        401 -> "; the E2E Kafka API key is wrong or belongs to another cluster"
        403 -> "; the E2E Kafka API key lacks an ACL for this"
        else -> ""
    },
)

/** The CCloud Kafka REST v3 calls the UI tests use to own their topics, authenticated with a Kafka API key. */
class KafkaRest(
    private val baseUrl: URI,
    key: KafkaApiKey,
    private val requestTimeout: Duration = 30.seconds,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(requestTimeout.toJavaDuration()).build(),
) {
    private val authorization = "Basic " + Base64.getEncoder().encodeToString("${key.key}:${key.secret}".toByteArray())
    private val json = ObjectMapper()

    /** Fails unless the key can reach [clusterId]: a key for another cluster on the same host is refused. */
    fun checkCluster(clusterId: String) {
        send("find cluster $clusterId", "GET", "$CLUSTERS/$clusterId")
    }

    fun topicNames(clusterId: String): List<String> =
        send("list topics", "GET", topics(clusterId)).body.path("data").map { it.path("topic_name").asText() }

    fun createTopic(clusterId: String, name: String) {
        send("create topic", "POST", topics(clusterId), mapOf("topic_name" to name, "partitions_count" to 1))
    }

    /** Waits until [name] lists a partition: CCloud creates topics asynchronously, so a produce can 404 before. */
    fun awaitPartition(clusterId: String, name: String, timeout: Duration) {
        val deadline = TimeSource.Monotonic.markNow() + timeout
        while (true) {
            val response = send("list partitions", "GET", "${topics(clusterId)}/$name/partitions", allowNotFound = true)
            if (response.status != 404 && !response.body.path("data").isEmpty) return
            if (deadline.hasPassedNow()) throw KafkaRestException("wait for the new topic's partition", response.status)
            Thread.sleep(POLL_INTERVAL.inWholeMilliseconds)
        }
    }

    fun produce(clusterId: String, topic: String, key: String, value: String) {
        val record = mapOf(
            "partition_id" to 0,
            "key" to mapOf("type" to "STRING", "data" to key),
            "value" to mapOf("type" to "STRING", "data" to value),
        )
        // the HTTP status covers the request; error_code covers the record
        val result = send("produce", "POST", "${topics(clusterId)}/$topic/records", record).body.path("error_code").asInt()
        if (result != 200) throw KafkaRestException("produce", result)
    }

    /** Deletes [name]; false if it didn't exist. */
    fun deleteTopic(clusterId: String, name: String): Boolean =
        send("delete topic", "DELETE", "${topics(clusterId)}/$name", allowNotFound = true).status != 404

    private class Response(val status: Int, val body: JsonNode)

    private fun send(step: String, method: String, path: String, body: Any? = null, allowNotFound: Boolean = false): Response {
        val publisher = body?.let { BodyPublishers.ofString(json.writeValueAsString(it)) } ?: BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(baseUrl.resolve(path))
            .timeout(requestTimeout.toJavaDuration())
            .header("Authorization", authorization)
            .header("Content-Type", "application/json")
            .method(method, publisher)
            .build()
        val response = http.send(request, BodyHandlers.ofString())
        val status = response.statusCode()
        if (status !in 200..299 && !(allowNotFound && status == 404)) throw KafkaRestException(step, status)
        val text = response.body()
        return Response(status, if (text.isNullOrBlank()) json.createObjectNode() else json.readTree(text))
    }

    private fun topics(clusterId: String) = "$CLUSTERS/$clusterId/topics"

    companion object {
        private const val CLUSTERS = "/kafka/v3/clusters"
        private val POLL_INTERVAL = 1.seconds

        /** CCloud serves Kafka REST on port 443 of the cluster's bootstrap host. */
        fun baseUrl(bootstrap: String): URI = URI("https://${bootstrap.substringBefore(':')}:443")
    }
}
