package com.example.http_server.server

import android.content.Context
import java.io.File
import java.io.InputStream

/**
 * Converts a video's audio track to AAC on the fly using the static ffmpeg
 * binary bundled as a jniLib (`libffmpeg.so`). Samsung TVs cannot decode
 * DTS/TrueHD/FLAC/Opus, so the StreamDeck TV app requests `/fix` and plays the
 * converted stream instead. Video is stream-copied, so even a phone CPU keeps
 * up in real time.
 *
 * Two output modes:
 *  - fragmented MP4 on stdout (browsers, progressive players)
 *  - live HLS playlist + segments in a temp dir (Samsung AVPlay cannot open
 *    an endless chunked MP4, but plays a growing HLS playlist natively)
 */
class AudioFixer(private val context: Context, private val logger: (String) -> Unit = {}) {

    private val binary: File = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")

    /** Directory of the single active HLS session (one TV, one stream). */
    val hlsDir: File = File(context.cacheDir, "audiofix-hls")

    private var hlsProcess: Process? = null

    val available: Boolean
        get() = binary.canExecute()

    private fun baseArgs(input: String, startSeconds: Double): MutableList<String> {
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
            "-c:v", "copy",
            "-c:a", "aac", "-b:a", "384k", "-ac", "6",
            "-sn",
            // -copyts preserves true content timestamps so a seek to 40:00
            // reports 40:00 (seek-accurate subtitles); -muxdelay/-muxpreload 0
            // drops the MPEG-TS 1.4s initial-PTS offset
            "-copyts", "-muxdelay", "0", "-muxpreload", "0",
        )
        return args
    }

    private fun drainStderr(process: Process) {
        Thread {
            process.errorStream.bufferedReader().useLines { lines ->
                lines.forEach { logger("ffmpeg: $it") }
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
        val args = baseArgs(input, startSeconds)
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
        val args = baseArgs(input, startSeconds)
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
    }
}
