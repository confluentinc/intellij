package io.confluent.intellijplugin.e2e.harness

import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.OnErrorResult
import kotlin.io.path.copyTo
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/** Copies test artifacts into [dir]. Never throws, so a failed copy can't mask the test's own failure. */
class ArtifactCollector(private val dir: Path) {

    /** Copies [source] (a file or directory) to `dir/name`; returns what it couldn't copy, or null. */
    @OptIn(ExperimentalPathApi::class)
    fun publish(source: Path, name: String): String? {
        if (!source.exists()) return "artifact source does not exist: $source"
        val target = dir.resolve(name)
        val problems = mutableListOf<String>()
        try {
            target.parent.createDirectories()
            if (source.isDirectory()) {
                // skip what can't be copied, so one unreadable file doesn't drop the rest of the logs
                source.copyToRecursively(target, followLinks = false, overwrite = true, onError = { from, _, e ->
                    problems += "$from: $e"
                    OnErrorResult.SKIP_SUBTREE
                })
            } else {
                source.copyTo(target, overwrite = true)
            }
        } catch (e: Exception) {
            problems += e.toString()
        }
        return problems.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "failed to copy $source to $target:\n")
    }
}
