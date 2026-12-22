package io.confluent.intellijplugin.e2e.harness

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

object ConfigSeed {
    /** The plugin's notification group whose balloons [write] hides. */
    const val NOTIFICATION_GROUP = "Kafka Notification"

    /**
     * Turns off plugin telemetry, the IDE's automatic trial (which reloads the plugin mid-test), and the
     * [NOTIFICATION_GROUP] notifications.
     */
    fun write(configDir: Path) {
        val options = configDir.resolve("options").createDirectories()
        // names from KafkaPluginSettings (@State, enableUsageData); a rename there turns telemetry back on
        options.resolve("kafka_plugin_settings.xml").writeText(
            """<application><component name="ConfluentKafkaPluginSettings">""" +
                """<option name="enableUsageData" value="false"/></component></application>"""
        )
        // the IDE skips its trial for users it thinks migrated from Community Edition
        configDir.resolve(".ce_migration_attempted").writeText("")
        // the group carries "Signed in as <email>", which a screenshot or recording would show. Not logged either, which
        // keeps it out of the Notifications tool window and the status bar. Hidden in every run, so a test can't pass
        // locally on a balloon that CI's recording hides
        options.resolve("notifications.xml").writeText(
            """<application><component name="NotificationConfiguration">""" +
                """<notification groupId="$NOTIFICATION_GROUP" displayType="NONE" shouldLog="false"/>""" +
                """</component></application>"""
        )
    }
}
