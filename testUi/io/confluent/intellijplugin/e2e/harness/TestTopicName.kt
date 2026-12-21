package io.confluent.intellijplugin.e2e.harness

import java.time.Instant
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.toJavaDuration

/** Names for the topics the UI tests create; each embeds its creation time so a later run can sweep it. */
object TestTopicName {
    const val PREFIX = "e2e-intellij-"

    private val NAME = Regex("^${Regex.escape(PREFIX)}(\\d+)-[0-9a-f]{8}$")

    fun newName(now: Instant, random: Random): String =
        "$PREFIX${now.epochSecond}-${random.nextInt().toUInt().toString(16).padStart(8, '0')}"

    /** The creation time [name] embeds, or null when [name] isn't one of these test topics. */
    fun createdAt(name: String): Instant? =
        NAME.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()?.let(Instant::ofEpochSecond)

    fun isStale(name: String, now: Instant, maxAge: Duration = 24.hours): Boolean {
        val createdAt = createdAt(name) ?: return false
        return createdAt.isBefore(now - maxAge.toJavaDuration())
    }
}
