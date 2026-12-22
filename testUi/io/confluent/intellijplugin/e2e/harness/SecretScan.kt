package io.confluent.intellijplugin.e2e.harness

import com.intellij.tools.ide.util.common.logError
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo
import kotlin.streams.asSequence

/** Finds files under a directory that contain a secret value, so a leak fails the test instead of shipping. */
object SecretScan {
    /** Present in a dir until a scan of it finishes and clears it; `make ci-e2e-artifacts` won't upload that dir. */
    const val INCOMPLETE_MARKER = "SCAN-INCOMPLETE"

    // shorter values match by chance in binary files
    private const val MIN_SECRET_LENGTH = 6
    private const val CHUNK_SIZE = 1 shl 20

    /** Marks [dir] unscanned, creating it, so a test killed before its scan never ships its artifacts. */
    fun markPending(dir: Path) {
        createMarker(dir.createDirectories())
    }

    /** Relative paths of the files that contain any of [secrets], compared byte for byte. */
    fun filesContaining(dir: Path, secrets: Collection<String>): List<Path> {
        val needles = secrets.filter { it.length >= MIN_SECRET_LENGTH }.map { latin1(it.toByteArray()) }
        // the IDE can fail before any artifact is written
        if (needles.isEmpty() || !dir.exists()) return emptyList()
        return Files.walk(dir).use { paths ->
            paths.asSequence()
                .filter { it.isRegularFile() && containsAnyOrUnreadable(it, needles) }
                .map { it.relativeTo(dir) }
                .sorted()
                .toList()
        }
    }

    /**
     * The failure to throw for a test that ended with [failure], after scanning [dir] for [secrets]. Withholds a
     * failure whose text holds a secret, and clears [INCOMPLETE_MARKER] only when no unscanned or leaked file is left
     * and [filesMayChange] is false.
     */
    fun checkArtifacts(
        dir: Path,
        secrets: Collection<String>,
        failure: Throwable?,
        filesMayChange: Boolean,
    ): Throwable? {
        val scan = try {
            deleteLeaks(dir, secrets)
        } catch (e: IOException) {
            unscanned(dir, e)
        } catch (e: UncheckedIOException) {
            unscanned(dir, e)
        }
        if (!scan.filesLeft && !filesMayChange) clearMarker(dir, scan.failure ?: failure)
        val safeFailure = withheld(failure, secrets)
        // withheld before attaching, so a secret in the test failure doesn't also hide which files leaked
        val outcome = scan.failure?.let { leak -> withheld(leak.apply { safeFailure?.let(::addSuppressed) }, secrets) }
            ?: safeFailure
        if (filesMayChange) keepPending(dir, outcome)
        return outcome
    }

    // recreates the marker too, since unscanned() may have deleted it; a passing test still passes, per clearMarker
    private fun keepPending(dir: Path, outcome: Throwable?) {
        val note = AssertionError(
            "an artifact copy was still running after the scan, so $INCOMPLETE_MARKER stays in $dir and CI won't upload it",
        )
        runCatching { markPending(dir) }.exceptionOrNull()?.let(note::addSuppressed)
        if (outcome != null) outcome.addSuppressed(note) else logError("[e2e] ${note.stackTraceToString()}")
    }

    // Gradle prints a failure's whole text, causes and suppressed included, to the job log and the JUnit XML
    private fun withheld(failure: Throwable?, secrets: Collection<String>): Throwable? {
        val text = failure?.stackTraceToString() ?: return null
        if (secrets.none { it.length >= MIN_SECRET_LENGTH && it in text }) return failure
        val what = failure.javaClass.name
        return AssertionError("a secret value appeared in the test failure, so its text was withheld: $what")
    }

    private class Scan(val failure: AssertionError?, val filesLeft: Boolean)

    private fun deleteLeaks(dir: Path, secrets: Collection<String>): Scan {
        val found = filesContaining(dir, secrets).ifEmpty { return Scan(null, filesLeft = false) }
        // a video can show the secret on screen, where a byte search can't find it
        val leaked = (found + videos(dir)).distinct().sorted()
        val error = AssertionError("secret value found in test artifacts, files deleted: ${leaked.joinToString()}")
        val undeleted = leaked.mapNotNull { file ->
            runCatching { dir.resolve(file).deleteIfExists() }.exceptionOrNull()
        }
        undeleted.forEach(error::addSuppressed)
        if (undeleted.isNotEmpty()) markIncomplete(dir, error)
        return Scan(error, filesLeft = undeleted.isNotEmpty())
    }

    private fun videos(dir: Path): List<Path> = Files.walk(dir).use { paths ->
        paths.asSequence().filter { it.isRegularFile() && it.extension == "mp4" }.map { it.relativeTo(dir) }.toList()
    }

    // nothing unscanned may ship, so delete what can be deleted; an I/O message names paths, not contents
    @OptIn(ExperimentalPathApi::class)
    private fun unscanned(dir: Path, cause: Exception): Scan {
        val deleted = runCatching { dir.deleteRecursively() }.isSuccess
        val what = if (deleted) "deleted them" else "could not delete all of them"
        val message = "could not scan the test artifacts for secrets, so $what: ${cause.javaClass.simpleName}"
        val error = AssertionError(message, cause)
        if (!deleted) markIncomplete(dir, error)
        return Scan(error, filesLeft = !deleted)
    }

    // the CI epilogue uploads even after a failed test, so this is what keeps undeleted files from shipping
    private fun markIncomplete(dir: Path, error: AssertionError) {
        runCatching { createMarker(dir) }.exceptionOrNull()?.let(error::addSuppressed)
    }

    private fun createMarker(dir: Path) {
        val marker = dir.resolve(INCOMPLETE_MARKER)
        if (!marker.exists()) marker.createFile()
    }

    // a stuck marker only keeps the artifacts from uploading, so it doesn't fail a test that passed
    private fun clearMarker(dir: Path, failure: Throwable?) {
        val problem = runCatching { dir.resolve(INCOMPLETE_MARKER).deleteIfExists() }.exceptionOrNull() ?: return
        if (failure != null) {
            failure.addSuppressed(problem)
        } else {
            logError("[e2e] could not clear $INCOMPLETE_MARKER in $dir, so CI won't upload it: $problem")
        }
    }

    // a file that can't be read can't be cleared, so it counts as a hit and gets deleted
    private fun containsAnyOrUnreadable(file: Path, needles: List<String>): Boolean =
        try {
            containsAny(file, needles)
        } catch (_: IOException) {
            true
        }

    // streams the file in chunks (heap dumps can outgrow the test JVM), keeping an overlap so a value split
    // across two chunks still matches
    private fun containsAny(file: Path, needles: List<String>): Boolean {
        val overlap = needles.maxOf { it.length } - 1
        val buffer = ByteArray(CHUNK_SIZE)
        var tail = ""
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return false
                val window = tail + latin1(buffer, read)
                if (needles.any { it in window }) return true
                tail = window.takeLast(overlap)
            }
        }
    }

    // ISO-8859-1 maps each byte to one char, so string search equals byte search
    private fun latin1(bytes: ByteArray, length: Int = bytes.size) = String(bytes, 0, length, Charsets.ISO_8859_1)
}
