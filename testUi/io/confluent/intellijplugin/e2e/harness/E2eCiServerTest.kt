package io.confluent.intellijplugin.e2e.harness

import com.intellij.ide.starter.ci.CIServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

class E2eCiServerTest {

    private val pluginStack = stack("plugin-caused-by.txt")
    private val ideStack = stack("ide-only.txt")

    @AfterEach
    fun endTest() {
        E2eCiServer.finish(copyWait = 100.milliseconds)
    }

    @Test
    fun `should be the CIServer Starter uses after install`() {
        E2eCiServer.install()

        assertSame(E2eCiServer, CIServer.instance)
    }

    @Test
    fun `should return a plugin error with the IDE's message from finish`(@TempDir dir: Path) {
        E2eCiServer.start(ArtifactCollector(dir))

        E2eCiServer.reportTestFailure("(connection settings not loaded)", "Failure details on CI", pluginStack, null)

        val failures = E2eCiServer.finish().pluginFailures
        assertEquals(1, failures.size)
        assertTrue(failures[0].startsWith("(connection settings not loaded)\n"), failures[0])
        assertTrue("KafkaToolWindowFactory" in failures[0], failures[0])
    }

    @Test
    fun `should not return an IDE error that is not from the plugin`(@TempDir dir: Path) {
        E2eCiServer.start(ArtifactCollector(dir))

        E2eCiServer.reportTestFailure("(Cannot find service)", "Failure details on CI", ideStack, null)

        assertEquals(emptyList<String>(), E2eCiServer.finish().pluginFailures)
    }

    @Test
    fun `should not carry a plugin error into the next test`(@TempDir dir: Path) {
        E2eCiServer.start(ArtifactCollector(dir))
        E2eCiServer.finish()

        E2eCiServer.reportTestFailure("(late)", "Failure details on CI", pluginStack, null)
        E2eCiServer.start(ArtifactCollector(dir))

        assertEquals(emptyList<String>(), E2eCiServer.finish().pluginFailures)
    }

    @Test
    fun `should refuse to start while the previous test is unfinished`(@TempDir dir: Path) {
        E2eCiServer.start(ArtifactCollector(dir))

        assertThrows<IllegalStateException> { E2eCiServer.start(ArtifactCollector(dir)) }
    }

    @Test
    fun `should copy a published artifact into the current test's reports dir`(@TempDir dir: Path) {
        val log = dir.resolve("idea.log").also { it.writeText("plugin loaded") }
        E2eCiServer.start(ArtifactCollector(dir.resolve("reports")))

        E2eCiServer.publishArtifact(log, "ConfluentToolWindowSmokeTest/logs", "idea.log")

        assertTrue(dir.resolve("reports/idea.log").exists())
    }

    @Test
    fun `should not copy an artifact published after the test ended`(@TempDir dir: Path) {
        val log = dir.resolve("idea.log").also { it.writeText("plugin loaded") }
        E2eCiServer.start(ArtifactCollector(dir.resolve("reports")))
        E2eCiServer.finish()

        E2eCiServer.publishArtifact(log, "ConfluentToolWindowSmokeTest/logs", "idea.log")

        assertFalse(dir.resolve("reports/idea.log").exists())
    }

    private fun stack(name: String): String =
        javaClass.getResourceAsStream("/fixtures/stacks/$name")!!.bufferedReader().readText()

    @Test
    fun `should wait for an artifact copy in progress before finishing`() {
        val release = CountDownLatch(1)
        val publisher = startBlockedCopy(release)

        val finish = CompletableFuture.supplyAsync { E2eCiServer.finish() }
        val finishedDuringCopy = runCatching { finish.get(300, TimeUnit.MILLISECONDS) }.isSuccess
        release.countDown()
        publisher.join(WAIT_MS)
        val finished = finish.get(WAIT_MS, TimeUnit.MILLISECONDS)

        assertFalse(finishedDuringCopy)
        assertFalse(finished.copyStillRunning)
    }

    @Test
    fun `should stop waiting for an artifact copy that outlasts the copy wait`() {
        val release = CountDownLatch(1)
        val publisher = startBlockedCopy(release)

        // through a future, so a finish() that ignores copyWait fails here instead of hanging the suite
        val finished = runCatching {
            CompletableFuture.supplyAsync { E2eCiServer.finish(copyWait = 100.milliseconds) }.get(WAIT_MS, TimeUnit.MILLISECONDS)
        }
        release.countDown()
        publisher.join(WAIT_MS)

        assertTrue(finished.getOrThrow().copyStillRunning)
    }

    @Test
    fun `should not copy an artifact queued behind a copy that outlasted its test into the next test`() {
        val release = CountDownLatch(1)
        val blocked = startBlockedCopy(release)
        val queued = thread { E2eCiServer.publishArtifact(Path.of("thread-dump.txt"), "", "thread-dump.txt") }
        awaitParked(queued)
        E2eCiServer.finish(copyWait = 100.milliseconds)
        val copiedIntoNext = CopyOnWriteArrayList<String>()
        E2eCiServer.start { _, name -> copiedIntoNext += name; null }

        release.countDown()
        blocked.join(WAIT_MS)
        queued.join(WAIT_MS)

        assertFalse(queued.isAlive)
        assertEquals(emptyList<String>(), copiedIntoNext.toList())
    }

    @Test
    fun `should end the test and keep the interrupt when interrupted while waiting for a copy`() {
        E2eCiServer.start { _, _ -> null }
        Thread.currentThread().interrupt()

        val finished = runCatching { E2eCiServer.finish() }
        val interrupted = Thread.interrupted()

        assertTrue(finished.getOrThrow().copyStillRunning)
        assertTrue(interrupted)
        E2eCiServer.start { _, _ -> null }
    }

    // starts a test whose one artifact copy blocks until release opens; returns the copying thread
    private fun startBlockedCopy(release: CountDownLatch): Thread {
        val copying = CountDownLatch(1)
        E2eCiServer.start { _, _ -> copying.countDown(); release.await(); null }
        val publisher = thread { E2eCiServer.publishArtifact(Path.of("idea.log"), "", "idea.log") }
        assertTrue(copying.await(WAIT_MS, TimeUnit.MILLISECONDS), "the copy never started")
        return publisher
    }

    // waits until thread parks, here on the publishing lock
    private fun awaitParked(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
        while (thread.state != Thread.State.WAITING) {
            check(System.nanoTime() < deadline) { "the thread never blocked: ${thread.state}" }
            Thread.onSpinWait()
        }
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
