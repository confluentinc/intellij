package io.confluent.intellijplugin.data

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import io.confluent.intellijplugin.ccloud.cache.DataPlaneCache
import io.confluent.intellijplugin.ccloud.fetcher.DataPlaneFetcherImpl
import io.confluent.intellijplugin.ccloud.model.Cluster
import io.confluent.intellijplugin.ccloud.model.response.SchemaVersionResponse
import io.confluent.intellijplugin.registry.KafkaRegistryFormat
import io.confluent.intellijplugin.registry.SchemaVersionInfo
import io.confluent.intellijplugin.testutil.fixture
import io.confluent.kafka.schemaregistry.client.rest.entities.SchemaReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

@TestApplication
class CCloudParseSchemaForDisplayTest {

    @Test
    fun `should parse schema with references when called from EDT without blocking it`(
        @TestDisposable disposable: Disposable
    ) = runBlocking<Unit> {
        // Makes runBlockingCancellable on the EDT log an error (which fails the test), as it does in the IDE.
        Registry.get("ide.run.blocking.cancellable.assert.in.tests").setValue(true, disposable)

        val fetcher = mock<DataPlaneFetcherImpl> {
            onBlocking { getSchemaVersionInfo("Address", 1L) } doReturn SchemaVersionResponse(
                subject = "Address",
                version = 1,
                id = 1,
                schema = fixture("schemas", "address-avro.json").trim(),
                schemaType = "AVRO"
            )
        }
        val dataPlaneCache = mock<DataPlaneCache> { on { getFetcher() } doReturn fetcher }
        val cluster = Cluster("lkc-1", "test", "aws", "us-west-2", "https://pkc-1.confluent.cloud:443")
        val orgManager = mock<CCloudOrgManager> {
            on { settings } doReturn mock()
            on { getDataPlaneCache(cluster) } doReturn dataPlaneCache
        }
        val dataManager = CCloudClusterDataManager(null, orgManager, cluster)
            .also { Disposer.register(disposable, it) }
        val versionInfo = SchemaVersionInfo(
            schemaName = "User",
            version = 1,
            type = KafkaRegistryFormat.AVRO,
            schema = fixture("schemas", "user-avro-with-ref.json").trim(),
            references = listOf(SchemaReference("com.example.Address", "Address", 1))
        )

        val result = withContext(Dispatchers.EDT) { dataManager.parseSchemaForDisplay(versionInfo) }

        assertEquals("com.example.User", result.getOrThrow().name())
    }
}
