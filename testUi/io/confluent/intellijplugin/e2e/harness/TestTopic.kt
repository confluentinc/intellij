package io.confluent.intellijplugin.e2e.harness

import com.intellij.tools.ide.util.common.logError
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** A topic a UI test created on the CCloud test cluster, deleted when the test ends. */
class TestTopic private constructor(private val rest: KafkaRest, val clusterId: String, val name: String) {

    fun produce(key: String, value: String) = rest.produce(clusterId, name, key, value)

    companion object {
        // the tool window lists at most 100 topics per cluster
        internal const val MAX_TOPICS = 80
        private val PARTITION_TIMEOUT = 60.seconds

        /**
         * Sweeps topics earlier runs left behind, then creates [name] with one partition and waits until it can
         * take a record. The caller names the topic, so its `finally` can delete one that [create] left half made.
         */
        fun create(rest: KafkaRest, clusterId: String, name: String, now: Instant = Instant.now()): TestTopic {
            val remaining = sweep(rest, clusterId, now)
            check(remaining <= MAX_TOPICS) {
                "the cluster $clusterId holds $remaining topics; the test cluster should hold at most $MAX_TOPICS"
            }
            rest.createTopic(clusterId, name)
            rest.awaitPartition(clusterId, name, E2eConfig.timeout(PARTITION_TIMEOUT))
            return TestTopic(rest, clusterId, name)
        }

        /** Deletes [name] if [clusterId] was found; logs a failure instead of hiding the test's own. */
        fun deleteByName(rest: KafkaRest, clusterId: String?, name: String) {
            if (clusterId == null) return
            try {
                rest.deleteTopic(clusterId, name)
            } catch (e: KafkaRestException) {
                logError("[e2e] could not delete topic $name: ${e.message}")
            } catch (e: IOException) {
                logError("[e2e] could not delete topic $name: ${e.javaClass.simpleName}")
            }
        }

        // deletes this suite's topics more than a day old (a killed run never deleted them, and a concurrent run's
        // are younger); returns how many topics remain
        private fun sweep(rest: KafkaRest, clusterId: String, now: Instant): Int {
            val names = rest.topicNames(clusterId)
            val removed = names.filter { TestTopicName.isStale(it, now) }.count { stale ->
                try {
                    // false means another run's sweep got there first; either way it's gone
                    rest.deleteTopic(clusterId, stale)
                    true
                } catch (e: KafkaRestException) {
                    // a key without the delete ACL would fail this test's own cleanup too
                    if (e.status == 403) throw e
                    logError("[e2e] could not sweep topic $stale: ${e.message}")
                    false
                } catch (e: IOException) {
                    logError("[e2e] could not sweep topic $stale: ${e.javaClass.simpleName}")
                    false
                }
            }
            return names.size - removed
        }
    }
}
