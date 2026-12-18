package io.confluent.intellijplugin.registry.confluent

import com.github.tomakehurst.wiremock.client.WireMock
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import io.confluent.intellijplugin.ccloud.client.CCloudHttpRequests
import io.confluent.intellijplugin.testutil.fixture
import io.confluent.intellijplugin.testutil.wireMockExtension
import io.confluent.kafka.schemaregistry.client.rest.RestService
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@TestApplication
class ConfluentRegistryClientUserAgentTest {

    companion object {
        @JvmField
        @RegisterExtension
        val wireMock = wireMockExtension()
    }

    @Test
    fun `should send the plugin User-Agent on Schema Registry requests`() {
        wireMock.stubFor(
            WireMock.get(WireMock.urlPathEqualTo("/subjects"))
                .willReturn(
                    WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/vnd.schemaregistry.v1+json")
                        .withBody(fixture("registry", "subjects.json"))
                )
        )

        val client = ConfluentRegistryClient(RestService(wireMock.baseUrl()), emptyMap())
        try {
            client.internalClient.allSubjects
        } finally {
            Disposer.dispose(client)
        }

        wireMock.verify(
            WireMock.getRequestedFor(WireMock.urlPathEqualTo("/subjects"))
                .withHeader("User-Agent", WireMock.equalTo(CCloudHttpRequests.userAgent()))
        )
    }
}
