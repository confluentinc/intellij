package io.confluent.intellijplugin.e2e

import com.intellij.driver.sdk.ui.components.elements.JTreeUiComponent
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
import io.confluent.intellijplugin.e2e.harness.RejectedLogin
import io.confluent.intellijplugin.e2e.harness.TestTopic
import io.confluent.intellijplugin.e2e.objects.ConfluentToolWindow
import io.confluent.intellijplugin.e2e.objects.ConsumerEditor
import io.confluent.intellijplugin.e2e.objects.ConsumerRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CCloudConsumeTest {

    @Test
    fun `should show a record produced to a new topic when consuming from the beginning`(testInfo: TestInfo) {
        // before the topic and the IDE, which a refused sign-in would waste
        RejectedLogin.checkNotRejected()
        val user = E2eCredentials.ccloudUser()
        val resources = CCloudResources.load()
        val rest = KafkaRest(KafkaRest.baseUrl(resources.kafkaBootstrap), resources.clusterId, E2eCredentials.kafkaKey())
        // plain strings: the consumer shows a value that isn't JSON as is
        val key = "e2e-key-${UUID.randomUUID()}"
        val value = "e2e-${UUID.randomUUID()}"
        val reportsDir = E2eConfig.reportsDir(E2eConfig.testName(testInfo))

        // made before the IDE starts, so the tool window's first topic fetch already lists it
        TestTopic.withNew(rest) { topic ->
            topic.produce(key, value)
            CCloudLogin.installBrowser()

            // the sign-in test's 8 minutes, plus the topic and consumer waits
            ConfluentIde.run(testInfo, runTimeout = 13.minutes) {
                val toolWindow = ConfluentToolWindow(this)
                val consumer = ConsumerEditor(this)
                val wait = E2eConfig.timeout(30.seconds)
                toolWindow.signIn(user, reportsDir)
                toolWindow.selectEnvironment(resources.environmentName)
                var clusterShown = false
                waitFor(
                    "topic ${topic.name} listed under ${resources.clusterName}",
                    timeout = E2eConfig.timeout(2.minutes),
                    errorMessage = {
                        "topic ${topic.name} not listed under ${resources.clusterName} (cluster node shown: " +
                            "$clusterShown); the Kafka API key belongs to ${resources.clusterId}, so check that it's " +
                            "the cluster the tree shows"
                    },
                ) {
                    // the tree may still be loading the selected environment's clusters
                    clusterShown = try {
                        toolWindow.expandCluster(resources.clusterName)
                        true
                    } catch (e: JTreeUiComponent.PathNotFoundException) {
                        false
                    }
                    clusterShown && toolWindow.topicListed(resources.clusterName, topic.name)
                }
                toolWindow.selectTopic(resources.clusterName, topic.name)
                toolWindow.consumerButton().shouldBe("Consumer action enabled", enabled, wait)
                toolWindow.consumerButton().click()
                consumer.startButton().shouldBe("Consumer editor open", present, wait)
                assertEquals(topic.name, consumer.topicCombo().getSelectedItem(), "the Consumer editor's topic")
                // the default, Latests, could start after the record and miss it
                consumer.startFrom("From the beginning")

                consumer.startButton().click()

                consumer.stopButton().shouldBe("consumer running", present, wait)
                var running = true
                val rows = waitFor(
                    "a row in the Consumer results",
                    // covers the plugin's retry backoff before it gives up with an Error row
                    timeout = E2eConfig.timeout(3.minutes),
                    errorMessage = { "no rows; consumer still running: $running" },
                    getter = { consumer.rows() },
                    checker = { rows ->
                        running = consumer.stopButton().present()
                        rows.isNotEmpty() || !running
                    },
                )
                // before stopping, so a consumer that stopped on its own still reports its rows
                assertEquals(listOf(ConsumerRow(topic.name, key, value, "0", "0")), rows, "consumer still running: $running")
                consumer.stopButton().click()
                consumer.startButton().shouldBe("consumer stopped", present, wait)
            }
        }
    }
}
