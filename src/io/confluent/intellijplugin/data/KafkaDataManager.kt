package io.confluent.intellijplugin.data

import com.intellij.CommonBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import io.confluent.intellijplugin.client.BdtKafkaMapper
import io.confluent.intellijplugin.client.KafkaClient
import io.confluent.intellijplugin.common.models.RegistrySchemaInEditor
import io.confluent.intellijplugin.core.connection.updater.IntervalUpdateSettings
import io.confluent.intellijplugin.core.monitoring.data.storage.RootDataModelStorage
import io.confluent.intellijplugin.core.monitoring.rfs.MonitoringDriver
import io.confluent.intellijplugin.core.rfs.driver.RfsPath
import io.confluent.intellijplugin.core.rfs.driver.SafeExecutor
import io.confluent.intellijplugin.core.rfs.driver.manager.DriverManager
import io.confluent.intellijplugin.core.rfs.util.RfsNotificationUtils
import io.confluent.intellijplugin.core.util.runAsync
import io.confluent.intellijplugin.core.util.runAsyncSuspend
import io.confluent.intellijplugin.model.*
import io.confluent.intellijplugin.registry.KafkaRegistryFormat
import io.confluent.intellijplugin.registry.KafkaRegistryUtil
import io.confluent.intellijplugin.registry.KafkaRegistryUtil.asSchemaWritePromise
import io.confluent.intellijplugin.registry.SchemaVersionInfo
import io.confluent.intellijplugin.registry.common.KafkaSchemaInfo
import io.confluent.intellijplugin.rfs.KafkaConnectionData
import io.confluent.intellijplugin.rfs.KafkaDriver
import io.confluent.intellijplugin.toolwindow.config.KafkaToolWindowSettings
import io.confluent.intellijplugin.util.KafkaMessagesBundle
import io.confluent.kafka.schemaregistry.ParsedSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.TopicPartition
import org.jetbrains.concurrency.Promise
import org.jetbrains.concurrency.await
import software.amazon.awssdk.services.glue.model.Compatibility
import java.util.concurrent.ConcurrentSkipListMap

/**
 * Data manager for Kafka connections using AdminClient protocol.
 * Handles topics, consumer groups, and schema registry operations.
 */
