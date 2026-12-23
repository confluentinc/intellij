package io.confluent.intellijplugin.e2e.harness

import java.nio.file.Path
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.io.path.isRegularFile

object PluginZip {
    private val pluginId = "<id>${ConfluentIde.PLUGIN_ID}</id>"

    /** The `<version>` from the plugin's own `META-INF/plugin.xml`, in whichever of the zip's jars holds it. */
    fun version(zip: Path): String {
        ZipFile(zip.toFile()).use { outer ->
            for (entry in outer.entries()) {
                if (!entry.name.endsWith(".jar")) continue
                val xml = ZipInputStream(outer.getInputStream(entry)).use { jar ->
                    generateSequence { jar.nextEntry }.firstOrNull { it.name == "META-INF/plugin.xml" }
                        ?.let { jar.readBytes().decodeToString() }
                }
                // bundled libraries can carry a plugin.xml of their own
                if (xml == null || pluginId !in xml) continue
                return checkNotNull(Regex("<version>([^<]+)</version>").find(xml)) {
                    "no <version> in ${entry.name}'s plugin.xml"
                }.groupValues[1]
            }
        }
        error("no jar in $zip holds the plugin.xml of ${ConfluentIde.PLUGIN_ID}")
    }

    /** The plugin zip `testUi` built (or `E2E_PLUGIN_ZIP` overrode), checked to exist. */
    fun resolve(sysProp: String? = System.getProperty("path.to.build.plugin")): Path {
        val zip = Path.of(checkNotNull(sysProp) { "system property path.to.build.plugin is unset" })
        check(zip.isRegularFile()) { "plugin zip not found: $zip" }
        return zip
    }
}
