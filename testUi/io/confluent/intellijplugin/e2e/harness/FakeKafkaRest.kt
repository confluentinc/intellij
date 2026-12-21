package io.confluent.intellijplugin.e2e.harness

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

/** A local stand-in for the CCloud Kafka REST API that serves fixtures and records each request. */
class FakeKafkaRest : AutoCloseable {
    class Request(val method: String, val path: String, val authorization: String?, val body: String)

    private class Reply(val status: Int, val fixture: String?)

    val requests: MutableList<Request> = CopyOnWriteArrayList()
    private val replies = mutableMapOf<String, ConcurrentLinkedQueue<Reply>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val baseUrl: URI get() = URI("http://127.0.0.1:${server.address.port}")

    init {
        server.createContext("/") { exchange ->
            exchange.use {
                val method = it.requestMethod
                val path = it.requestURI.path
                requests += Request(method, path, it.requestHeaders.getFirst("Authorization"), it.requestBody.readAllBytes().decodeToString())
                val queue = synchronized(replies) { replies["$method $path"] }
                // the last reply repeats, so a polled endpoint keeps answering
                val reply = queue?.let { q -> if (q.size > 1) q.poll() else q.peek() } ?: Reply(500, null)
                val bytes = reply.fixture?.let(::fixture) ?: ByteArray(0)
                it.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) it.responseBody.write(bytes)
            }
        }
        server.start()
    }

    /** Queues replies for [method] [path], served in order; the last one repeats. */
    fun on(method: String, path: String, vararg replies: Pair<Int, String?>): FakeKafkaRest {
        synchronized(this.replies) {
            this.replies.getOrPut("$method $path") { ConcurrentLinkedQueue() } += replies.map { Reply(it.first, it.second) }
        }
        return this
    }

    fun requests(method: String, path: String): List<Request> = requests.filter { it.method == method && it.path == path }

    override fun close() = server.stop(0)

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/kafka-rest/$name")) { "missing fixture $name" }.readAllBytes()
}
