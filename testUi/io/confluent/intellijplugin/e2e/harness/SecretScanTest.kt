package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isReadable
import kotlin.io.path.isWritable
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class SecretScanTest {

    private val secret = "SENTINEL-secret-value"

    @Test
    fun `should list files containing a secret by relative path`(@TempDir dir: Path) {
        dir.resolve("logs").createDirectories()
        dir.resolve("logs/idea.log").writeText("signed in with $secret here")
        dir.resolve("clean.txt").writeText("nothing to see")

        val found = SecretScan.filesContaining(dir, listOf(secret))

        assertEquals(listOf(Path.of("logs/idea.log")), found)
    }

    @Test
    fun `should find a secret inside a binary file`(@TempDir dir: Path) {
        dir.resolve("shot.png").writeBytes(byteArrayOf(0, -1, 7) + secret.toByteArray() + byteArrayOf(0, 0))

        val found = SecretScan.filesContaining(dir, listOf(secret))

        assertEquals(listOf(Path.of("shot.png")), found)
    }

    @Test
    fun `should ignore secrets shorter than six characters`(@TempDir dir: Path) {
        dir.resolve("log.txt").writeText("a b c abc")

        val found = SecretScan.filesContaining(dir, listOf("abc"))

        assertEquals(emptyList<Path>(), found)
    }

    @Test
    fun `should return no leak when the directory was never created`(@TempDir dir: Path) {
        val missing = dir.resolve("never-created")

        val outcome = SecretScan.checkArtifacts(missing, listOf(secret), failure = null, filesMayChange = false)

        assertNull(outcome)
    }

    @Test
    fun `should return nothing for a clean directory`(@TempDir dir: Path) {
        dir.resolve("log.txt").writeText("all clean")

        val found = SecretScan.filesContaining(dir, listOf(secret))

        assertEquals(emptyList<Path>(), found)
    }

    @Test
    fun `should find a secret split across two read chunks`(@TempDir dir: Path) {
        val padding = ByteArray((1 shl 20) - 5) { 'x'.code.toByte() }
        dir.resolve("big.log").writeBytes(padding + secret.toByteArray())

        val found = SecretScan.filesContaining(dir, listOf(secret))

        assertEquals(listOf(Path.of("big.log")), found)
    }

    @Test
    fun `should delete leaked files and name them without the secret`(@TempDir dir: Path) {
        dir.resolve("idea.log").writeText("password=$secret")
        dir.resolve("clean.txt").writeText("fine")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = false)

        assertEquals("secret value found in test artifacts, files deleted: idea.log", outcome?.message)
        assertFalse(outcome!!.stackTraceToString().contains(secret))
        assertFalse(dir.resolve("idea.log").exists())
        assertTrue(dir.resolve("clean.txt").exists())
    }

    @Test
    fun `should delete a recording when another file leaked a secret`(@TempDir dir: Path) {
        dir.resolve("idea.log").writeText("password=$secret")
        dir.resolve("recording.mp4").writeText("frames")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = false)

        assertEquals("secret value found in test artifacts, files deleted: idea.log, recording.mp4", outcome?.message)
        assertFalse(dir.resolve("recording.mp4").exists())
    }

    @Test
    fun `should keep a recording when nothing leaked`(@TempDir dir: Path) {
        dir.resolve("recording.mp4").writeText("frames")

        SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = false)

        assertTrue(dir.resolve("recording.mp4").exists())
    }

    @Test
    fun `should report a file it cannot read`(@TempDir dir: Path) {
        val locked = dir.resolve("locked.log").apply { writeText("unknown content") }
        locked.toFile().setReadable(false)
        assumeFalse(locked.isReadable(), "root reads every file")

        val found = SecretScan.filesContaining(dir, listOf(secret))

        assertEquals(listOf(Path.of("locked.log")), found)
    }

    @Test
    fun `should keep the test failure when the scan itself fails`(@TempDir dir: Path) {
        val reports = dir.resolve("reports").createDirectories()
        val sub = reports.resolve("sub").createDirectories().apply { toFile().setReadable(false) }
        assumeFalse(sub.isReadable(), "root reads every directory")
        val testFailure = IllegalStateException("the real failure")

        val outcome = SecretScan.checkArtifacts(reports, listOf(secret), testFailure, filesMayChange = false)

        assertTrue(outcome is AssertionError, "got $outcome")
        assertTrue(outcome!!.message!!.startsWith("could not scan the test artifacts for secrets"))
        assertEquals(listOf(testFailure), outcome.suppressed.toList())
    }

    @Test
    fun `should clear the pending marker when the scan finds nothing`(@TempDir dir: Path) {
        SecretScan.markPending(dir)
        dir.resolve("clean.txt").writeText("fine")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = false)

        assertNull(outcome)
        assertFalse(dir.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should keep the pending marker when files may still change after the scan`(@TempDir dir: Path) {
        SecretScan.markPending(dir)

        SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = true)

        assertTrue(dir.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should tell a failing test that its artifacts won't upload when files may still change`(@TempDir dir: Path) {
        SecretScan.markPending(dir)
        val testFailure = IllegalStateException("the real failure")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), testFailure, filesMayChange = true)

        assertSame(testFailure, outcome)
        assertTrue(testFailure.suppressed.single().message!!.contains("CI won't upload it"), testFailure.stackTraceToString())
    }

    @Test
    fun `should clear the pending marker when every leaked file was deleted`(@TempDir dir: Path) {
        SecretScan.markPending(dir)
        dir.resolve("idea.log").writeText("password=$secret")

        SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = false)

        assertFalse(dir.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should keep the pending marker when a leaked file cannot be deleted`(@TempDir dir: Path) {
        SecretScan.markPending(dir)
        val sub = dir.resolve("logs").createDirectories()
        sub.resolve("idea.log").writeText("password=$secret")
        sub.toFile().setWritable(false)
        assumeFalse(sub.isWritable(), "root deletes from every directory")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), failure = null, filesMayChange = false)

        sub.toFile().setWritable(true)
        assertTrue(dir.resolve(SecretScan.INCOMPLETE_MARKER).exists())
        assertEquals(1, outcome!!.suppressed.size)
    }

    @Test
    fun `should keep the pending marker when the dir cannot be scanned`(@TempDir dir: Path) {
        val reports = dir.resolve("reports")
        SecretScan.markPending(reports)
        val sub = reports.resolve("sub").createDirectories().apply { toFile().setReadable(false) }
        assumeFalse(sub.isReadable(), "root reads every directory")

        val outcome = SecretScan.checkArtifacts(reports, listOf(secret), failure = null, filesMayChange = false)

        sub.toFile().setReadable(true)
        assertTrue(outcome!!.message!!.contains("could not delete all of them"), outcome.message)
        assertTrue(reports.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should keep a pending marker that already exists`(@TempDir dir: Path) {
        SecretScan.markPending(dir)

        SecretScan.markPending(dir)

        assertTrue(dir.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should return the test failure unchanged and clear the marker when nothing leaked`(@TempDir dir: Path) {
        SecretScan.markPending(dir)
        dir.resolve("clean.txt").writeText("fine")
        val testFailure = IllegalStateException("the real failure")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), testFailure, filesMayChange = false)

        assertSame(testFailure, outcome)
        assertFalse(dir.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should withhold a test failure whose text holds a secret`(@TempDir dir: Path) {
        val cause = IllegalArgumentException("typed $secret")
        val testFailure = IllegalStateException("the real failure").apply { addSuppressed(cause) }

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), testFailure, filesMayChange = false)

        assertTrue(outcome is AssertionError, "got $outcome")
        assertTrue(outcome!!.message!!.contains("IllegalStateException"), outcome.message)
        assertFalse(outcome.stackTraceToString().contains(secret))
    }

    @Test
    fun `should name the leaked files when the test failure's text also holds a secret`(@TempDir dir: Path) {
        dir.resolve("idea.log").writeText("password=$secret")
        val testFailure = IllegalStateException("typed $secret")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), testFailure, filesMayChange = false)

        assertEquals("secret value found in test artifacts, files deleted: idea.log", outcome?.message)
        assertTrue(outcome!!.suppressed.single().message!!.contains("IllegalStateException"), outcome.stackTraceToString())
        assertFalse(outcome.stackTraceToString().contains(secret))
    }

    @Test
    fun `should attach a marker it cannot clear to the test failure`(@TempDir dir: Path) {
        SecretScan.markPending(dir)
        dir.toFile().setWritable(false)
        assumeFalse(dir.isWritable(), "root deletes from every directory")
        val testFailure = IllegalStateException("the real failure")

        val outcome = SecretScan.checkArtifacts(dir, listOf(secret), testFailure, filesMayChange = false)

        dir.toFile().setWritable(true)
        assertSame(testFailure, outcome)
        assertEquals(1, testFailure.suppressed.size)
    }

    @Test
    fun `should create the reports dir and its pending marker`(@TempDir dir: Path) {
        val reports = dir.resolve("reports")

        SecretScan.markPending(reports)

        assertTrue(reports.resolve(SecretScan.INCOMPLETE_MARKER).exists())
    }

    @Test
    fun `should match the marker the CI artifact upload skips`() {
        val makefile = Path.of("mk-files", "e2e.mk").readText()

        assertTrue("--exclude-tag-all=${SecretScan.INCOMPLETE_MARKER}" in makefile)
    }
}
