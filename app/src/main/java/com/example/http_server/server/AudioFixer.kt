package com.example.http_server.server

import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Converts a video's audio track on the fly with the ffmpeg binary bundled as a
 * jniLib (`libffmpeg.so`). Samsung TVs cannot decode DTS/TrueHD/FLAC/Opus, so
 * the StreamDeck TV app plays a converted stream instead. Video is copied.
 *
 * Three outputs:
 *  - [open]: a complete, seekable HLS video for files on this phone (the TV app)
 *  - [startHls]: a growing HLS playlist, for films on another server
 *  - [stream]: fragmented MP4 on stdout (browsers)
 */
class AudioFixer(
    private val binary: File,
    cacheDir: File,
    private val logger: (String) -> Unit = {},
) {
    /** Directory of the single active HLS session (one TV, one stream). */
    val hlsDir: File = File(cacheDir, "audiofix-hls")
    private val vodDir: File = File(cacheDir, "audiofix-vod")

    /** The film being converted. [id] is part of its address, so it is never confused with an earlier one. */
    class Open(val id: String, val key: String, val source: File, val sound: String, val session: HlsSession)

    @Volatile var current: Open? = null
        private set
    private var indexed: Pair<String, MediaIndex>? = null

    private fun key(file: File) = "${file.path}|${file.length()}|${file.lastModified()}"

    /** Duration, audio tracks and keyframes of [file]; remembered for the film in use. */
    @Synchronized
    fun index(file: File): MediaIndex? {
        indexed?.let { if (it.first == key(file)) return it.second }
        return MediaIndex.read(file, binary)?.also { indexed = key(file) to it }
    }

    /** Starts converting [file], or carries on with it if it is already open. */
    @Synchronized
    fun open(file: File, track: Int, startSeconds: Double): Open? {
        val index = index(file) ?: return null
        if (index.audio.isEmpty()) return null
        val key = key(file) + "|$track"
        val open = current?.takeIf { it.key == key } ?: run {
            stopHls()
            val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
            Open(id, key, file, index.audio.getOrNull(track)?.codec ?: "", HlsSession(binary, file, index, track, File(vodDir, id), logger))
                .also { current = it }
        }
        open.session.prepare(startSeconds)
        return open
    }

    private var hlsProcess: Process? = null

    /** Whether ffmpeg really runs here. Being allowed to start it is no proof: a phone can still refuse it. */
    val available: Boolean by lazy {
        val code = try {
            val p = ProcessBuilder(binary.path, "-version")
                .redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
            // the TV waits for this answer, so it must come
            if (p.waitFor(4, TimeUnit.SECONDS)) p.exitValue() else { p.destroyForcibly(); -1 }
        } catch (e: Exception) {
            logger("ffmpeg does not start: ${e.message}")
            return@lazy false
        }
        if (code != 0) logger("ffmpeg does not work on this phone (code $code)")
        code == 0
    }

    private fun baseArgs(input: String, startSeconds: Double, codec: List<String>): MutableList<String> {
        val args = mutableListOf(
            binary.absolutePath,
            "-hide_banner", "-loglevel", "error", "-nostdin",
        )
        if (startSeconds > 0.5) {
            args += listOf("-ss", startSeconds.toString())
        }
        args += listOf(
            "-i", input,
            "-map", "0:v:0?", "-map", "0:a:0?",
            "-c:v", "copy", "-c:a",
        )
        args += codec
        args += listOf(
            "-ac", "6", "-sn",
            // -copyts preserves true content timestamps so a seek to 40:00
            // reports 40:00 (seek-accurate subtitles); -muxdelay/-muxpreload 0
            // drops the MPEG-TS 1.4s initial-PTS offset
            "-copyts", "-muxdelay", "0", "-muxpreload", "0",
        )
        return args
    }

    private fun drainStderr(process: Process) {
        Thread {
            try {
                process.errorStream.bufferedReader().useLines { lines ->
                    lines.forEach { logger("ffmpeg: $it") }
                }
            } catch (_: java.io.IOException) {
                // stopping ffmpeg closes its output; uncaught, this would end the app
            }
        }.apply { isDaemon = true }.start()
        Thread {
            val code = try { process.waitFor() } catch (e: InterruptedException) { -1 }
            // 128+n means killed by signal n (e.g. 159 = SIGSYS/seccomp)
            logger("ffmpeg exited with code $code")
        }.apply { isDaemon = true }.start()
    }

    /**
     * Starts ffmpeg and returns its stdout as a stream of fragmented MP4 bytes.
     * Closing the returned stream kills the ffmpeg process.
     */
    fun stream(input: String, startSeconds: Double): InputStream {
        val args = baseArgs(input, startSeconds, listOf("aac", "-b:a", "384k"))   // browsers lack AC-3
        args += listOf(
            "-movflags", "frag_keyframe+empty_moov+default_base_moof+delay_moov",
            "-f", "mp4", "pipe:1",
        )
        logger("AudioFix(mp4): start t=$startSeconds")
        val process = ProcessBuilder(args).start()
        drainStderr(process)

        val stdout = process.inputStream
        return object : InputStream() {
            override fun read(): Int = stdout.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = stdout.read(b, off, len)
            override fun available(): Int = stdout.available()
            override fun close() {
                logger("AudioFix(mp4): stream closed, stopping ffmpeg")
                process.destroyForcibly()
                stdout.close()
            }
        }
    }

    /**
     * Starts (or restarts) the HLS session: ffmpeg writes segments + playlist
     * into [hlsDir]. Blocks until the playlist lists a segment (or ~15s) so the
     * caller can immediately hand the playlist URL to the TV.
     * Returns true when the playlist is ready.
     */
    @Synchronized
    fun startHls(input: String, startSeconds: Double): Boolean {
        stopHls()
        hlsDir.mkdirs()
        hlsDir.listFiles()?.forEach { it.delete() }

        val playlist = File(hlsDir, "index.m3u8")
        val args = baseArgs(input, startSeconds, listOf("ac3", "-b:a", "640k"))
        args += listOf(
            "-f", "hls",
            "-hls_time", "4",
            "-hls_list_size", "0",
            "-hls_segment_filename", File(hlsDir, "seg%05d.ts").absolutePath,
            playlist.absolutePath,
        )
        logger("AudioFix(hls): start t=$startSeconds")
        val process = ProcessBuilder(args).start()
        hlsProcess = process
        drainStderr(process)

        // wait for the first segment to land in the playlist
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            if (playlist.exists() && playlist.readText().contains("#EXTINF")) {
                logger("AudioFix(hls): playlist ready")
                return true
            }
            if (!process.isAlive) {
                logger("AudioFix(hls): ffmpeg exited before producing output")
                return false
            }
            Thread.sleep(250)
        }
        logger("AudioFix(hls): timed out waiting for playlist")
        stopHls()
        return false
    }

    @Synchronized
    fun stopHls() {
        hlsProcess?.destroyForcibly()
        hlsProcess = null
        current?.session?.close()
        current = null
        vodDir.deleteRecursively()
    }
}
