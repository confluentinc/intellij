package io.confluent.intellijplugin.e2e.harness

import com.intellij.tools.ide.util.common.logError
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Locale
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Per-test screen recording, set by `E2E_VIDEO` with Playwright's `video` value names. Runs its own ffmpeg rather
 * than Starter's `withScreenRecording`, which records at 24 fps (heavier settings got the IDE OOM-killed in a 4 GB
 * Docker VM) and keeps every clip.
 */
object E2eVideo {
    enum class Mode { OFF, ON, RETAIN_ON_FAILURE }

    /** What to record, from `E2E_VIDEO`, and the X display to record it from. */
    data class Settings(val mode: Mode, val display: String?)

    fun settings(env: Map<String, String> = System.getenv()): Settings {
        val mode = mode(env)
        if (mode == Mode.OFF) return Settings(mode, null)
        val display = env["DISPLAY"]?.takeIf { it.isNotBlank() }
            ?: error("$VIDEO needs a shared X display, but DISPLAY is unset; run the tests through `make test-ui`, which starts one")
        return Settings(mode, display)
    }

    internal fun mode(env: Map<String, String>): Mode {
        val value = env[VIDEO]?.trim()
        if (value.isNullOrEmpty()) return Mode.OFF
        return Mode.entries.firstOrNull { it.name.replace('_', '-').equals(value, ignoreCase = true) }
            ?: error("$VIDEO must be off, on, or retain-on-failure, not '$value'")
    }

    /** Whether a test's recording is kept once the test has ended. */
    internal fun keep(mode: Mode, failed: Boolean): Boolean = when (mode) {
        Mode.OFF -> false
        Mode.ON -> true
        Mode.RETAIN_ON_FAILURE -> failed
    }

