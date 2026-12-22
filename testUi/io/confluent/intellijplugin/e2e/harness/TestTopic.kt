package io.confluent.intellijplugin.e2e.harness

import com.intellij.tools.ide.util.common.logError
import java.io.IOException
import java.time.Instant
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/** A topic a UI test owns on the CCloud test cluster, for as long as [withNew]'s block runs. */
class TestTopic private constructor(private val rest: KafkaRest, val name: String) {

    fun produce(key: String, value: String) = rest.produce(name, key, value)

    companion object {
        // the tool window lists at most 100 topics per cluster
        internal const val MAX_TOPICS = 80
        private val PARTITION_TIMEOUT = 60.seconds

        /**
         * Checks that the key reaches the cluster, sweeps topics earlier runs left behind, then creates [name] with
         * one partition and runs [block] once it can take a record. Deletes the topic afterward, even when creating
         * it failed partway.
         */
        fun <T> withNew(
            rest: KafkaRest,
            now: Instant = Instant.now(),
            name: String = TestTopicName.newName(now, Random.Default),
            block: (TestTopic) -> T,
        ): T {
            require(TestTopicName.createdAt(name) != null) {
                "$name isn't a name from TestTopicName, so a later sweep could not delete it"
            }
            rest.checkCluster()
            val remaining = sweep(rest, now)
            check(remaining <= MAX_TOPICS) {
                "$remaining test topics younger than a day remain on ${rest.clusterId}; at most $MAX_TOPICS may, so the " +
                    "tool window, which lists 100 topics per cluster, still shows the new one"
            }
            var passed = false
            try {
                rest.createTopic(name)
                rest.awaitPartition(name, E2eConfig.timeout(PARTITION_TIMEOUT))
                return block(TestTopic(rest, name)).also { passed = true }
            } finally {
                // a 403 can't hide a test failure once the block passed, and left alone it leaks a topic every run
                tryDelete(rest, name, "delete", failOn403 = passed)
            }
        }

        // deletes this suite's topics more than a day old (a killed run never deleted them, and a concurrent run's
        // are younger); returns how many of this suite's topics remain, the only ones the key's ACLs list anyway
        private fun sweep(rest: KafkaRest, now: Instant): Int {
            val names = rest.topicNames().filter { TestTopicName.createdAt(it) != null }
            val removed = names.filter { TestTopicName.isStale(it, now) }.count { trySweep(rest, it) }
            return names.size - removed
        }

        // false when only this topic's delete failed; anything else (a key without the delete ACL, which would fail
        // this test's own cleanup too, or the CI deadline) stops the sweep
        private fun trySweep(rest: KafkaRest, name: String): Boolean =
            try {
                rest.deleteTopic(name)
                true
            } catch (e: KafkaRestException) {
                if (e.status == 403) throw e
                logError("[e2e] could not sweep topic $name: ${e.message}")
                false
            } catch (e: IOException) {
                logError("[e2e] could not sweep topic $name: ${e.javaClass.simpleName}")
                false
            }

        // false when the delete failed; logs instead of throwing (unless failOn403), so it can't hide a test failure
        private fun tryDelete(rest: KafkaRest, name: String, verb: String, failOn403: Boolean = false): Boolean =
            try {
                // false means another run's sweep got there first; either way it's gone
                rest.deleteTopic(name)
                true
            } catch (e: KafkaRestException) {
                if (failOn403 && e.status == 403) throw e
                logError("[e2e] could not $verb topic $name: ${e.message}")
                false
            } catch (e: CiDeadlineException) {
                logError("[e2e] could not $verb topic $name: ${e.message}")
                false
            } catch (e: Exception) {
                if (e is InterruptedException) Thread.currentThread().interrupt()
                logError("[e2e] could not $verb topic $name: ${e.javaClass.simpleName}")
                false
            }
    }
}
