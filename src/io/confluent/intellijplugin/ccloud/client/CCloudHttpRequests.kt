package io.confluent.intellijplugin.ccloud.client

import com.intellij.util.io.HttpRequests
import com.intellij.util.io.RequestBuilder
import io.confluent.intellijplugin.telemetry.TelemetryUtils

/**
 * Entry point for every HTTP call to Confluent Cloud. Builders come with [userAgent] set, so the
 * API gateway attributes the request to this plugin (as it does `Confluent-for-VSCode/...` for the
 * VS Code extension). Use these instead of [HttpRequests] directly.
 */
object CCloudHttpRequests {
    /** Format: `confluent-for-intellij/v<version> (https://confluent.io; support@confluent.io)` */
    fun userAgent(): String =
        "confluent-for-intellij/v${TelemetryUtils.getPluginVersion()} (https://confluent.io; support@confluent.io)"

    fun request(url: String): RequestBuilder = HttpRequests.request(url).userAgent(userAgent())

    fun post(url: String, contentType: String): RequestBuilder =
        HttpRequests.post(url, contentType).userAgent(userAgent())
}
