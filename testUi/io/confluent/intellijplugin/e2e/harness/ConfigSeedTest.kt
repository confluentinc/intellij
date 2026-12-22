package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

class ConfigSeedTest {

    @Test
    fun `should turn off usage data in the plugin's settings file`(@TempDir configDir: Path) {
        val expected = javaClass.getResourceAsStream("/fixtures/config/kafka_plugin_settings.xml")!!
            .bufferedReader().readText().trim()

        ConfigSeed.write(configDir)

        assertEquals(expected, configDir.resolve("options/kafka_plugin_settings.xml").readText())
    }

    @Test
    fun `should write the marker that skips the IDE's automatic trial`(@TempDir configDir: Path) {
        ConfigSeed.write(configDir)

        assertTrue(configDir.resolve(".ce_migration_attempted").exists())
    }

    @Test
    fun `should hide the plugin's notification balloons`(@TempDir configDir: Path) {
        val expected = javaClass.getResourceAsStream("/fixtures/config/notifications.xml")!!
            .bufferedReader().readText().trim()

        ConfigSeed.write(configDir)

        assertEquals(expected, configDir.resolve("options/notifications.xml").readText())
    }

    @Test
    fun `should hide a notification group the plugin declares`() {
        val pluginXml = Path.of("resources/META-INF/plugin.xml").readText()

        assertTrue(pluginXml.contains("""<notificationGroup id="${ConfigSeed.NOTIFICATION_GROUP}""""))
    }
}
