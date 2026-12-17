package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

class ArtifactCollectorTest {

    @Test
    fun `should copy a log directory into the reports dir`(@TempDir dir: Path) {
        val logDir = dir.resolve("ide/log").createDirectories()
        logDir.resolve("idea.log").writeText("plugin loaded")
        val collector = ArtifactCollector(dir.resolve("reports"))

        val problem = collector.publish(logDir, "log")

        assertEquals(null, problem)
        assertEquals("plugin loaded", dir.resolve("reports/log/idea.log").readText())
    }

    @Test
    fun `should copy a single file under its artifact name`(@TempDir dir: Path) {
        val screenshot = dir.resolve("001_end/full_screen.png").also { it.parent.createDirectories() }
        screenshot.writeText("png")
        val collector = ArtifactCollector(dir.resolve("reports"))

        val problem = collector.publish(screenshot, "end-state.png")

        assertEquals(null, problem)
        assertEquals("png", dir.resolve("reports/end-state.png").readText())
    }

    @Test
    fun `should return the problem instead of throwing when the source is missing`(@TempDir dir: Path) {
        val collector = ArtifactCollector(dir.resolve("reports"))
        val missing = dir.resolve("no-such-log-dir")

        val problem = collector.publish(missing, "log")

        assertTrue(missing.toString() in problem.orEmpty(), problem)
    }

    @Test
    fun `should return the problem instead of throwing when the copy fails`(@TempDir dir: Path) {
        val screenshot = dir.resolve("full_screen.png").also { it.writeText("png") }
        // a file where the reports dir should be makes createDirectories fail
        val collector = ArtifactCollector(dir.resolve("reports").createFile())

        val problem = collector.publish(screenshot, "shots/end-state.png")

        assertTrue("end-state.png" in problem.orEmpty(), problem)
    }

    @Test
    fun `should copy the rest of a directory and name each file it could not copy`(@TempDir dir: Path) {
        val logDir = dir.resolve("log").createDirectories()
        val logs = (1..5).map { logDir.resolve("idea.$it.log").also { log -> log.writeText("plugin loaded") } }
        logDir.resolve("locked.log").also { it.writeText("secret") }.setPosixFilePermissions(emptySet())
        val collector = ArtifactCollector(dir.resolve("reports"))

        val problem = collector.publish(logDir, "log")

        assertTrue("locked.log" in problem.orEmpty(), problem)
        logs.forEach { assertEquals("plugin loaded", dir.resolve("reports/log/${it.fileName}").readText()) }
    }
}
