package io.confluent.intellijplugin.e2e.harness

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** A local stand-in for the CCloud Kafka REST API that serves fixtures and records each request. */
class FakeKafkaRest : AutoCloseable {
    class Request(val method: String, val path: String, val query: String?, val authorization: String?, val body: String)

    private class Reply(val status: Int, val body: ByteArray)

    private val recorded = CopyOnWriteArrayList<Request>()
    val requests: List<Request> get() = recorded
    private val replies = mutableMapOf<String, ArrayDeque<Reply>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val baseUrl: URI get() = URI("http://127.0.0.1:${server.address.port}")

    init {
        server.createContext("/") { exchange ->
            exchange.use {
                val method = it.requestMethod
                val path = it.requestURI.path
                recorded += Request(method, path, it.requestURI.query, it.requestHeaders.getFirst("Authorization"), it.requestBody.readAllBytes().decodeToString())
                // the last reply repeats, so a polled endpoint keeps answering
                val reply = synchronized(replies) {
                    replies["$method $path"]?.let { q -> if (q.size > 1) q.removeFirst() else q.first() }
                } ?: Reply(500, ByteArray(0))
                val bytes = reply.body
                it.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) it.responseBody.write(bytes)
            }
        }
        server.start()
    }

    /**
     * Queues replies for [method] [path] (any query), served in order; the last one repeats. `{{baseUrl}}` in a
     * fixture becomes [baseUrl].
     */
    fun on(method: String, path: String, vararg replies: Pair<Int, String?>): FakeKafkaRest {
        require(replies.isNotEmpty()) { "no replies for $method $path" }
        // loaded here, so a misspelled fixture fails this call rather than the server thread
        val loaded = replies.map { (status, fixture) -> Reply(status, fixture?.let(::fixture) ?: ByteArray(0)) }
        synchronized(this.replies) {
            this.replies.getOrPut("$method $path") { ArrayDeque() } += loaded
        }
        return this
    }

    fun requests(method: String, path: String): List<Request> = requests.filter { it.method == method && it.path == path }

    override fun close() = server.stop(0)

    companion object {
        val KEY = KafkaApiKey("fixture-key", "fixture-secret")

        /** An environment whose CI deadline is [at]. */
        fun deadlineAt(at: Instant) = mapOf(E2eConfig.DEADLINE to at.epochSecond.toString())
    }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/kafka-rest/$name")) { "missing fixture $name" }.readAllBytes()
            .decodeToString().replace("{{baseUrl}}", baseUrl.toString()).encodeToByteArray()
}
