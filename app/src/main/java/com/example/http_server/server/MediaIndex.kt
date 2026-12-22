package com.example.http_server.server

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

data class AudioTrack(val codec: String, val language: String, val channels: Int, val isDefault: Boolean)

/**
 * What has to be known about a video before it can be played or converted.
 * [keyframes] are the places (seconds) where the video can be cut without
 * re-encoding; empty when the container has no index.
 */
class MediaIndex(
    val duration: Double,
    val video: String,
    val audio: List<AudioTrack>,
    val keyframes: DoubleArray,
) {
    /** The track a player picks by itself. */
    val mainTrack: Int get() = audio.indexOfFirst { it.isDefault }.coerceAtLeast(0)

    /**
     * True when a Samsung TV would play this file silently: its main track is a
     * format the TV lacks and there is no equally good track in that language.
     */
    val needsConversion: Boolean
        get() {
            val main = audio.getOrNull(mainTrack) ?: return false
            if (main.codec !in SILENT_ON_TV || video !in FITS_IN_TS) return false
            return audio.none {
                it.codec !in SILENT_ON_TV && it.language == main.language && it.channels >= minOf(6, main.channels)
            }
        }

    companion object {
        private val SILENT_ON_TV = setOf("dts", "truehd", "mlp", "flac", "opus", "vorbis", "alac")
        private val FITS_IN_TS = setOf("h264", "hevc", "mpeg2video")

        /**
         * Matroska is read directly (a few small reads, even for a 50 GB file).
         * For the rest ffmpeg names the tracks, and MP4 has its own keyframe table.
         */
        fun read(file: File, ffmpeg: File?): MediaIndex? {
            try { MatroskaReader(file).use { it.read() } } catch (_: Exception) { null }?.let { return it }
            val probed = ffmpeg?.let { FfmpegProbe.read(file, it) } ?: return null
            if (!probed.needsConversion) return probed
            val keys = try { Mp4Keyframes.read(file) } catch (_: Exception) { DoubleArray(0) }
            return MediaIndex(probed.duration, probed.video, probed.audio, keys)
        }
    }
}

/** Reads duration, audio tracks and the keyframe index (Cues) from an MKV/WebM file. */
private class MatroskaReader(file: File) : AutoCloseable {
    private val f = RandomAccessFile(file, "r")
    private var scale = 1_000_000L
    private var duration = 0.0
    private var videoTrack = 1L
    private var video = ""
    private val audio = mutableListOf<AudioTrack>()
    private var cues = DoubleArray(0)

    override fun close() = f.close()

    fun read(): MediaIndex? {
        if (id(f) != 0x1A45DFA3L) return null
        val header = size(f)
        f.seek(f.filePointer + header)
        if (id(f) != 0x18538067L) return null
        size(f)
        val base = f.filePointer
        val seek = mutableMapOf<Long, Long>()

        // Headers sit before the first Cluster; the seek table locates the rest.
        var pos = base
        while (pos < f.length()) {
            f.seek(pos)
            val id = id(f)
            val len = size(f)
            val body = f.filePointer
            when (id) {
                0x114D9B74L -> seekHead(load(len), seek)
                0x1549A966L, 0x1654AE6BL, 0x1C53BB6BL -> { element(id, load(len)); seek.remove(id) }
                0x1F43B675L -> break
            }
            if (len < 0) break
            pos = body + len
        }
        for (id in listOf(0x114D9B74L, 0x1549A966L, 0x1654AE6BL, 0x1C53BB6BL)) {
            val at = seek[id] ?: continue
            f.seek(base + at)
            if (id(f) != id) continue
            val data = load(size(f))
            if (id == 0x114D9B74L) seekHead(data, seek) else element(id, data)
        }
        if (duration <= 0) return null
        return MediaIndex(duration, video, audio, cues)
    }

    private fun load(len: Long): Buf {
        require(len in 0..64_000_000) { "bad element size" }
        return Buf(ByteArray(len.toInt()).also { f.readFully(it) })
    }

    private fun seekHead(b: Buf, out: MutableMap<Long, Long>) = b.each { id, body ->
        if (id == 0x4DBBL) {
            var target = 0L
            var at = 0L
            body.each { i, v -> if (i == 0x53ABL) target = v.uint() else if (i == 0x53ACL) at = v.uint() }
            out[target] = at
        }
    }

