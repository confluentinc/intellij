package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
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

        val failure = SecretScan.leakFailure(missing, listOf(secret))

        assertNull(failure)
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

        val failure = SecretScan.leakFailure(dir, listOf(secret))

        assertEquals("secret value found in test artifacts, files deleted: idea.log", failure?.message)
        assertFalse(failure!!.stackTraceToString().contains(secret))
        assertFalse(dir.resolve("idea.log").exists())
        assertTrue(dir.resolve("clean.txt").exists())
    }

    @Test
    fun `should report no leak for clean artifacts`(@TempDir dir: Path) {
        dir.resolve("clean.txt").writeText("fine")

        val failure = SecretScan.leakFailure(dir, listOf(secret))

        assertNull(failure)
    }
}
