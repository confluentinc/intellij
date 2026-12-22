package io.confluent.intellijplugin.e2e.harness

import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.ci.NoCIServer
import com.intellij.ide.starter.di.di
import com.intellij.tools.ide.util.common.logError
import org.kodein.di.DI
import org.kodein.di.bindSingleton
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration

// don't override isBuildRunningOnCI: Starter then logs the IDE's full environment, CCloud test secrets included

/**
 * Starter's CI hook. Copies the artifacts Starter publishes (logs, screenshots, UI hierarchy) into the
 * current test's reports dir, and records IDE errors thrown from plugin code.
 */
object E2eCiServer : CIServer by NoCIServer {
    @Volatile
    private var publisher: ((Path, String) -> String?)? = null
    private val pluginFailures = CopyOnWriteArrayList<String>()
    // held for a whole copy, so finish(), and the secret scan after it, wait for a copy in progress
    private val publishing = ReentrantLock()

    /** Makes Starter report to this server instead of its default, which only logs. */
    fun install() {
        di = DI {
            extend(di)
            bindSingleton<CIServer>(overrides = true) { E2eCiServer }
        }
    }

    fun start(collector: ArtifactCollector) = start(collector::publish)

    /** Starts a test whose artifacts go to [publish], which returns what it couldn't copy, or null. */
    internal fun start(publish: (Path, String) -> String?) {
        check(publisher == null) { "the previous e2e test did not finish" }
        pluginFailures.clear()
        publisher = publish
    }

    /** How a test ended: the plugin failures the IDE reported, and whether an artifact copy outlasted the wait. */
    class Finished(val pluginFailures: List<String>, val copyStillRunning: Boolean)

    /** Ends the current test, waiting up to [copyWait] for an artifact copy in progress. */
    fun finish(copyWait: Duration = E2eConfig.timeout(E2eConfig.ARTIFACT_COPY_TIMEOUT)): Finished {
        // first, so no copy starts from here on; one already running keeps the publisher it read
        publisher = null
        val locked = try {
            publishing.tryLock(copyWait.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (locked) publishing.unlock() else logError("[e2e] an artifact copy was still running after $copyWait")
        return Finished(pluginFailures.toList(), copyStillRunning = !locked)
    }

    // artifactPath is Starter's per-test folder; the collector's dir is already per test, so it's dropped
    override fun publishArtifact(source: Path, artifactPath: String, artifactName: String) {
        val late = "[e2e] artifact published after the test ended, not copied: $source"
        // read before waiting for the lock, so a copy queued behind a slow one can't land in the next test's dir
        val current = publisher ?: return logError(late)
        val problem = publishing.withLock {
            if (publisher !== current) return logError(late)
            current(source, artifactName)
        }
        problem?.let { logError("[e2e] $it") }
    }

    // Starter passes the IDE's error message as testName and its stack trace as details
    override fun reportTestFailure(testName: String, message: String, details: String, linkToLogs: String?) {
        val report = "$testName\n$details"
        when {
            publisher == null -> logError("[e2e] IDE error reported after the test ended:\n$report")
            PluginExceptionFilter.isPluginFailure(details) -> pluginFailures += report
            else -> logError("[e2e] IDE error, not failing the test:\n${report.lines().take(6).joinToString("\n")}")
        }
    }
}
