package io.confluent.intellijplugin.e2e.harness

import io.confluent.intellijplugin.e2e.harness.E2eVideo.Mode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.writeText

class E2eVideoTest {

    @Nested
    inner class ModeSetting {
        @Test
        fun `should not record when E2E_VIDEO is unset`() {
            assertEquals(Mode.OFF, E2eVideo.mode(emptyMap()))
        }

        @Test
        fun `should not record when E2E_VIDEO is blank`() {
            assertEquals(Mode.OFF, E2eVideo.mode(mapOf(VIDEO to "  ")))
        }

        @Test
        fun `should read Playwright's video value names`() {
            assertEquals(Mode.ON, E2eVideo.mode(mapOf(VIDEO to "on")))
            assertEquals(Mode.OFF, E2eVideo.mode(mapOf(VIDEO to "off")))
            assertEquals(Mode.RETAIN_ON_FAILURE, E2eVideo.mode(mapOf(VIDEO to "retain-on-failure")))
        }

        @Test
        fun `should ignore case and surrounding blanks`() {
            assertEquals(Mode.RETAIN_ON_FAILURE, E2eVideo.mode(mapOf(VIDEO to " Retain-On-Failure ")))
        }

        @Test
        fun `should name the accepted values for an unknown one`() {
            val error = assertThrows<IllegalStateException> { E2eVideo.mode(mapOf(VIDEO to "1")) }

            assertEquals("E2E_VIDEO must be off, on, or retain-on-failure, not '1'", error.message)
        }
    }

    @Nested
    inner class DisplaySetting {
        @Test
        fun `should need a display to record`() {
            val error = assertThrows<IllegalStateException> { E2eVideo.settings(mapOf(VIDEO to "on")) }

            assertEquals(
                "E2E_VIDEO needs a shared X display, but DISPLAY is unset; run the tests through `make test-ui`, which starts one",
                error.message,
            )
        }

        @Test
        fun `should not need a display when recording is off`() {
            assertEquals(E2eVideo.Settings(Mode.OFF, null), E2eVideo.settings(mapOf(VIDEO to "off")))
        }

        @Test
        fun `should record the display DISPLAY names`() {
            assertEquals(":99", E2eVideo.settings(mapOf(VIDEO to "on", "DISPLAY" to ":99")).display)
        }
    }

    @Nested
    inner class Keep {
        @Test
        fun `should keep every recording when the mode is on`() {
            assertTrue(E2eVideo.keep(Mode.ON, failed = false))
            assertTrue(E2eVideo.keep(Mode.ON, failed = true))
        }

        @Test
        fun `should keep only a failed test's recording when the mode is retain-on-failure`() {
            assertTrue(E2eVideo.keep(Mode.RETAIN_ON_FAILURE, failed = true))
            assertFalse(E2eVideo.keep(Mode.RETAIN_ON_FAILURE, failed = false))
        }
    }

    @Nested
    inner class TrimWindow {
        @Test
        fun `should cut the black screen before the IDE appears and after it closes`() {
            val window = E2eVideo.trimWindow(blackdetect("00:00:40.90", "0" to "15.2", "36.6" to "40.8"))

            assertEquals(15.2 to 36.6, window)
        }

        @Test
        fun `should keep a black stretch in the middle of the recording`() {
            val window = E2eVideo.trimWindow(blackdetect("00:01:00.00", "0" to "10", "20" to "25"))

            assertEquals(10.0 to 60.0, window)
        }

        @Test
        fun `should keep a recording with no black edges whole`() {
            assertNull(E2eVideo.trimWindow(blackdetect("00:00:30.00", "12" to "13")))
        }

        @Test
        fun `should keep a recording that is black throughout whole`() {
            assertNull(E2eVideo.trimWindow(blackdetect("00:00:30.00", "0" to "30")))
        }

        @Test
        fun `should keep a recording whose length ffmpeg didn't report whole`() {
            assertNull(E2eVideo.trimWindow("black_start:0 black_end:15.2 black_duration:15.2"))
        }

        // the shape of `ffmpeg -i in.mp4 -vf blackdetect -f null -` stderr that trimWindow reads
        private fun blackdetect(duration: String, vararg black: Pair<String, String>): String =
            (listOf("  Duration: $duration, start: 0.000000, bitrate: 117 kb/s") +
                black.map { (start, end) ->
                    "[blackdetect @ 0x5581] black_start:$start black_end:$end black_duration:${end.toDouble() - start.toDouble()}"
                }).joinToString("\n")
    }

