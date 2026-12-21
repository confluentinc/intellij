package io.confluent.intellijplugin.e2e

import com.intellij.driver.sdk.ui.enabled
import com.intellij.driver.sdk.ui.present
import com.intellij.driver.sdk.ui.shouldBe
import com.intellij.driver.sdk.waitFor
import io.confluent.intellijplugin.e2e.harness.CCloudLogin
import io.confluent.intellijplugin.e2e.harness.CCloudResources
import io.confluent.intellijplugin.e2e.harness.ConfluentIde
import io.confluent.intellijplugin.e2e.harness.E2eConfig
import io.confluent.intellijplugin.e2e.harness.E2eCredentials
import io.confluent.intellijplugin.e2e.harness.KafkaRest
import io.confluent.intellijplugin.e2e.harness.TestTopic
import io.confluent.intellijplugin.e2e.harness.TestTopicName
import io.confluent.intellijplugin.e2e.objects.ConfluentToolWindow
import io.confluent.intellijplugin.e2e.objects.ConsumerEditor
import io.confluent.intellijplugin.e2e.objects.ConsumerRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.time.Instant
import java.util.UUID
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CCloudConsumeTest {

    @Test
    fun `should show a record produced to a new topic when consuming from the beginning`(testInfo: TestInfo) {
        val user = E2eCredentials.ccloudUser()
        val resources = CCloudResources.load()
        val rest = KafkaRest(KafkaRest.baseUrl(resources.kafkaBootstrap), E2eCredentials.kafkaKey())
        val topic = TestTopicName.newName(Instant.now(), Random.Default)
        // plain strings: the consumer shows a value that isn't JSON as is
        val key = "e2e-key-${UUID.randomUUID()}"
        val value = "e2e-${UUID.randomUUID()}"
        val reportsDir = E2eConfig.reportsDir(E2eConfig.testName(testInfo))
        try {
            rest.checkCluster(resources.clusterId)
            // made before the IDE starts, so the tool window's first topic fetch already lists it
            TestTopic.create(rest, resources.clusterId, topic).produce(key, value)
            CCloudLogin.installBrowser()

            ConfluentIde.run(testInfo) {
                val toolWindow = ConfluentToolWindow(this)
                val consumer = ConsumerEditor(this)
                val wait = E2eConfig.timeout(30.seconds)
                toolWindow.signIn(user, reportsDir)
                toolWindow.selectEnvironment(resources.environmentName)
                waitFor(
                    "topic $topic listed under ${resources.clusterName}",
                    timeout = E2eConfig.timeout(2.minutes),
                    errorMessage = {
                        "topic $topic not listed under ${resources.clusterName}; the Kafka API key belongs to " +
                            "${resources.clusterId}, so check that it's the cluster the tree shows"
                    },
                ) {
                    toolWindow.expandCluster(resources.clusterName)
                    toolWindow.topicListed(resources.clusterName, topic)
                }
                toolWindow.selectTopic(resources.clusterName, topic)
                toolWindow.consumerButton().shouldBe("Consumer action enabled", enabled, wait)
                toolWindow.consumerButton().click()
                consumer.startButton().shouldBe("Consumer editor open", present, wait)
                assertEquals(topic, consumer.topicCombo().getSelectedItem(), "the Consumer editor's topic")
                // the default, Latests, could start after the record and miss it
                consumer.startFrom("From the beginning")

                consumer.startButton().click()

                consumer.stopButton().shouldBe("consumer running", present, wait)
                var rows = emptyList<ConsumerRow>()
                waitFor(
                    "a row in the Consumer results",
                    // covers the plugin's retry backoff before it gives up with an Error row
                    timeout = E2eConfig.timeout(3.minutes),
                    errorMessage = { "no rows; consumer still running: ${consumer.stopButton().present()}" },
                ) {
                    rows = consumer.rows()
                    rows.isNotEmpty() || !consumer.stopButton().present()
                }
                consumer.stopButton().click()
                consumer.startButton().shouldBe("consumer stopped", present, wait)
                val row = rows.singleOrNull() ?: throw AssertionError("expected one row, got: $rows")
                val shown = listOf(row.topic, row.key, row.value, row.partition, row.offset)
                assertEquals(listOf(topic, key, value, "0", "0"), shown, "row: $row")
            }
        } finally {
            // also covers a create that failed after the broker made the topic
            TestTopic.deleteByName(rest, resources.clusterId, topic)
        }
    }
}
