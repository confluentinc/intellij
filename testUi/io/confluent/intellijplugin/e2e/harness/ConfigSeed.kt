package io.confluent.intellijplugin.e2e.harness

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

object ConfigSeed {
    /** Turns off plugin telemetry and the IDE's automatic trial, which reloads the plugin mid-test. */
    fun write(configDir: Path) {
        val options = configDir.resolve("options").createDirectories()
        // names from KafkaPluginSettings (@State, enableUsageData); a rename there turns telemetry back on
        options.resolve("kafka_plugin_settings.xml").writeText(
            """<application><component name="ConfluentKafkaPluginSettings">""" +
                """<option name="enableUsageData" value="false"/></component></application>"""
        )
        // the IDE skips its trial for users it thinks migrated from Community Edition
        configDir.resolve(".ce_migration_attempted").writeText("")
    }
}
