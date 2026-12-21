package io.confluent.intellijplugin.e2e.harness

import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.ci.NoCIServer
import com.intellij.ide.starter.di.di
import com.intellij.tools.ide.util.common.logError
import org.kodein.di.DI
import org.kodein.di.bindSingleton
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

// don't override isBuildRunningOnCI: Starter then logs the IDE's full environment, CCloud test secrets included

/**
 * Starter's CI hook. Copies the artifacts Starter publishes (logs, screenshots, UI hierarchy) into the
 * current test's reports dir, and records IDE errors thrown from plugin code.
 */
object E2eCiServer : CIServer by NoCIServer {
    @Volatile
    private var collector: ArtifactCollector? = null
    private val pluginFailures = CopyOnWriteArrayList<String>()

    /** Makes Starter report to this server instead of its default, which only logs. */
    fun install() {
        di = DI {
            extend(di)
            bindSingleton<CIServer>(overrides = true) { E2eCiServer }
        }
    }

    fun start(collector: ArtifactCollector) {
        check(this.collector == null) { "the previous e2e test did not finish" }
        pluginFailures.clear()
        this.collector = collector
    }

    /** Ends the current test and returns the plugin failures the IDE reported during it. */
    fun finish(): List<String> {
        collector = null
        return pluginFailures.toList()
    }

    // artifactPath is Starter's per-test folder; the collector's dir is already per test, so it's dropped
    override fun publishArtifact(source: Path, artifactPath: String, artifactName: String) {
        val current = collector ?: return logError("[e2e] artifact published after the test ended, not copied: $source")
        current.publish(source, artifactName)?.let { logError("[e2e] $it") }
    }

    // Starter passes the IDE's error message as testName and its stack trace as details
    override fun reportTestFailure(testName: String, message: String, details: String, linkToLogs: String?) {
        val report = "$testName\n$details"
        when {
            collector == null -> logError("[e2e] IDE error reported after the test ended:\n$report")
            PluginExceptionFilter.isPluginFailure(details) -> pluginFailures += report
            else -> logError("[e2e] IDE error, not failing the test:\n${report.lines().take(6).joinToString("\n")}")
        }
    }
}