    private fun element(id: Long, b: Buf) {
        when (id) {
            0x1549A966L -> {
                var ticks = 0.0
                b.each { i, v -> if (i == 0x2AD7B1L) scale = v.uint() else if (i == 0x4489L) ticks = v.float() }
                duration = ticks * scale / 1e9
            }
            0x1654AE6BL -> b.each { i, v -> if (i == 0xAEL) track(v) }
            0x1C53BB6BL -> {
                val times = ArrayList<Double>()
                b.each { i, point ->
                    if (i != 0xBBL) return@each
                    var t = 0L
                    var video = false
                    point.each { j, v ->
                        if (j == 0xB3L) t = v.uint()
                        else if (j == 0xB7L) v.each { k, n -> if (k == 0xF7L && n.uint() == videoTrack) video = true }
                    }
                    if (video) times += t * scale / 1e9
                }
                cues = times.distinct().sorted().toDoubleArray()
            }
        }
    }

    private var sawVideo = false

    private fun track(b: Buf) {
        var number = 0L
        var type = 0L
        var codec = ""
        var lang = "eng"
        var channels = 2
        var default = true
        b.each { i, v ->
            when (i) {
                0xD7L -> number = v.uint()
                0x83L -> type = v.uint()
                0x86L -> codec = v.text()
                0x22B59CL -> lang = v.text()
                0x88L -> default = v.uint() != 0L
                0xE1L -> v.each { j, c -> if (j == 0x9FL) channels = c.uint().toInt() }
            }
        }
        if (type == 1L && !sawVideo) {
            videoTrack = number
            sawVideo = true
            video = when {
                codec.startsWith("V_MPEG4/ISO/AVC") -> "h264"
                codec.startsWith("V_MPEGH/ISO/HEVC") -> "hevc"
                codec == "V_MPEG2" -> "mpeg2video"
                else -> codec
            }
        }
        if (type == 2L) audio += AudioTrack(codecName(codec), lang, channels, default)
    }

    private fun codecName(id: String): String {
        val c = id.removePrefix("A_").lowercase()
        return when {
            c.startsWith("aac") -> "aac"
            c.startsWith("dts") -> "dts"
            c.startsWith("pcm") -> "pcm"
            c == "mpeg/l3" -> "mp3"
            c == "mpeg/l2" -> "mp2"
            else -> c.substringBefore('/')
        }
    }

    private fun id(f: RandomAccessFile): Long {
        val first = f.readUnsignedByte()
        var v = first.toLong()
        repeat(Integer.numberOfLeadingZeros(first) - 24) { v = (v shl 8) or f.readUnsignedByte().toLong() }
        return v
    }

    /** Element size, or -1 for "unknown". */
    private fun size(f: RandomAccessFile): Long {
        val first = f.readUnsignedByte()
        val extra = Integer.numberOfLeadingZeros(first) - 24
        var v = (first and (0x7F shr extra)).toLong()
        repeat(extra) { v = (v shl 8) or f.readUnsignedByte().toLong() }
        return if (v == (1L shl (7 * (extra + 1))) - 1) -1 else v
    }

    /** A slice of an element already loaded in memory. */
    private class Buf(val a: ByteArray, val from: Int = 0, val to: Int = a.size) {
        fun uint(): Long { var v = 0L; for (i in from until to) v = (v shl 8) or (a[i].toLong() and 0xFF); return v }
        fun float(): Double = if (to - from == 4) Float.fromBits(uint().toInt()).toDouble() else Double.fromBits(uint())
        fun text(): String = String(a, from, to - from).trimEnd('\u0000')

        fun each(fn: (Long, Buf) -> Unit) {
            var p = from
            while (p < to) {
                val n = Integer.numberOfLeadingZeros(a[p].toInt() and 0xFF) - 24
                var id = 0L
                repeat(n + 1) { id = (id shl 8) or (a[p++].toLong() and 0xFF) }
                val first = a[p++].toInt() and 0xFF
                val extra = Integer.numberOfLeadingZeros(first) - 24
                var len = (first and (0x7F shr extra)).toLong()
                repeat(extra) { len = (len shl 8) or (a[p++].toLong() and 0xFF) }
                val end = minOf(to.toLong(), p + len).toInt()
                fn(id, Buf(a, p, end))
                p = end
            }
        }
    }
}

/** Reads the times of the keyframes from the sample tables of an MP4/MOV file. */
internal object Mp4Keyframes {
    fun read(file: File): DoubleArray = RandomAccessFile(file, "r").use { f ->
        var pos = 0L
        while (pos + 8 <= f.length()) {
            f.seek(pos)
            var size = f.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { f.readFully(it) }.decodeToString()
            var header = 8
            if (size == 1L) { size = f.readLong(); header = 16 }
            if (size == 0L) size = f.length() - pos
            if (size < header) break
            if (type == "moov") {
                require(size < 100_000_000)
                val b = ByteBuffer.wrap(ByteArray((size - header).toInt()).also { f.readFully(it) })
                val scale = b.box("mvhd")!!.let { it.getInt(if (it.get(0).toInt() == 1) 20 else 12) }
                b.boxes("trak").forEach { t -> video(t, scale)?.let { return it } }
                break
            }
            pos += size
        }
        DoubleArray(0)
    }

