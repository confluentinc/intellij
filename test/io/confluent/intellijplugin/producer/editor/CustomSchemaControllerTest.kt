package io.confluent.intellijplugin.producer.editor

import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.dsl.builder.panel
import io.confluent.intellijplugin.common.models.KafkaFieldType
import io.confluent.intellijplugin.util.KafkaMessagesBundle
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.FileNotFoundException
import javax.swing.SwingUtilities

@TestApplication
class CustomSchemaControllerTest {

    private val project = ProjectManager.getInstance().defaultProject
    private lateinit var controller: CustomSchemaController

    @AfterEach
    fun tearDown() {
        if (::controller.isInitialized) SwingUtilities.invokeAndWait { Disposer.dispose(controller) }
    }

    @Test
    fun `should require a schema file when the custom Avro file path is blank`() {
        SwingUtilities.invokeAndWait {
            controller = CustomSchemaController(project, isKey = false)
            panel { controller.initComponent(this) }
            controller.setLanguage(KafkaFieldType.AVRO_CUSTOM)

            val expected = KafkaMessagesBundle.message("validator.schema.file.empty")
            assertEquals(expected, controller.getValidationInfo()?.message)
            assertEquals(expected, assertThrows<FileNotFoundException> { controller.getSchema() }.message)
        }
    }
}
