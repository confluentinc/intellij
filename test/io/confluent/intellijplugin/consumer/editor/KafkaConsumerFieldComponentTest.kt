package io.confluent.intellijplugin.consumer.editor

import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.dsl.builder.panel
import io.confluent.intellijplugin.common.models.KafkaFieldType
import io.confluent.intellijplugin.common.models.TopicInEditor
import io.confluent.intellijplugin.data.BaseClusterDataManager
import io.confluent.intellijplugin.registry.KafkaRegistryType
import io.confluent.intellijplugin.util.KafkaMessagesBundle
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import javax.swing.SwingUtilities

@TestApplication
class KafkaConsumerFieldComponentTest {

    private lateinit var consumerPanel: KafkaConsumerPanel
    private lateinit var component: KafkaConsumerFieldComponent

    @AfterEach
    fun tearDown() {
        SwingUtilities.invokeAndWait {
            if (::component.isInitialized) Disposer.dispose(component)
            // The schema combo box registers a listener cleanup on the (mocked) panel.
            if (::consumerPanel.isInitialized) Disposer.dispose(consumerPanel)
        }
    }

    @Test
    fun `should block Start Consuming when the custom Avro schema file path is blank`() {
        SwingUtilities.invokeAndWait {
            val kafkaManager = mock<BaseClusterDataManager> {
                on { registryType } doReturn KafkaRegistryType.NONE
                on { getSchemasForEditor() } doReturn emptyList()
            }
            consumerPanel = mock<KafkaConsumerPanel> {
                on { this.kafkaManager } doReturn kafkaManager
                on { topicComboBox } doReturn ComboBox<TopicInEditor>()
            }
            component = KafkaConsumerFieldComponent(
                ProjectManager.getInstance().defaultProject, consumerPanel, isKey = false
            )
            panel { component.createComponent(this) }
            component.fieldTypeComboBox.item = KafkaFieldType.AVRO_CUSTOM

            assertEquals(
                KafkaMessagesBundle.message("validator.schema.file.empty"),
                component.getValidationInfo()?.message
            )
        }
    }
}