    private fun video(trak: ByteBuffer, movieScale: Int): DoubleArray? {
        val mdia = trak.box("mdia") ?: return null
        if (mdia.box("hdlr")?.getInt(8) != 0x76696465) return null      // 'vide'
        val scale = mdia.box("mdhd")!!.let { it.getInt(if (it.get(0).toInt() == 1) 20 else 12) }
        val table = mdia.box("minf")!!.box("stbl")!!
        val sync = table.box("stss") ?: return null
        val keys = IntArray(sync.getInt(4)) { sync.getInt(8 + 4 * it) - 1 }

        // An edit list says how much of the track is skipped or delayed at the start.
        var shift = 0.0
        trak.box("edts")?.box("elst")?.let { e ->
            val long = e.get(0).toInt() == 1
            val step = if (long) 20 else 12
            for (i in 0 until e.getInt(4)) {
                val at = 8 + i * step
                val length = if (long) e.getLong(at) else e.getInt(at).toLong()
                val media = if (long) e.getLong(at + 8) else e.getInt(at + 4).toLong()
                if (media >= 0) { shift -= media.toDouble() / scale; break }
                shift += length.toDouble() / movieScale
            }
        }
        val decode = times(table.box("stts")!!, keys, running = true)
        val offset = table.box("ctts")?.let { times(it, keys, running = false) } ?: LongArray(keys.size)
        return DoubleArray(keys.size) { (decode[it] + offset[it]).toDouble() / scale + shift }
    }

    /** Looks [keys] up in a run-length table: the sum so far, or the value itself. */
    private fun times(t: ByteBuffer, keys: IntArray, running: Boolean): LongArray {
        val out = LongArray(keys.size)
        var k = 0
        var sample = 0L
        var total = 0L
        for (i in 0 until t.getInt(4)) {
            val n = t.getInt(8 + 8 * i)
            val v = t.getInt(12 + 8 * i).toLong()
            while (k < keys.size && keys[k] < sample + n) {
                out[k] = if (running) total + (keys[k] - sample) * v else v
                k++
            }
            sample += n
            total += n * v
        }
        return out
    }

    private fun ByteBuffer.box(name: String) = boxes(name).firstOrNull()
    private fun ByteBuffer.boxes(name: String): List<ByteBuffer> {
        val found = mutableListOf<ByteBuffer>()
        var p = 0
        while (p + 8 <= limit()) {
            val size = getInt(p)
            if (size < 8 || p + size > limit()) break
            val type = String(CharArray(4) { (get(p + 4 + it).toInt() and 0xFF).toChar() })
            if (type == name) {
                val d = duplicate()
                d.position(p + 8)
                d.limit(p + size)
                found += d.slice()
            }
            p += size
        }
        return found
    }
}

/** Reads the same facts from the text ffmpeg prints about an input file. */
internal object FfmpegProbe {
    private val DURATION = Regex("""Duration: (\d+):(\d+):(\d+(?:\.\d+)?)""")
    private val VIDEO = Regex("""Stream #0:\d+[^\n]*?: Video: (\w+)""")
    private val AUDIO = Regex("""Stream #0:\d+(?:\[\w+])?(?:\((\w+)\))?: Audio: (\w+)[^\n]*? Hz, ([^,\n]+)([^\n]*)""")

    fun read(file: File, ffmpeg: File): MediaIndex? {
        val p = ProcessBuilder(ffmpeg.path, "-hide_banner", "-nostdin", "-i", file.path)
            .redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        return parse(text)
    }

    fun parse(text: String): MediaIndex? {
        val (h, m, s) = DURATION.find(text)?.destructured ?: return null
        val audio = AUDIO.findAll(text).map {
            val (lang, codec, layout, rest) = it.destructured
            val channels = when {
                layout.startsWith("mono") -> 1
                layout.startsWith("stereo") -> 2
                else -> Regex("""(\d)\.(\d)""").find(layout)?.let { l -> l.groupValues[1].toInt() + l.groupValues[2].toInt() }
                    ?: Regex("""(\d+) channels""").find(layout)?.groupValues?.get(1)?.toInt() ?: 2
            }
            AudioTrack(codec, lang.ifEmpty { "und" }, channels, "(default)" in rest)
        }.toList()
        return MediaIndex(h.toInt() * 3600 + m.toInt() * 60 + s.toDouble(),
            VIDEO.find(text)?.groupValues?.get(1).orEmpty(), audio, DoubleArray(0))
    }
}