    /** The part of a recording to keep, in seconds, from ffmpeg's `blackdetect` output; null keeps it whole. */
    internal fun trimWindow(blackdetectOutput: String): Pair<Double, Double>? {
        val duration = DURATION.find(blackdetectOutput)?.destructured?.let { (h, m, s) ->
            h.toInt() * 3600 + m.toInt() * 60 + s.toDouble()
        } ?: return null
        val black = BLACK.findAll(blackdetectOutput)
            .map { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
            .toList()
        val from = black.firstOrNull { (start, _) -> start < EDGE }?.second ?: 0.0
        val to = black.lastOrNull { (_, end) -> duration - end < EDGE }?.first ?: duration
        return if (from >= to || (from == 0.0 && to == duration)) null else from to to
    }

    /** A capture of the test's X display into [file], with ffmpeg's output in [log]. */
    class Recording internal constructor(
        private val process: Process,
        internal val mode: Mode,
        val file: Path,
        val log: Path,
    ) {
        private var stopped = false

        /** Asks ffmpeg to finish the file. Safe to call again, and logs instead of throwing. */
        fun stop() {
            if (stopped) return
            stopped = true
            if (!process.isAlive) {
                logError("[e2e] ffmpeg stopped recording $file early, with exit code ${process.exitValue()}; see $log")
                return
            }
            val timeout = E2eConfig.timeout(E2eConfig.VIDEO_STOP_TIMEOUT)
            runCatching { process.outputStream.use { it.write('q'.code) } }
            // a fragmented mp4 still plays if it has to be killed
            if (waitOrKill(process, timeout)) return
            val why = if (Thread.currentThread().isInterrupted) "was interrupted" else "did not finish within $timeout"
            logError("[e2e] ffmpeg $why recording $file; it may be cut short")
        }
    }

    /**
     * Starts recording the display the IDE will open on, or returns null when [settings] turn recording off. Call it
     * before the IDE launches, so a failed start is on video.
     */
    fun start(reportsDir: Path, settings: Settings): Recording? {
        val mode = settings.mode
        if (mode == Mode.OFF) return null
        val display = checkNotNull(settings.display) { "settings() requires a display to record" }
        val file = reportsDir.resolve("recording.mp4")
        val log = reportsDir.resolve("ffmpeg.log")
        val process = ProcessBuilder(
            "ffmpeg", "-loglevel", "error", "-y", "-f", "x11grab", "-video_size", SCREEN, "-framerate", "10",
            "-i", display, *ENCODE, "-movflags", "+frag_keyframe+empty_moov", file.toString(),
        ).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        return Recording(process, mode, file, log)
    }

    /**
     * Stops [recording] if it's still going, then keeps or deletes it as its mode says, cut to the part where the
     * IDE is on screen in [Mode.ON]. Logs instead of throwing, so a video problem can't fail a test.
     */
    fun finish(recording: Recording, failed: Boolean) {
        recording.stop()
        runCatching {
            if (recording.log.isEmptyFile()) recording.log.deleteIfExists()
            // a test that fails within moments of starting leaves ffmpeg no frames to write
            val keep = keep(recording.mode, failed)
            when {
                !keep -> recording.file.deleteIfExists()
                recording.file.isEmptyFile() -> {
                    recording.file.deleteIfExists()
                    logError("[e2e] ffmpeg recorded no frames into ${recording.file}; see ${recording.log} if it's there")
                }
                recording.mode == Mode.ON -> trim(recording.file)
            }
        }.onFailure { logError("[e2e] could not finish the recording ${recording.file}: $it") }
    }

    /** Runs [command] to completion and returns its combined output, failing if it runs past [timeout]. */
    internal fun run(command: List<String>, timeout: Duration): String {
        // a file, not a pipe: reading a pipe to its end would block past the timeout
        val output = Files.createTempFile("e2e-", ".log")
        try {
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start()
            check(waitOrKill(process, timeout)) {
                if (Thread.currentThread().isInterrupted) "${command[0]} was interrupted" else "${command[0]} ran past $timeout"
            }
            check(process.exitValue() == 0) { "${command[0]} exited with ${process.exitValue()}: ${output.readText().trim().takeLast(OUTPUT_TAIL)}" }
            return output.readText()
        } finally {
            output.deleteIfExists()
        }
    }

    private fun Path.isEmptyFile() = !exists() || fileSize() == 0L

    // false when it had to be killed; an interrupt kills it too, and stays set for the caller
    private fun waitOrKill(process: Process, timeout: Duration): Boolean {
        val finished = try {
            process.waitFor(timeout.inWholeMilliseconds, MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) process.destroyForcibly()
        return finished
    }

    // re-encodes, since a copy cut would snap to keyframes 25s apart
    private fun trim(file: Path) {
        // pix_th=0.02 matches Xvfb's empty screen, which is pure black, but not the IDE's dark theme
        val detect = run(
            listOf("ffmpeg", "-hide_banner", "-i", file.toString(), "-vf", "blackdetect=d=0.5:pix_th=0.02", "-an", "-f", "null", "-"),
            TRIM_TIMEOUT,
        )
        val (from, to) = trimWindow(detect) ?: return
        val trimmed = file.resolveSibling("recording-trimmed.mp4")
        try {
            run(
                listOf(
                    "ffmpeg", "-loglevel", "error", "-y", "-ss", seconds(from), "-i", file.toString(),
                    "-t", seconds(to - from), *ENCODE, trimmed.toString(),
                ),
                TRIM_TIMEOUT,
            )
            trimmed.moveTo(file, REPLACE_EXISTING)
        } finally {
            trimmed.deleteIfExists()
        }
    }

    // ffmpeg reads a comma as the end of the number
    private fun seconds(value: Double) = "%.2f".format(Locale.ROOT, value)

    private const val VIDEO = "E2E_VIDEO"
    // the size of the Xvfb screen testUi/docker/with-display.sh starts
    private const val SCREEN = "1920x1080"
    // ultrafast and 2 threads keep ffmpeg's memory small next to the IDE
    private val ENCODE = arrayOf("-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-threads", "2")
    // outside the CI deadline's reserve, which is fine since only Mode.ON trims and CI runs RETAIN_ON_FAILURE
    private val TRIM_TIMEOUT = 2.minutes
    private const val OUTPUT_TAIL = 2000
    private val DURATION = Regex("""Duration: (\d+):(\d+):(\d+(?:\.\d+)?)""")
    private val BLACK = Regex("""black_start:(\d+(?:\.\d+)?) black_end:(\d+(?:\.\d+)?)""")

    // blackdetect's edges land a frame or two off the ends of the recording
    private const val EDGE = 0.5
}
