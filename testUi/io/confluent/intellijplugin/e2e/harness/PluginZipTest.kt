package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createFile
import kotlin.io.path.outputStream

class PluginZipTest {

    private val pluginXml = javaClass.getResourceAsStream("/fixtures/plugin-zip/plugin.xml")!!.readBytes()
    private val otherPluginXml = "<idea-plugin><id>org.example.bundled</id><version>1.0</version></idea-plugin>"
        .toByteArray()

    @Nested
    inner class Resolve {

        @Test
        fun `should return the zip named by the system property`(@TempDir dir: Path) {
            val zip = dir.resolve("plugin.zip").createFile()

            val resolved = PluginZip.resolve(zip.toString())

            assertEquals(zip, resolved)
        }

        @Test
        fun `should fail naming the path when the zip is missing`(@TempDir dir: Path) {
            val missing = dir.resolve("missing.zip")

            val error = assertThrows<IllegalStateException> { PluginZip.resolve(missing.toString()) }

            assertTrue(missing.toString() in error.message.orEmpty(), error.message)
        }

        @Test
        fun `should fail when the system property is unset`() {
            val error = assertThrows<IllegalStateException> { PluginZip.resolve(null) }

            assertTrue("path.to.build.plugin" in error.message.orEmpty(), error.message)
        }
    }

    @Nested
    inner class Version {

        @Test
        fun `should read the version from the jar holding the plugin's plugin xml`(@TempDir dir: Path) {
            val zip = pluginZip(
                dir,
                "Confluent/lib/other.jar" to mapOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray()),
                "Confluent/lib/bundled-lib.jar" to mapOf("META-INF/plugin.xml" to otherPluginXml),
                "Confluent/lib/plugin.jar" to mapOf("META-INF/plugin.xml" to pluginXml),
            )

            val version = PluginZip.version(zip)

            assertEquals("9.8.7", version)
        }

        @Test
        fun `should fail when no jar holds the plugin's plugin xml`(@TempDir dir: Path) {
            val zip = pluginZip(dir, "Confluent/lib/bundled-lib.jar" to mapOf("META-INF/plugin.xml" to otherPluginXml))

            val error = assertThrows<IllegalStateException> { PluginZip.version(zip) }

            assertTrue(ConfluentIde.PLUGIN_ID in error.message.orEmpty(), error.message)
        }
    }

    private fun pluginZip(dir: Path, vararg jars: Pair<String, Map<String, ByteArray>>): Path {
        val zip = dir.resolve("plugin.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            jars.forEach { (name, entries) ->
                out.putNextEntry(ZipEntry(name))
                out.write(jar(entries))
            }
        }
        return zip
    }

    private fun jar(entries: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            entries.forEach { (name, content) ->
                out.putNextEntry(ZipEntry(name))
                out.write(content)
            }
        }
        return bytes.toByteArray()
    }
}
