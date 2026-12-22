package io.confluent.intellijplugin.e2e.harness

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.HttpTimeoutException
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.toJavaDuration

/** A failed Kafka REST call, named by its step and status only: the response body may quote the request. */
class KafkaRestException(val step: String, val status: Int, detail: String? = null) : RuntimeException(
    "Kafka REST $step failed: HTTP $status" + when {
        detail != null -> "; $detail"
        status == 401 -> "; the E2E Kafka API key is wrong or belongs to another cluster"
        status == 403 -> "; the E2E Kafka API key lacks an ACL for this"
        status == 404 -> "; check cluster.id in ccloud.properties"
        else -> ""
    },
)

/** The CCloud Kafka REST v3 calls the UI tests use to own topics on [clusterId], with that cluster's API key. */
class KafkaRest(
    private val baseUrl: URI,
    val clusterId: String,
    key: KafkaApiKey,
    private val requestTimeout: Duration = 30.seconds,
    private val env: Map<String, String> = System.getenv(),
    private val now: () -> Instant = Instant::now,
) {
    private val http = HttpClient.newBuilder().connectTimeout(requestTimeout.toJavaDuration()).build()
    private val authorization = "Basic " + Base64.getEncoder().encodeToString("${key.key}:${key.secret}".toByteArray())
    private val json = ObjectMapper()
    private val topics = "$CLUSTERS/$clusterId/topics"

    /** Fails unless the key can reach [clusterId]: a key for another cluster on the same host is refused. */
    fun checkCluster() {
        send("find cluster $clusterId", "GET", "$CLUSTERS/$clusterId")
    }

    fun topicNames(): List<String> {
        val names = mutableListOf<String>()
        var path = topics
        repeat(MAX_PAGES) {
            val page = send("list topics", "GET", path).body
            page.path("data").mapTo(names) { it.path("topic_name").asText() }
            val next = page.path("metadata").path("next").textValue()?.takeIf { it.isNotBlank() } ?: return names
            val url = baseUrl.resolve(next)
            // the request carries the API key's Authorization header with it
            check(sameOrigin(url, baseUrl)) {
                "Kafka REST list topics returned a next page link on another host"
            }
            path = next
        }
        error("Kafka REST list topics returned more than $MAX_PAGES pages")
    }

    fun createTopic(name: String) {
        send("create topic", "POST", topics, mapOf("topic_name" to name, "partitions_count" to 1))
    }

    /** Waits until [name] lists a partition: CCloud creates topics asynchronously, so a produce can 404 before. */
    fun awaitPartition(name: String, timeout: Duration) {
        val deadline = TimeSource.Monotonic.markNow() + timeout
        while (true) {
            val response = send("list partitions", "GET", "$topics/$name/partitions", allowNotFound = true)
            if (response.status != 404 && !response.body.path("data").isEmpty) return
            check(!deadline.hasPassedNow()) {
                "topic $name listed no partition within $timeout; the last poll got HTTP ${response.status}"
            }
            Thread.sleep(POLL_INTERVAL.inWholeMilliseconds)
        }
    }

    fun produce(topic: String, key: String, value: String) {
        val record = mapOf(
            "partition_id" to 0,
            "key" to mapOf("type" to "STRING", "data" to key),
            "value" to mapOf("type" to "STRING", "data" to value),
        )
        // the HTTP status covers the request; error_code covers the record
        val result = send("produce", "POST", "$topics/$topic/records", record).body.get("error_code")
        checkNotNull(result) { "Kafka REST produce accepted the request but its result had no error_code" }
        check(result.asInt() == 200) {
            "Kafka REST produce accepted the request but the record failed with error_code ${result.asInt()}"
        }
    }

    /** Deletes [name]; false if it didn't exist. */
    fun deleteTopic(name: String): Boolean =
        send("delete topic", "DELETE", "$topics/$name", allowNotFound = true).status != 404

    private class Response(val status: Int, val body: JsonNode)

    private fun send(step: String, method: String, path: String, body: Any? = null, allowNotFound: Boolean = false): Response {
        val publisher = body?.let { BodyPublishers.ofString(json.writeValueAsString(it)) } ?: BodyPublishers.noBody()
        // past the deadline Semaphore kills the job before it uploads the test reports
        val timeout = E2eConfig.capAtDeadline(
            requestTimeout, "the Kafka REST step '$step'", env, now(), minimum = 1.seconds, reserve = Duration.ZERO,
        )
        val request = HttpRequest.newBuilder(baseUrl.resolve(path))
            .timeout(timeout.toJavaDuration())
            .header("Authorization", authorization)
            .header("Content-Type", "application/json")
            .method(method, publisher)
            .build()
        val response = await(http.sendAsync(request, BodyHandlers.ofString()), timeout)
        val status = response.statusCode()
        if (status !in 200..299 && !(allowNotFound && status == 404)) throw KafkaRestException(step, status)
        val text = response.body()
        if (text.isNullOrBlank()) return Response(status, json.createObjectNode())
        // Jackson's parse error quotes the body
        val body = try {
            json.readTree(text)
        } catch (e: JsonProcessingException) {
            throw KafkaRestException(step, status, "the response body isn't JSON")
        }
        return Response(status, body)
    }

    // the request timeout stops at the response headers, so a stalled body would wait until Semaphore kills the job
    private fun <T> await(call: CompletableFuture<T>, timeout: Duration): T =
        try {
            call.get(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            call.cancel(true)
            throw HttpTimeoutException("request timed out")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            call.cancel(true)
            throw e
        }

    companion object {
        private const val CLUSTERS = "/kafka/v3/clusters"
        private val POLL_INTERVAL = 1.seconds
        internal const val MAX_PAGES = 50

        internal fun sameOrigin(a: URI, b: URI): Boolean =
            a.scheme.equals(b.scheme, ignoreCase = true) && a.host.equals(b.host, ignoreCase = true) &&
                effectivePort(a) == effectivePort(b)

        private fun effectivePort(uri: URI): Int = when {
            uri.port != -1 -> uri.port
            uri.scheme.equals("https", ignoreCase = true) -> 443
            uri.scheme.equals("http", ignoreCase = true) -> 80
            else -> -1
        }

        /** CCloud serves Kafka REST on port 443 of the cluster's bootstrap host. */
        fun baseUrl(bootstrap: String): URI = URI("https://${bootstrap.substringBefore(':')}:443")
    }
}
