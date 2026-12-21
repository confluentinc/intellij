package io.confluent.intellijplugin.e2e.harness

import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo
import kotlin.streams.asSequence

/** Finds files under a directory that contain a secret value, so a leak fails the test instead of shipping. */
object SecretScan {
    /** Left in a test's reports dir when cleanup didn't finish; `make ci-e2e-artifacts` won't upload that dir. */
    const val INCOMPLETE_MARKER = "SCAN-INCOMPLETE"

    // shorter values match by chance in binary files
    private const val MIN_SECRET_LENGTH = 6
    private const val CHUNK_SIZE = 1 shl 20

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

    /** Deletes the files under [dir] that contain a secret and returns a failure naming them, or null. */
    fun leakFailure(dir: Path, secrets: Collection<String>): AssertionError? {
        val leaked = filesContaining(dir, secrets).ifEmpty { return null }
        val error = AssertionError("secret value found in test artifacts, files deleted: ${leaked.joinToString()}")
        val undeleted = leaked.mapNotNull { file ->
            runCatching { dir.resolve(file).deleteIfExists() }.exceptionOrNull()
        }
        undeleted.forEach(error::addSuppressed)
        if (undeleted.isNotEmpty()) markIncomplete(dir, error)
        return error
    }

    /** The failure to throw for a test that ended with [failure], after scanning [dir] for [secrets]. */
    fun checkArtifacts(dir: Path, secrets: Collection<String>, failure: Throwable?): Throwable? {
        val leak = try {
            leakFailure(dir, secrets)
        } catch (e: IOException) {
            unscannedFailure(dir, e)
        } catch (e: UncheckedIOException) {
            unscannedFailure(dir, e)
        } ?: return failure
        failure?.let(leak::addSuppressed)
        return leak
    }

    // nothing unscanned may ship, so delete what can be deleted; an I/O message names paths, not contents
    @OptIn(ExperimentalPathApi::class)
    private fun unscannedFailure(dir: Path, cause: Exception): AssertionError {
        val deleted = runCatching { dir.deleteRecursively() }.isSuccess
        val what = if (deleted) "deleted them" else "could not delete all of them"
        val message = "could not scan the test artifacts for secrets, so $what: ${cause.javaClass.simpleName}"
        val error = AssertionError(message, cause)
        if (!deleted) markIncomplete(dir, error)
        return error
    }

    // the CI epilogue uploads even after a failed test, so this is what keeps undeleted files from shipping
    private fun markIncomplete(dir: Path, error: AssertionError) {
        runCatching { dir.resolve(INCOMPLETE_MARKER).createFile() }.exceptionOrNull()?.let(error::addSuppressed)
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
