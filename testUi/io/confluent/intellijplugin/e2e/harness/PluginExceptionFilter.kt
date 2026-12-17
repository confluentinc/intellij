package io.confluent.intellijplugin.e2e.harness

object PluginExceptionFilter {
    private val pluginFrame = Regex("""^\s*at io\.confluent\.intellijplugin\.""", RegexOption.MULTILINE)
    // the IDE's own attribution, present on errors from plugin.xml that have no plugin frame
    private const val PLUGIN_TAG = "[Plugin: ${ConfluentIde.PLUGIN_ID}]"

    /** True if the IDE attributed [stackTrace] to the plugin, or any frame (`Caused by:` included) is in it. */
    fun isPluginFailure(stackTrace: String): Boolean = PLUGIN_TAG in stackTrace || pluginFrame.containsMatchIn(stackTrace)
}
