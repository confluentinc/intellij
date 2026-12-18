package io.confluent.intellijplugin.ccloud.client

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class CCloudHttpRequestsTest {

    @Test
    fun `userAgent matches expected format`() {
        val userAgent = CCloudHttpRequests.userAgent()

        assertTrue(
            userAgent.matches(Regex("confluent-for-intellij/v.+ \\(https://confluent\\.io; support@confluent\\.io\\)")),
            "User-Agent '$userAgent' does not match expected format"
        )
    }
}