class KafkaDataManager(
    project: Project?,
    override val connectionData: KafkaConnectionData,
    settings: IntervalUpdateSettings,
    driverProvider: () -> MonitoringDriver
) : BaseClusterDataManager(project, settings, driverProvider) {
    override val registryType = connectionData.registryType
    override val connectionId = connectionData.innerId
    override val client = KafkaClient(project, connectionData, false).also { Disposer.register(this, it) }

    // Consumer panel feature overrides

    override fun supportsConsumerGroups(): Boolean = true

    /**
     * Get the RFS path for a schema subject in Kafka format: ["Schema Registry", schemaName]
     */
    override fun getSchemaPath(schemaName: String): RfsPath {
        return KafkaDriver.schemasPath.child(schemaName, false)
    }

    private val schemaTypeCache = ConcurrentSkipListMap<String, KafkaRegistryFormat>()

    init {
        init()
        RootDataModelStorage(
            updater, listOfNotNull(
                topicModel,
                schemaRegistryModel,
                consumerGroupsModel
            )
        ).also { Disposer.register(this, it) }
    }

    override suspend fun loadTopics(): List<TopicPresentable> = withContext(Dispatchers.IO) {
        try {
            val toolWindowSettings = KafkaToolWindowSettings.getInstance()
            client.getTopics(toolWindowSettings.showInternalTopics)
        } catch (t: Throwable) {
            thisLogger().warn("Failed to load topics", t)
            emptyList()
        }
    }

    override suspend fun loadDetailedTopicsInfo(
        topics: List<TopicPresentable>
    ): Pair<List<TopicPresentable>, Throwable?> = withContext(Dispatchers.IO) {
        try {
            val detailedTopics = client.getDetailedTopicsInfo(topics.map { it.name })
            detailedTopics to null
        } catch (t: Throwable) {
            topics.map { BdtKafkaMapper.mockInternalTopic(it.name) } to t
        }
    }

    override suspend fun getTopicConfig(
        topicName: String,
        showFullConfig: Boolean
    ): List<TopicConfig> = withContext(Dispatchers.IO) {
        val configs = client.getTopicConfig(topicName)
        if (showFullConfig) configs else configs.filter { it.value != it.defaultValue }
    }

    override suspend fun loadConsumerGroups(): List<ConsumerGroupPresentable> = withContext(Dispatchers.IO) {
        try {
            client.getConsumerGroups()
        } catch (t: Throwable) {
            thisLogger().warn("Failed to load consumer groups", t)
            emptyList()
        }
    }

    override suspend fun listConsumerGroupOffsets(consumerGroup: String): List<ConsumerGroupOffsetInfo> {
        val listConsumerGroupOffsets = client.listConsumerGroupOffsets(consumerGroup)
        val cachedOffsets = topicModel.data
            ?.flatMap { it.partitionList }
            ?.mapNotNull { partition ->
                partition.endOffset?.let { offset ->
                    TopicPartition(partition.topic, partition.partitionId) to offset
                }
            }
            ?.toMap()
            ?: emptyMap()
        val notLoadedOffsets = listConsumerGroupOffsets.keys - cachedOffsets.keys
        val loaded = client.loadLatestOffsets(notLoadedOffsets)
        val allOffsets = cachedOffsets + loaded
        return listConsumerGroupOffsets.map {
            val topic = it.key.topic()
            val partition = it.key.partition()
            val offset = it.value.offset()
            val topicEndOffset = allOffsets[it.key]?.minus(offset)
            ConsumerGroupOffsetInfo(
                topic = topic,
                partition = partition,
                offset = offset,
                lag = topicEndOffset
            )
        }.distinct()
    }

    override suspend fun listSchemasNames(limit: Int?, filter: String?): Pair<List<KafkaSchemaInfo>, Boolean> {
        return client.confluentRegistryClient?.listSchemas(limit, filter, false, connectionId)
            ?: client.glueRegistryClient?.listSchemas(limit, filter, connectionId)
            ?: (emptyList<KafkaSchemaInfo>() to false)
    }

    override suspend fun updateSchemaList(
        schemas: List<KafkaSchemaInfo>
    ): Pair<List<KafkaSchemaInfo>, Throwable?> = withContext(Dispatchers.IO) {
        try {
            schemaTypeCache.clear()
            val loadedInfo = schemas.map {
                runAsyncSuspend {
                    try {
                        loadSchema(it.name)
                    } catch (t: Throwable) {
                        thisLogger().warn(t)
                        it
                    }
                }
            }.map { it.await() }
            loadedInfo to null
        } catch (t: Throwable) {
            schemas.map { it.copy(type = null, version = null) } to t
        }
    }

    override suspend fun listSchemaVersions(schemaName: String): List<Long> {
        return client.confluentRegistryClient?.listSchemaVersions(schemaName)
            ?: client.glueRegistryClient?.listSchemaVersions(schemaName)
            ?: emptyList()
    }

    @RequiresBackgroundThread
    override fun loadTopicNames() = try {
        client.getTopics(false)
    } catch (t: Throwable) {
        thisLogger().warn(t)
        emptyList()
    }

    fun getCachedTopicByName(name: String) = getTopics().firstOrNull { it.name == name }

    override suspend fun loadConsumerGroupOffset(name: String): List<ConsumerGroupOffsetInfo> {
        return listConsumerGroupOffsets(name)
    }

    @RequiresBackgroundThread
    override suspend fun loadTopicInfo(name: String) = client.getDetailedTopicsInfo(listOf(name)).first()

    @RequiresBackgroundThread
    override fun getSchemasForEditor() = try {
        val (schemas, _) = client.confluentRegistryClient?.listSchemas(null, null, false, connectionId)
            ?: client.glueRegistryClient?.listSchemas(null, null, connectionId)
            ?: (emptyList<KafkaSchemaInfo>() to false)
        schemas.map {
            val schemaFormat = it.type
                ?: runBlockingMaybeCancellable { getCachedOrLoadSchemaType(it.name) }
                ?: KafkaRegistryFormat.UNKNOWN
            RegistrySchemaInEditor(
                schemaName = it.name,
                schemaFormat = schemaFormat
            )
        }.sorted()
    } catch (e: ProcessCanceledException) {
        throw e  // Re-throw cancellation to preserve IDE cancellation semantics
    } catch (e: CancellationException) {
        throw e  // Re-throw coroutine cancellation
    } catch (e: Exception) {
        thisLogger().warn(e)
        emptyList()
    }

    override fun getSchemaVersionInfo(schemaName: String, version: Long): Promise<SchemaVersionInfo> = runAsync {
        client.glueRegistryClient?.getSchemaVersionInfo(schemaName, version)
            ?: client.confluentRegistryClient?.getSchemaVersionInfo(schemaName, version)
            ?: error(KafkaMessagesBundle.message("error.schema.registry.provider.not.selected"))
    }

    // IO: the registry client's schema provider resolves references over HTTP while parsing.
    override suspend fun parseSchemaForDisplay(versionInfo: SchemaVersionInfo): Result<ParsedSchema> =
        withContext(Dispatchers.IO) {
            // For Confluent registry, pass the client; for Glue, pass null (uses default providers)
            KafkaRegistryUtil.parseSchema(
                versionInfo.type,
                versionInfo.schema,
                client = client.confluentRegistryClient,
                versionInfo.references
            )
        }

    override fun deleteRegistrySchemaVersion(versionInfo: SchemaVersionInfo) {
        driver.coroutineScope.launch {
            try {
                client.confluentRegistryClient?.deleteSchemaVersion(versionInfo)
                    ?: client.glueRegistryClient?.deleteSchemaVersion(versionInfo)
                updater.invokeRefreshModel(schemaVersionModels[versionInfo.schemaName])
                schemaRegistryModel?.let { updater.invokeRefreshModel(it) }
            } catch (t: Throwable) {
                RfsNotificationUtils.showExceptionMessage(project, t)
            }
        }
    }

    override fun updateSchema(versionInfo: SchemaVersionInfo, newSchema: String): Promise<Unit> {
        val timeout = KafkaRegistryUtil.CALL_TIMEOUT
        return SafeExecutor.instance.asyncSuspend(taskName = null, timeout = timeout) {
            runInterruptible(Dispatchers.IO) {
                client.confluentRegistryClient?.updateSchema(versionInfo, newSchema)
                    ?: client.glueRegistryClient?.updateSchema(versionInfo, newSchema)
                    ?: error(KafkaMessagesBundle.message("error.schema.registry.not.configured"))
                schemaRegistryModel?.let { updater.invokeRefreshModel(it) }
            }
            updater.invokeRefreshModel(schemaVersionModels[versionInfo.schemaName])
        }.deferred.asSchemaWritePromise(timeout) {
            updater.invokeRefreshModel(schemaVersionModels[versionInfo.schemaName])
        }
    }

    fun deleteSchema(schemaName: String) {
        driver.coroutineScope.launch {
            try {
                val registryInfo = getCachedSchema(schemaName) ?: return@launch
                val confirmed = if (registryInfo.isSoftDeleted) {
                    withContext(Dispatchers.EDT) {
                        Messages.showOkCancelDialog(
                            project,
                            KafkaMessagesBundle.message("action.remove.schema.confirm.dialog.msg.permanent", registryInfo.name),
                            KafkaMessagesBundle.message("action.remove.schema.confirm.dialog.title"),
                            Messages.getOkButton(),
                            Messages.getCancelButton(),
                            Messages.getQuestionIcon()
                        ) == Messages.OK
                    }
                } else {
                    withContext(Dispatchers.EDT) {
                        Messages.showOkCancelDialog(
                            project,
                            KafkaMessagesBundle.message("action.remove.schema.confirm.dialog.msg.soft", registryInfo.name),
                            KafkaMessagesBundle.message("action.remove.schema.confirm.dialog.title"),
                            Messages.getOkButton(),
                            Messages.getCancelButton(),
                            Messages.getQuestionIcon()
                        ) == Messages.OK
                    }
                }
                if (!confirmed) return@launch
                deleteSchemaWithoutConfirmation(registryInfo.name, permanent = registryInfo.isSoftDeleted)
            } catch (t: Throwable) {
                RfsNotificationUtils.showExceptionMessage(project, t)
            }
        }
    }

    private suspend fun deleteSchemaWithoutConfirmation(schemaName: String, permanent: Boolean) =
        withContext(Dispatchers.IO) {
            client.confluentRegistryClient?.deleteSchema(schemaName, permanent)
                ?: client.glueRegistryClient?.deleteSchema(schemaName)
            schemaTypeCache.remove(schemaName)
            updater.invokeRefreshModel(schemaVersionModels[schemaName])
            schemaRegistryModel?.let { updater.invokeRefreshModel(it) }
        }

    fun createSchema(schemaName: String, parsedSchema: ParsedSchema) = runAsync {
        client.confluentRegistryClient?.createSchema(schemaName, parsedSchema)
            ?: client.glueRegistryClient?.createSchema(
                schemaName,
                parsedSchema.schemaType(),
                parsedSchema.canonicalString(),
                Compatibility.BACKWARD,
                "",
                emptyMap()
            )
        schemaTypeCache[schemaName] = KafkaRegistryFormat.parse(parsedSchema.schemaType())
        schemaRegistryModel?.let { updater.invokeRefreshModel(it) }
        updater.invokeRefreshModel(schemaVersionModels[schemaName])
    }

    override suspend fun getCachedOrLoadSchema(name: String): KafkaSchemaInfo =
        getCachedSchema(name)?.takeIf { !it.isSoftDeleted } ?: loadSchema(name)

    private suspend fun getCachedOrLoadSchemaType(name: String): KafkaRegistryFormat? =
        schemaTypeCache[name] ?: getCachedOrLoadSchema(name).type?.also {
            schemaTypeCache[name] = it
        }

    private suspend fun loadSchema(schemaName: String): KafkaSchemaInfo = withContext(Dispatchers.IO) {
        client.confluentRegistryClient?.loadSchemaInfo(schemaName)
            ?: client.glueRegistryClient?.loadSchemaInfo(schemaName)
            ?: error(KafkaMessagesBundle.message("error.schema.registry.not.configured"))
    }

    override suspend fun getLatestVersionInfo(schemaName: String): SchemaVersionInfo? = withContext(Dispatchers.IO) {
        client.confluentRegistryClient?.getLatestVersionInfo(schemaName)
            ?: client.glueRegistryClient?.getLatestVersionInfo(schemaName)
    }

    fun clearTopicWithConfirmation(topicName: String) {
        driver.coroutineScope.launch {
            try {
                val topic = getCachedTopicInfo(topicName) ?: return@launch
                val msg = KafkaMessagesBundle.message("action.clear.topic.single.message", topic.name)
                val res = withContext(Dispatchers.EDT) {
                    Messages.showOkCancelDialog(
                        project,
                        msg,
                        KafkaMessagesBundle.message("action.kafka.ClearTopicAction.text"),
                        CommonBundle.getOkButtonText(),
                        CommonBundle.getCancelButtonText(),
                        Messages.getQuestionIcon()
                    )
                }
                if (res != Messages.OK) return@launch
                clearPartitionsInternal(topic.partitionList)
            } catch (t: Throwable) {
                RfsNotificationUtils.showExceptionMessage(project, t)
            }
        }
    }

    private fun getCachedTopicInfo(topicName: String) =
        topicModel.data?.firstOrNull { it.name == topicName }

    override fun clearPartitions(partitions: List<BdtTopicPartition>) {
        if (partitions.isEmpty()) return

        driver.coroutineScope.launch {
            try {
                val msg = if (partitions.size == 1)
                    KafkaMessagesBundle.message(
                        "action.clear.partition.single.message",
                        partitions.first().let { "${it.topic}-${it.partitionId}" })
                else
                    KafkaMessagesBundle.message("action.clear.partition.multi.message", partitions.size)

                val res = withContext(Dispatchers.EDT) {
                    Messages.showOkCancelDialog(
                        project,
                        msg,
                        KafkaMessagesBundle.message("action.clear.partition.title"),
                        CommonBundle.getOkButtonText(),
                        CommonBundle.getCancelButtonText(),
                        Messages.getQuestionIcon()
                    )
                }
                if (res != Messages.OK) return@launch
                clearPartitionsInternal(partitions)
            } catch (t: Throwable) {
                RfsNotificationUtils.showExceptionMessage(project, t)
            }
        }
    }

    private fun clearPartitionsInternal(partitions: List<BdtTopicPartition>) {
        runAsyncSuspend {
            try {
                client.clearPartitions(partitions)
            } catch (t: Throwable) {
                RfsNotificationUtils.showExceptionMessage(project, t)
            } finally {
                updater.invokeRefreshModel(topicModel)
            }
        }
    }

    override suspend fun resetOffsets(consumeGroupId: String, offsets: Map<TopicPartition, OffsetAndMetadata>) {
        client.resetOffsets(consumeGroupId, offsets)
        updater.invokeRefreshModel(consumerGroupsModel)
        updater.invokeRefreshModel(consumerGroupsOffsets[consumeGroupId])
    }

    override suspend fun getOffsetsForData(partitions: Set<TopicPartition>, timestamp: Long): Map<TopicPartition, Long> =
        client.getOffsetsForDate(partitions.toList(), timestamp)

    fun deleteConsumerGroup(name: String) {
        driver.coroutineScope.launch {
            try {
                val msg = KafkaMessagesBundle.message("action.delete.consumer.group.single.message", name)
                val res = withContext(Dispatchers.EDT) {
                    Messages.showOkCancelDialog(
                        project,
                        msg,
                        KafkaMessagesBundle.message("action.kafka.DeleteConsumerGroupAction.text"),
                        CommonBundle.getOkButtonText(),
                        CommonBundle.getCancelButtonText(),
                        Messages.getQuestionIcon()
                    )
                }
                if (res != Messages.OK) return@launch

                client.deleteConsumerGroup(name)
                updater.invokeRefreshModel(consumerGroupsModel)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                RfsNotificationUtils.showExceptionMessage(project, t)
            }
        }
    }

    override suspend fun createTopic(
        name: String,
        partitions: Int?,
        replicationFactor: Int?,
        configs: Map<String, String>
    ): Result<Unit> {
        return try {
            withContext(Dispatchers.IO) {
                client.createTopic(name, partitions, replicationFactor)
            }

            val newTopic = withContext(Dispatchers.IO) {
                client.getDetailedTopicsInfo(listOf(name)).firstOrNull()
            }

            if (newTopic != null) {
                withContext(Dispatchers.Default) {
                    val currentTopics = topicModel.data ?: emptyList()
                    val config = KafkaToolWindowSettings.getInstance().getOrCreateConfig(connectionId)
                    val enrichedTopic = newTopic.copy(isFavorite = config.topicsPined.contains(name))

                    val updatedTopics = (currentTopics + enrichedTopic).sortedWith(
                        compareByDescending<TopicPresentable> { it.isFavorite }
                            .thenBy { it.name.lowercase() }
                    )

                    topicModel.setData(updatedTopics)
                }
            } else {
                thisLogger().warn("Created topic '$name' not found, triggering full refresh")
                updater.invokeRefreshModel(topicModel)
            }

            Result.success(Unit)
        } catch (e: Exception) {
            thisLogger().warn("Failed to create topic '$name'", e)
            updater.invokeRefreshModel(topicModel)
            Result.failure(e)
        }
    }

    override suspend fun deleteTopic(topicNames: List<String>): Result<Unit> {
        return try {
            if (topicNames.isEmpty()) return Result.success(Unit)

            withContext(Dispatchers.IO) {
                topicNames.forEach { client.deleteTopic(it) }
            }

            withContext(Dispatchers.Default) {
                val currentTopics = topicModel.data ?: emptyList()
                val updatedTopics = currentTopics.filterNot { it.name in topicNames }
                topicModel.setData(updatedTopics)
            }

            Result.success(Unit)
        } catch (e: Exception) {
            thisLogger().warn("Failed to delete topics: $topicNames", e)
            // On error, do full refresh to ensure consistency
            updater.invokeRefreshModel(topicModel)
            Result.failure(e)
        }
    }

    override suspend fun clearTopic(topicName: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val topic = getCachedTopicInfo(topicName)
                ?: return@withContext Result.failure(IllegalArgumentException("Topic not found: $topicName"))
            clearPartitionsInternal(topic.partitionList)
            Result.success(Unit)
        } catch (e: Exception) {
            thisLogger().warn("Failed to clear topic '$topicName'", e)
            Result.failure(e)
        }
    }

    override fun dispose() {
        schemaTypeCache.clear()
    }

    companion object {
        fun getInstance(connectionId: String, project: Project) =
            (DriverManager.getDriverById(project, connectionId) as? KafkaDriver)?.dataManager

        fun List<KafkaSchemaInfo>.sortedSchemas(connectionId: String): List<KafkaSchemaInfo> {
            val kafkaSettings = KafkaToolWindowSettings.getInstance()
            val config = kafkaSettings.getOrCreateConfig(connectionId)
            val schemas = this.map { schema -> schema.copy(isFavorite = config.schemasPined.contains(schema.name)) }
            val finalSchemas = if (kafkaSettings.showFavoriteSchema) schemas.filter { it.isFavorite } else schemas
            return finalSchemas.sortedWith(compareByDescending<KafkaSchemaInfo> { it.isFavorite }.thenBy { it.name.lowercase() })
        }
    }
}
