package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.time.Instant
import kotlin.random.Random
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

class TestTopicNameTest {

    private val created = Instant.ofEpochSecond(1_700_000_000)
    private val name = "e2e-intellij-1700000000-1234abcd"

    @Test
    fun `should embed the creation time and a random suffix in a new name`() {
        val newName = TestTopicName.newName(created, Random(0))

        assertTrue(Regex("^e2e-intellij-1700000000-[0-9a-f]{8}$").matches(newName), newName)
    }

    @Test
    fun `should give different names to topics created in the same second`() {
        val random = Random(0)

        val first = TestTopicName.newName(created, random)
        val second = TestTopicName.newName(created, random)

        assertFalse(first == second, first)
    }

    @Test
    fun `should read the creation time back from a name`() {
        val createdAt = TestTopicName.createdAt(TestTopicName.newName(created, Random(0)))

        assertEquals(created, createdAt)
    }

    @Test
    fun `should not read a creation time from another topic's name`() {
        val others = listOf("other-topic", "e2e-intellij-", "e2e-intellij-abc-1234abcd", "e2e-intellij-1700000000")

        val createdAts = others.associateWith { TestTopicName.createdAt(it) }

        assertAll(createdAts.map { (other, createdAt) -> { assertNull(createdAt, other) } })
    }

    @Test
    fun `should call a topic stale once it is more than a day old`() {
        val now = created + (24.hours + 1.seconds).toJavaDuration()

        assertTrue(TestTopicName.isStale(name, now))
    }

    @Test
    fun `should not call a topic stale at exactly a day old`() {
        val now = created + 24.hours.toJavaDuration()

        assertFalse(TestTopicName.isStale(name, now))
    }

    @Test
    fun `should not call a topic from the future stale`() {
        val now = created - 1.hours.toJavaDuration()

        assertFalse(TestTopicName.isStale(name, now))
    }

    @Test
    fun `should not call another topic stale`() {
        val now = created + 48.hours.toJavaDuration()

        assertFalse(TestTopicName.isStale("orders", now))
    }

    @Test
    fun `should not read a timestamp past Instant's range as a creation time`() {
        val createdAt = TestTopicName.createdAt("e2e-intellij-99999999999999999-deadbeef")

        assertNull(createdAt)
    }
}
