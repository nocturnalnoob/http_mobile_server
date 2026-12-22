package com.example.http_server.server

import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * One film whose audio the TV cannot decode, offered as a normal, complete HLS
 * video: the playlist lists the whole film up front, and each segment is made
 * when the TV gets near it. The TV therefore seeks and keeps time exactly as
 * with an ordinary file, and subtitles need no correction.
 *
 * Video is copied; only audio is re-encoded, to AC-3 (Dolby Digital). Every TV
 * decodes it, and it is about ten times cheaper to encode than 5.1 AAC.
 *
 * A single ffmpeg runs ahead of the TV writing to a pipe, which is cut into
 * files here. Once far enough ahead we stop reading, so ffmpeg just blocks: no
 * CPU, heat or storage is spent on parts nobody is watching yet. It is only
 * restarted when the TV jumps somewhere else.
 */
class HlsSession(
    private val ffmpeg: File,
    private val source: File,
    private val index: MediaIndex,
    private val audioTrack: Int,
    private val dir: File,
    private val logger: (String) -> Unit = {},
) {
    /** Segment n covers starts[n] until starts[n + 1] (seconds). */
    internal val starts: DoubleArray = cutPoints(index)
    private val count = starts.size

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val ready = BooleanArray(count)
    private var run: Run? = null
    private var opening: Run? = null
    private var wanted = 0
    private var lastRequest = System.nanoTime()
    private var newest = 0L                 // counts requests; only the latest may move the converter
    private var closed = false

    init {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    /** Start of segment [n] in whole milliseconds, exactly as a player adds it up from the playlist. */
    private fun listed(n: Int): Long = ((if (n < count) starts[n] else index.duration) * 1000).toLong()

    fun playlist(): String = buildString {
        val lengths = List(count) { listed(it + 1) - listed(it) }
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        append("#EXT-X-TARGETDURATION:${(lengths.max() + 999) / 1000}\n#EXT-X-MEDIA-SEQUENCE:0\n")
        lengths.forEachIndexed { n, ms -> append(String.format(Locale.US, "#EXTINF:%.3f,\n%d.ts\n", ms / 1000.0, n)) }
        append("#EXT-X-ENDLIST\n")
    }

    /**
     * The positions (ms) to ask a TV for. Samsung's player goes to the next keyframe
     * at or after the position, by the playlist's clock: a segment's listed start
     * lands on it at once, 1 ms more skips it, 1 ms less loads the segment before.
     */
    fun jumpPoints(): List<Long> {
        val exact = List(count) { listed(it) }
        val inside = index.keyframes.filter { t -> starts.none { it == t } }.map { (it * 1000).toLong() - 1 }
        return (exact + inside).sorted()
    }

    fun segmentAt(seconds: Double): Int = starts.indexOfLast { it <= seconds + 0.01 }.coerceAtLeast(0)

    /** Begins converting at [seconds] so the first segments are ready when the TV asks. */
    fun prepare(seconds: Double) = lock.withLock {
        newest++
        want(segmentAt(seconds))
    }

    /**
     * Returns segment [n], waiting for it to be converted if necessary.
     *
     * Null if the viewer has jumped elsewhere in the meantime. The TV drops its
     * old request when that happens, but nothing tells us; an old request that
     * kept waiting would pull the converter back and stop the new one for good.
     */
    fun segment(n: Int): File? {
        if (n !in 0 until count) return null
        lock.withLock {
            val mine = ++newest
            val aside = opensFilm(n)
            if (aside) startOpening(n) else want(n)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
            while (!ready[n]) {
                val left = deadline - System.nanoTime()
                val maker = if (aside) opening else run
                if (closed || left <= 0 || maker?.failed == true) return null
                if (maker?.covers(n) != true) {
                    if (mine != newest) return null
                    if (aside) startOpening(n) else want(n)
                }
                changed.awaitNanos(left)
            }
            return file(n)
        }
    }

    fun close() = lock.withLock {
        closed = true
        run?.stop()
        run = null
        opening?.stop()
        opening = null
        changed.signalAll()
        dir.deleteRecursively()
    }

    private fun file(n: Int) = File(dir, "$n.ts")

    /**
     * When a film is resumed, players still load its first seconds before they
     * jump. Those are made on the side, so the converter that is already
     * preparing the resume point is not thrown away.
     */
    private fun opensFilm(n: Int) = n < OPENING && wanted > OPENING && run?.failed == false

    private fun startOpening(n: Int) {
        if (ready[n] || closed || opening?.let { !it.failed && it.covers(n) } == true) return
        opening?.stop()
        opening = Run(n, OPENING).also { it.start() }
    }

    private fun want(n: Int) {
        lastRequest = System.nanoTime()
        wanted = n
        changed.signalAll()
        if (ready[n] || closed) return
        val current = run
        if (current != null && !current.failed && current.covers(n)) return
        current?.stop()
        run = Run(n).also { it.start() }
    }

    /** One ffmpeg process converting from segment [first] up to [until]. */
    private inner class Run(private val first: Int, private val until: Int = count) {
        private var process: Process? = null
        private var writing = first
        @Volatile private var stopped = false
        var failed = false
            private set
        private var finished = false

        /** True if just waiting is quicker than restarting at [n]. */
        fun covers(n: Int) = !finished && !stopped && n in writing until until && starts[n] - starts[writing] <= WAIT_AHEAD

        fun stop() {
            stopped = true
            process?.destroyForcibly()
            changed.signalAll()
        }

        fun start() {
            thread(isDaemon = true, name = "hls-convert-$first") {
                try {
                    val began = System.nanoTime()
                    val p = ProcessBuilder(command()).start()
                    lock.withLock { process = p; if (stopped) p.destroyForcibly() }
                    thread(isDaemon = true) {
                        try {
                            p.errorStream.bufferedReader().forEachLine { if (!stopped) logger("ffmpeg: $it") }
                        } catch (_: java.io.IOException) {
                            // stopping ffmpeg closes its output; uncaught, this would end the app
                        }
                    }
                    logger("Convert: ${source.name} from ${starts[first].toInt()}s")
                    p.inputStream.buffered(256 * 1024).use { cut(it, began) }
                } catch (e: Exception) {
                    if (!stopped) logger("Convert failed: ${e.message}")
                } finally {
                    val early = !stopped && writing < minOf(until, count)
                    // 128+n means ended by signal n
                    if (early) logger("Convert stopped early at ${starts[writing].toInt()}s (code ${exitCode()})")
                    process?.destroyForcibly()
                    lock.withLock {
                        finished = true
                        if (early) failed = true
                        changed.signalAll()
                    }
                }
            }
        }

        private fun exitCode(): Int? = process?.let {
            if (it.waitFor(1, TimeUnit.SECONDS)) it.exitValue() else null
        }

        private fun command(): List<String> {
            val track = index.audio.getOrNull(audioTrack)
            val channels = (track?.channels ?: 6).coerceIn(1, 6)
            return buildList {
                addAll(listOf(ffmpeg.path, "-hide_banner", "-loglevel", "error", "-nostdin"))
                // Discs often carry a huge lossless DTS-HD layer. The core inside
                // is already 1.5 Mbit/s, more than AC-3 can hold: skip the rest.
                if (track?.codec == "dts") addAll(listOf("-core_only", "1"))
                addAll(listOf("-analyzeduration", "3000000", "-probesize", "10000000"))
                if (first > 0) addAll(listOf("-ss", String.format(Locale.US, "%.3f", starts[first] + SEEK_NUDGE)))
                addAll(listOf("-i", source.path, "-map", "0:V:0", "-map", "0:a:$audioTrack"))
                addAll(listOf("-c:v", "copy", "-c:a", "ac3", "-b:a", if (channels > 2) "640k" else "256k"))
                addAll(listOf("-ac", "$channels", "-ar", "48000", "-sn", "-dn"))
                // keep the film's own clock in the output
                addAll(listOf("-copyts", "-muxdelay", "0", "-muxpreload", "0"))
                addAll(listOf("-max_muxing_queue_size", "4096", "-mpegts_flags", "+pat_pmt_at_frames"))
                addAll(listOf("-f", "mpegts", "pipe:1"))
            }
        }

        /** Splits ffmpeg's transport stream at the keyframes named in [starts]. */
        private fun cut(input: InputStream, began: Long) {
            val packet = ByteArray(TsPacket.SIZE)
            val tables = java.io.ByteArrayOutputStream()   // PAT + PMT waiting for their frame
            var out: OutputStream = open(writing)
            // On films with B-frames ffmpeg starts one keyframe too early, while the
            // audio starts on time. Leave that extra picture out.
            var early = first > 0
            try {
                while (!stopped && input.readFully(packet)) {
                    val pid = TsPacket.pid(packet)
                    if (TsPacket.isTable(pid)) {           // tables precede every video frame
                        if (pid == 0) tables.reset()
                        tables.write(packet)
                        continue
                    }
                    val key = pid == TsPacket.VIDEO && TsPacket.isKeyframe(packet)
                    val time = if (key) TsPacket.pts(packet) else null
                    if (early && pid == TsPacket.VIDEO) {
                        if (time == null || time < starts[first] - 0.05) continue
                        early = false
                    }
                    if (time != null) {
                        val target = segmentAt(time)
                        while (writing < target) {
                            out.close()
                            publish(began)
                            if (stopped || writing >= until) return
                            out = open(writing)
                        }
                    }
                    if (tables.size() > 0) { tables.writeTo(out); tables.reset() }
                    out.write(packet)
                }
                out.close()
                // the end of the stream completes the last segment
                if (!stopped && (process?.waitFor() ?: 1) == 0) while (writing < count) publish(began)
            } finally {
                out.close()
            }
        }

        private fun open(n: Int) = BufferedOutputStream(File(dir, "$n.part").outputStream(), 256 * 1024)

        private fun publish(began: Long) = lock.withLock {
            if (stopped) return@withLock
            val done = File(dir, "$writing.part")
            if (!done.exists()) done.createNewFile()
            done.renameTo(file(writing))
            ready[writing] = true
            if (writing == first) logger("Convert: first segment after ${(System.nanoTime() - began) / 1_000_000} ms")
            writing++
            changed.signalAll()
            discard()
            // far enough ahead: stop reading, which pauses ffmpeg
            while (!stopped && !closed && writing < count && this !== opening && ahead()) {
                changed.await(10, TimeUnit.SECONDS)
                if (System.nanoTime() - lastRequest > TimeUnit.MINUTES.toNanos(IDLE_MINUTES)) stop()
            }
        }

        private fun ahead(): Boolean {
            if (wanted > writing || starts[writing] - starts[wanted] < MIN_AHEAD) return false
            if (starts[writing] - starts[wanted] >= MAX_AHEAD) return true
            return (wanted until writing).sumOf { file(it).length() } > MAX_AHEAD_BYTES
        }
    }

    /** Drops segments well behind the viewer, and leftovers from before a jump. */
    private fun discard() {
        for (n in OPENING until count) {
            if (ready[n] && (starts[n] < starts[wanted] - KEEP_BEHIND || starts[n] > starts[wanted] + 2 * MAX_AHEAD)) {
                ready[n] = false
                file(n).delete()
            }
        }
    }

    companion object {
        private const val OPENING = 3           // segments always kept, for "play from start"
        private const val TARGET = 4.0          // seconds per segment, at least
        private const val WAIT_AHEAD = 25.0     // a request this close ahead waits instead of restarting
        private const val MIN_AHEAD = 20.0
        private const val MAX_AHEAD = 90.0
        private const val MAX_AHEAD_BYTES = 300L * 1024 * 1024
        private const val KEEP_BEHIND = 45.0
        private const val IDLE_MINUTES = 3L
        private const val WAIT_SECONDS = 25L
        private const val SEEK_NUDGE = 0.002    // land on the keyframe itself, not the one before

        internal fun cutPoints(index: MediaIndex): DoubleArray {
            val cuts = arrayListOf(0.0)
            for (t in index.keyframes) if (t - cuts.last() >= TARGET && index.duration - t > 1) cuts += t
            return cuts.toDoubleArray()
        }

        private fun InputStream.readFully(b: ByteArray): Boolean {
            var n = 0
            while (n < b.size) {
                val r = read(b, n, b.size - n)
                if (r < 0) return false
                n += r
            }
            return true
        }
    }
}

/** The few MPEG-TS header fields needed to find keyframes. */
internal object TsPacket {
    const val SIZE = 188
    const val VIDEO = 0x100   // ffmpeg numbers streams from here; video is mapped first
    private const val PMT = 0x1000

    /** Tables tell a player what the stream contains; every segment must begin with them. */
    fun isTable(pid: Int) = pid < VIDEO || pid == PMT

    fun pid(p: ByteArray): Int {
        check(p[0].toInt() == 0x47) { "lost transport stream sync" }
        return (p[1].toInt() and 0x1F shl 8) or (p[2].toInt() and 0xFF)
    }

    fun isKeyframe(p: ByteArray): Boolean {
        val startsFrame = p[1].toInt() and 0x40 != 0
        val hasAdaptation = p[3].toInt() and 0x20 != 0
        return startsFrame && hasAdaptation && p[4].toInt() != 0 && p[5].toInt() and 0x40 != 0
    }

    /** Presentation time in seconds of the frame starting in this packet. */
    fun pts(p: ByteArray): Double? {
        val at = 4 + if (p[3].toInt() and 0x20 != 0) 1 + (p[4].toInt() and 0xFF) else 0
        if (at + 14 > SIZE || p[at + 7].toInt() and 0x80 == 0) return null
        fun b(i: Int) = p[at + 9 + i].toLong() and 0xFF
        val v = (b(0) shr 1 and 7 shl 30) or (b(1) shl 22) or (b(2) shr 1 shl 15) or (b(3) shl 7) or (b(4) shr 1)
        return v / 90000.0
    }
}
