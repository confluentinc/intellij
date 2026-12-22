package io.confluent.intellijplugin.e2e.harness

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.getEnabledPluginsIds
import com.intellij.driver.sdk.getPlugin
import com.intellij.driver.sdk.isPluginLoaded
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.project.ReusableLocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import com.intellij.openapi.diagnostic.LogLevel
import com.intellij.tools.ide.util.common.logError
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.TestInfo
import org.opentest4j.TestAbortedException
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.toPath
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Launches IntelliJ IDEA with the plugin zip under test and drives it. */
object ConfluentIde {
    const val PLUGIN_ID = "com.intellij.bigdatatools.kafka"
    private const val ULTIMATE_MODULE = "com.intellij.modules.ultimate"
    private const val IDE_HEAP_MB = 1536
    // a cold CI agent can index for minutes; the default runTimeout leaves block at least 3 minutes after this
    private val INDICATORS_TIMEOUT = 5.minutes

    init {
        E2eCiServer.install()
    }

    /**
     * Runs [block] against a fresh IDE in free mode with the plugin installed, after checking the plugin
     * loaded from the zip. Saves the IDE logs under [E2eConfig.reportsDir], plus an `end-state.png` screenshot
     * when [block] passes (Starter saves its own on failure) and a `recording.mp4` when [E2eVideo] keeps one.
     * Fails the test if the IDE reported an error from plugin code or if a secret loaded through
     * [E2eCredentials] appears in the saved artifacts.
     */
    @OptIn(ExperimentalPathApi::class)
    fun run(
        testInfo: TestInfo,
        runTimeout: Duration = 8.minutes,
        block: Driver.() -> Unit,
    ) {
        E2eConfig.desktopRunProblem()?.let { error(it) }
        // before the IDE download and the pending marker, so a bad setting fails in seconds
        val video = E2eVideo.settings()
        val testName = E2eConfig.testName(testInfo)
        val reportsDir = E2eConfig.reportsDir(testName).also { it.deleteRecursively() }
        // cleared by the secret scan at the end; a run killed before then keeps its artifacts out of CI
        SecretScan.markPending(reportsDir)
        val collector = ArtifactCollector(reportsDir)
        val zip = PluginZip.resolve()
        val expectedVersion = PluginZip.version(zip)

        val context = Starter.newContext(
            testName,
            TestCase(IdeProductProvider.IU, ReusableLocalProjectInfo(fixtureProject())).withVersion(E2eConfig.ideVersion),
        ).applyVMOptionsPatch {
            configureLoggers(LogLevel.DEBUG, "io.confluent.intellijplugin")
            // the smoke test uses under 1 GB; Starter's 2 GB default lets the heap outgrow a 4 GB Docker VM
            withXmx(IDE_HEAP_MB)
            // the IDE inherits the test JVM's environment but never needs the CCloud test secrets
            E2E_SECRET_NAMES.forEach { withEnv(it, "") }
        }
        context.pluginConfigurator.installPluginFromPath(zip)
        ConfigSeed.write(context.paths.configDir)

        E2eCiServer.start(collector)
        var recording: E2eVideo.Recording? = null
        val outcome = runCatching {
            // inside runCatching, so whatever follows a started recording reaches E2eVideo.finish
            recording = E2eVideo.start(reportsDir, video)
            // after newContext, which can spend minutes downloading the IDE
            val budget = E2eConfig.capAtDeadline(E2eConfig.timeout(runTimeout), "the IDE for $testName")
            val ide = context.runIdeWithDriver(runTimeout = budget)
            try {
                ide.useDriverAndCloseIde(closeIdeTimeout = E2eConfig.timeout(E2eConfig.CLOSE_IDE_TIMEOUT)) {
                    waitForIndicators(E2eConfig.timeout(INDICATORS_TIMEOUT))
                    checkPluginUnderTest(expectedVersion)
                    block()
                    saveEndState(collector)
                }
            } finally {
                // the clip ends with the IDE, not after the waits below
                recording?.stop()
                awaitErrorReports(ide)
            }
        }
        // the IDE reports its errors to the CIServer only after it exits
        val finished = E2eCiServer.finish()
        val failure = combineFailures(outcome.exceptionOrNull(), finished.pluginFailures)
        recording?.let { E2eVideo.finish(it, failed = failure != null && failure !is TestAbortedException) }
        // a leaked secret leads, even over a skip, so it can't pass unnoticed
        SecretScan.checkArtifacts(
            reportsDir,
            E2eCredentials.loadedSecrets(),
            failure,
            filesMayChange = finished.copyStillRunning,
        )?.let { throw it }
    }

    // a forced kill after a hung exit skips Starter's own wait for the IDE's error reports and logs
    private fun awaitErrorReports(ide: BackgroundRun) {
        runBlocking { withTimeoutOrNull(E2eConfig.timeout(E2eConfig.ERROR_REPORTS_TIMEOUT)) { ide.startResult.join() } }
            ?: logError("[e2e] the IDE's error reports and logs did not arrive; plugin errors may be missing")
    }

    // an artifact problem must not fail a test that passed
    private fun Driver.saveEndState(collector: ArtifactCollector) {
        val problem = runCatching { takeScreenshot("end-state") }.fold(
            onSuccess = { path ->
                if (path == null) "no end-state screenshot" else collector.publish(Path.of(path), "end-state.png")
            },
            onFailure = { "end-state screenshot failed: $it" },
        )
        problem?.let { logError("[e2e] $it") }
    }

    private fun Driver.checkPluginUnderTest(expectedVersion: String) {
        check(isPluginLoaded(PLUGIN_ID)) { "plugin $PLUGIN_ID is not loaded" }
        val plugin = checkNotNull(getPlugin(PLUGIN_ID)) { "plugin $PLUGIN_ID is loaded but the IDE did not return it" }
        check(!plugin.isBundled()) { "the IDE loaded its bundled $PLUGIN_ID instead of the zip under test" }
        check(plugin.getVersion() == expectedVersion) {
            "loaded $PLUGIN_ID ${plugin.getVersion()}, but the zip under test is $expectedVersion"
        }
        // a trial re-enables Ultimate and reloads the plugin mid-test; ConfigSeed should have prevented it
        check(ULTIMATE_MODULE !in getEnabledPluginsIds()) { "the IDE is not in free mode: $ULTIMATE_MODULE is enabled" }
    }

    /** The project the IDE opens; Starter copies it to a fresh dir for each run. */
    private fun fixtureProject(): Path {
        val fixture = checkNotNull(javaClass.getResource("/projects/empty")) { "fixture project missing" }.toURI().toPath()
        // Starter opens the Welcome screen instead of failing when the project dir is empty
        check(fixture.listDirectoryEntries().isNotEmpty()) { "fixture project $fixture is empty" }
        return fixture
    }
}
