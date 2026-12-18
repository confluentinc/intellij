package io.confluent.intellijplugin.e2e.harness

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo
import kotlin.streams.asSequence

/** Finds files under a directory that contain a secret value, so a leak fails the test instead of shipping. */
object SecretScan {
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
                .filter { it.isRegularFile() && containsAny(it, needles) }
                .map { it.relativeTo(dir) }
                .sorted()
                .toList()
        }
    }

    /** Deletes the files under [dir] that contain a secret and returns a failure naming them, or null. */
    fun leakFailure(dir: Path, secrets: Collection<String>): AssertionError? {
        val leaked = filesContaining(dir, secrets).ifEmpty { return null }
        leaked.forEach { dir.resolve(it).deleteIfExists() }
        return AssertionError("secret value found in test artifacts, files deleted: ${leaked.joinToString()}")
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
