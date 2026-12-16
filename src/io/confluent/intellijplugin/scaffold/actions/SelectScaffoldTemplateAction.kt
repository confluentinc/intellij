package io.confluent.intellijplugin.scaffold.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.progress.currentThreadCoroutineScope
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.PlatformProjectOpenProcessor
import com.intellij.platform.ide.progress.withBackgroundProgress
import io.confluent.intellijplugin.core.monitoring.toolwindow.MainTreeController.Companion.dataManager
import io.confluent.intellijplugin.core.monitoring.toolwindow.MainTreeController.Companion.rfsPath
import io.confluent.intellijplugin.core.rfs.driver.RfsPath
import io.confluent.intellijplugin.data.CCloudClusterDataManager
import io.confluent.intellijplugin.scaffold.client.ScaffoldHttpClient
import io.confluent.intellijplugin.scaffold.model.ScaffoldV1TemplateListDataInner
import io.confluent.intellijplugin.scaffold.ui.ScaffoldTemplateOptionsDialog
import io.confluent.intellijplugin.scaffold.ui.ScaffoldTemplateSelectionDialog
import io.confluent.intellijplugin.scaffold.util.IdeLanguageMapper
import io.confluent.intellijplugin.util.KafkaMessagesBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.zip.ZipInputStream

class SelectScaffoldTemplateAction(
    private val clientFactory: () -> ScaffoldHttpClient = { ScaffoldHttpClient() },
    private val dialogFactory: (Project, List<ScaffoldV1TemplateListDataInner>) -> ScaffoldTemplateSelectionDialog =
        ::ScaffoldTemplateSelectionDialog,
    private val optionsDialogFactory: (Project, ScaffoldV1TemplateListDataInner, Map<String, String>) -> ScaffoldTemplateOptionsDialog =
        { project, template, prefills -> ScaffoldTemplateOptionsDialog(project, template, prefills) },
    private val templateSorter: (List<ScaffoldV1TemplateListDataInner>) -> List<ScaffoldV1TemplateListDataInner> =
        { templates -> IdeLanguageMapper.sortByPreferredLanguage(templates) },
    private val fileChooser: (Project) -> VirtualFile? = { project ->
        FileChooser.chooseFile(
            FileChooserDescriptorFactory.createSingleFolderDescriptor()
                .withTitle(KafkaMessagesBundle.message("scaffold.action.choose.location.title")),
            project,
            null
        )
    },
    private val projectOpener: suspend (Path) -> Unit = { path ->
        // Don't use the inline `OpenProjectTask { }` builder: it inlines a constructor and a
        // `runConfigurators` setter whose signatures changed in 2026.3, so it crashes there.
        // These options (runConfigurators, isNewProject, useDefaultProjectAsTemplate) are what
        // File > Open uses for a new directory, and the call keeps the same signature on 261 and 263.
        val options = PlatformProjectOpenProcessor.createOptionsToOpenDotIdeaOrCreateNewIfNotExists(path, null)
            .withForceOpenInNewFrame(true)
        ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)
    }
) : DumbAwareAction() {

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.rfsPath?.isUnderTopicFolder() == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val topicName = e.rfsPath?.takeIf { it.isUnderTopicFolder() }?.name
        val clusterDataManager = e.dataManager as? CCloudClusterDataManager
        val bootstrapServer = clusterDataManager?.bootstrapServer
        val schemaRegistryUrl = clusterDataManager?.schemaRegistryUrl

        currentThreadCoroutineScope().launch {
            fetchAndShowTemplates(
                project,
                topicPrefills(topicName) +
                    bootstrapPrefills(bootstrapServer) +
                    schemaRegistryPrefills(schemaRegistryUrl)
            )
        }
    }

    internal suspend fun fetchTemplates(): List<ScaffoldV1TemplateListDataInner> {
        val client = clientFactory()
        return client.fetchTemplates().data.toList()
    }

    internal fun isClientTemplate(template: ScaffoldV1TemplateListDataInner): Boolean =
        template.spec.name?.contains("client", ignoreCase = true) == true

    internal suspend fun fetchAndShowTemplates(project: Project, prefills: Map<String, String> = emptyMap()) {
        try {
            val sortedTemplates = withBackgroundProgress(
                project,
                KafkaMessagesBundle.message("scaffold.action.fetch.templates.progress"),
                cancellable = true
            ) {
                templateSorter(fetchTemplates().filter { isClientTemplate(it) })
            }

            val userInput = withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
                if (project.isDisposed) return@withContext null

                val dialog = dialogFactory(project, sortedTemplates)
                if (!dialog.showAndGet()) return@withContext null

                val selected = dialog.selectedTemplate ?: return@withContext null
                thisLogger().debug("Selected template: ${selected.spec.displayName ?: selected.spec.name}")

                val options = if (!selected.spec.options.isNullOrEmpty()) {
                    val optionsDialog = optionsDialogFactory(project, selected, prefills)
                    if (!optionsDialog.showAndGet()) return@withContext null
                    optionsDialog.optionValues
                } else {
                    emptyMap()
                }

                val chosenDir = fileChooser(project) ?: return@withContext null
                val templateName = selected.spec.name ?: return@withContext null

                Triple(templateName, options, Path.of(chosenDir.path))
            } ?: return

            val (templateName, options, targetDir) = userInput

            val hash = UUID.randomUUID().toString().substring(0, 8)
            val projectDir = targetDir.resolve("${templateName}-${hash}")

            val zipBytes = withBackgroundProgress(
                project,
                KafkaMessagesBundle.message("scaffold.action.apply.template.progress"),
                cancellable = true
            ) {
                clientFactory().applyTemplate(templateName, options = options)
            }

            withContext(Dispatchers.IO) {
                Files.createDirectories(projectDir)
                try {
                    extractZip(zipBytes, projectDir)
                } catch (ex: Exception) {
                    projectDir.toFile().deleteRecursively()
                    throw ex
                }
            }

            VfsUtil.markDirtyAndRefresh(true, true, true, projectDir.toFile())

            try {
                projectOpener(projectDir)
            } catch (ex: Exception) {
                thisLogger().warn("Failed to open project", ex)
                withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
                    if (project.isDisposed) return@withContext
                    Messages.showErrorDialog(
                        project,
                        KafkaMessagesBundle.message("scaffold.action.open.project.error", ex.message ?: ""),
                        KafkaMessagesBundle.message("scaffold.action.error.title")
                    )
                }
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            thisLogger().warn("Failed to fetch templates", ex)
            withContext(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
                if (project.isDisposed) return@withContext
                Messages.showErrorDialog(
                    project,
                    KafkaMessagesBundle.message(
                        "scaffold.action.error.message",
                        ex.message ?: KafkaMessagesBundle.message("error.report.unknown.error")
                    ),
                    KafkaMessagesBundle.message("scaffold.action.error.title")
                )
            }
        }
    }

    internal fun extractZip(zipBytes: ByteArray, targetDir: Path) {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryPath = targetDir.resolve(entry.name).normalize()
                require(entryPath.startsWith(targetDir)) {
                    "ZIP entry path traversal detected: ${entry.name}"
                }
                if (entry.isDirectory) {
                    Files.createDirectories(entryPath)
                } else {
                    Files.createDirectories(entryPath.parent)
                    Files.newOutputStream(entryPath).use { out ->
                        zis.copyTo(out)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    internal fun topicPrefills(topicName: String?): Map<String, String> {
        if (topicName.isNullOrBlank()) return emptyMap()
        return TOPIC_OPTION_KEYS.associateWith { topicName }
    }

    internal fun bootstrapPrefills(bootstrapServer: String?): Map<String, String> {
        if (bootstrapServer.isNullOrBlank()) return emptyMap()
        return BOOTSTRAP_OPTION_KEYS.associateWith { bootstrapServer }
    }

    internal fun schemaRegistryPrefills(schemaRegistryUrl: String?): Map<String, String> {
        if (schemaRegistryUrl.isNullOrBlank()) return emptyMap()
        return SCHEMA_REGISTRY_OPTION_KEYS.associateWith { schemaRegistryUrl }
    }

    private fun RfsPath.isUnderTopicFolder(): Boolean {
        val parentPath = this.parent ?: return false
        return parentPath.name == "Topics" ||
            (parentPath.elements.size == 1 && parentPath.name.startsWith("lkc-") && parentPath.isDirectory)
    }

    companion object {
        internal val TOPIC_OPTION_KEYS = listOf("cc_topic")

        internal val BOOTSTRAP_OPTION_KEYS = listOf("cc_bootstrap_server")

        internal val SCHEMA_REGISTRY_OPTION_KEYS = listOf("cc_schema_registry_url")
    }
}
