package io.confluent.intellijplugin.e2e.harness

import org.opentest4j.TestAbortedException

/** An error the IDE reported from plugin code while the test ran. */
class PluginFailure(report: String) : AssertionError("the IDE reported an error from plugin code:\n$report")

/**
 * The failure to throw for a test, or null if it passed and the plugin reported no errors. The test's own
 * failure comes first, so a UI failure keeps the plugin errors that likely caused it as suppressed.
 */
fun combineFailures(testError: Throwable?, pluginReports: List<String>): Throwable? {
    val pluginFailures = pluginReports.map(::PluginFailure)
    // JUnit reports an aborted test as skipped, which would hide the plugin errors
    val errors = if (testError is TestAbortedException) pluginFailures + testError
    else listOfNotNull(testError) + pluginFailures
    return errors.firstOrNull()?.also { first -> errors.drop(1).forEach(first::addSuppressed) }
}