    @Nested
    inner class Finish {
        @Test
        fun `should drop a kept recording that captured no frames`(@TempDir dir: Path) {
            val recording = endedRecording(dir)

            E2eVideo.finish(recording, failed = true)

            assertFalse(recording.file.exists())
        }

        @Test
        fun `should drop ffmpeg's log when it wrote nothing`(@TempDir dir: Path) {
            val recording = endedRecording(dir)

            E2eVideo.finish(recording, failed = true)

            assertFalse(recording.log.exists())
        }

        @Test
        fun `should keep ffmpeg's log when it wrote something`(@TempDir dir: Path) {
            val recording = endedRecording(dir).also { it.log.writeText("x11grab: cannot open display\n") }

            E2eVideo.finish(recording, failed = true)

            assertTrue(recording.log.exists())
        }

        @Test
        fun `should delete a passing test's recording in retain-on-failure mode`(@TempDir dir: Path) {
            val recording = endedRecording(dir, Mode.RETAIN_ON_FAILURE).also { it.file.writeText("frames") }

            E2eVideo.finish(recording, failed = false)

            assertFalse(recording.file.exists())
        }

        @Test
        fun `should keep a failed test's recording in retain-on-failure mode`(@TempDir dir: Path) {
            val recording = endedRecording(dir, Mode.RETAIN_ON_FAILURE).also { it.file.writeText("frames") }

            E2eVideo.finish(recording, failed = true)

            assertTrue(recording.file.exists())
        }

        @Test
        fun `should stop ffmpeg and keep the interrupt when interrupted`(@TempDir dir: Path) {
            val process = ProcessBuilder("sleep", "30").start()
            val recording = E2eVideo.Recording(process, Mode.ON, dir.resolve("recording.mp4"), dir.resolve("ffmpeg.log"))

            Thread.currentThread().interrupt()
            E2eVideo.finish(recording, failed = true)

            assertTrue(Thread.interrupted())
            assertTrue(process.waitFor(2, TimeUnit.SECONDS))
        }

        // a recording whose ffmpeg already exited, leaving an empty file and log
        private fun endedRecording(dir: Path, mode: Mode = Mode.ON): E2eVideo.Recording {
            val process = ProcessBuilder("true").start().also { it.waitFor() }
            return E2eVideo.Recording(process, mode, dir.resolve("recording.mp4").createFile(), dir.resolve("ffmpeg.log").createFile())
        }
    }

    @Nested
    inner class Run {
        @Test
        fun `should stop a command that runs past its timeout`() {
            val error = assertTimeoutPreemptively<IllegalStateException>(Duration.ofSeconds(3)) {
                assertThrows<IllegalStateException> { E2eVideo.run(listOf("sleep", "10"), 200.milliseconds) }
            }

            assertEquals("sleep ran past 200ms", error.message)
        }

        @Test
        fun `should name a failed command's exit code and output`() {
            val error = assertThrows<IllegalStateException> {
                E2eVideo.run(listOf("sh", "-c", "echo boom >&2; exit 3"), 5.seconds)
            }

            assertEquals("sh exited with 3: boom", error.message)
        }

        @Test
        fun `should stop the command and keep the interrupt when interrupted`() {
            Thread.currentThread().interrupt()
            val error = assertThrows<IllegalStateException> { E2eVideo.run(listOf("sleep", "30"), 5.seconds) }

            assertTrue(Thread.interrupted())
            assertEquals("sleep was interrupted", error.message)
        }
    }

    private companion object {
        const val VIDEO = "E2E_VIDEO"
    }
}
