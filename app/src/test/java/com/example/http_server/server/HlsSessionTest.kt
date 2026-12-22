package com.example.http_server.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import kotlin.math.abs

/**
 * Runs the converter for real, with the ffmpeg installed on this computer.
 * Skipped unless STREAMDECK_TEST_FILMS lists videos of two minutes or more,
 * separated by colons. Include one with B-frames: most real films have them.
 */
@RunWith(Parameterized::class)
class HlsSessionTest(private val film: File?) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun films(): List<File?> =
            System.getenv("STREAMDECK_TEST_FILMS")?.split(':')?.map(::File) ?: listOf(null)
    }

    private val ffmpeg = File("/usr/bin/ffmpeg")
    private val dir = File(System.getProperty("java.io.tmpdir"), "hls-test-${System.nanoTime()}")
    private val log = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var index: MediaIndex
    private lateinit var session: HlsSession
    private val crashes = java.util.Collections.synchronizedList(mutableListOf<Throwable>())

    @Before fun open() {
        // an exception nobody catches is only printed here, but closes the app on a phone
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        assumeTrue(film?.exists() == true && ffmpeg.canExecute())
        index = MediaIndex.read(film!!, ffmpeg)!!
        session = HlsSession(ffmpeg, film, index, 0, dir) { log += it }
    }

    @After fun close() {
        if (::session.isInitialized) session.close()
        Thread.sleep(150)
        Thread.setDefaultUncaughtExceptionHandler(null)
        assertEquals("would crash the phone app", emptyList<Throwable>(), crashes.toList())
    }

    private fun probe(vararg args: String): String =
        ProcessBuilder(listOf("ffprobe", "-v", "error") + args).redirectErrorStream(true).start()
            .inputStream.bufferedReader().readText()

    /** First and last timestamps of one stream ("v" or "a") in a segment. */
    private fun times(f: File, stream: String): List<Double> =
        probe("-select_streams", stream, "-show_entries", "packet=pts_time", "-of", "csv=p=0", f.path)
            .lines().mapNotNull { it.trim(',', ' ').toDoubleOrNull() }.sorted()

    private fun starts() = log.toList().count { it.startsWith("Convert: ") && " from " in it }

    @Test fun readsTheFilmIndex() {
        val real = probe("-show_entries", "format=duration", "-of", "csv=p=0", film!!.path).trim().toDouble()
        assertEquals(real, index.duration, 0.1)
        assertTrue("has audio", index.audio.isNotEmpty())
        assertTrue("has keyframes", index.keyframes.size > 5)
    }

    /** MP4 keyframe times, for plain, B-frame and delayed video, must match ffprobe. */
    @Test fun readsMp4Keyframes() {
        dir.mkdirs()
        for (options in listOf("-bf 0 -g 37", "-bf 3 -g 60", "-bf 2 -g 50 -output_ts_offset 1.5", "-bf 3 -g 60 -video_track_timescale 90000 -use_editlist 0")) {
            val f = File(dir, "k.mp4")
            val made = ProcessBuilder(
                listOf("ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=160x90:r=24000/1001:d=20", "-c:v", "libx264") +
                    options.split(' ') + f.path,
            ).inheritIO().start().waitFor()
            assertEquals(0, made)
            val real = probe("-select_streams", "v", "-show_entries", "packet=pts_time,flags", "-of", "csv=p=0", f.path)
                .lines().filter { ",K" in it }.map { it.substringBefore(',').toDouble() }
            val read = Mp4Keyframes.read(f).toList()
            assertEquals(options, real.size, read.size)
            real.zip(read).forEach { (a, b) -> assertEquals(options, a, b, 0.002) }
        }
    }

    @Test fun playlistCoversTheWholeFilm() {
        val lines = session.playlist().lines()
        val total = lines.filter { it.startsWith("#EXTINF:") }.sumOf { it.substring(8).trimEnd(',').toDouble() }
        assertEquals(index.duration, total, 0.1)
        assertTrue(lines.contains("#EXT-X-ENDLIST"))
        assertEquals(session.starts.size, lines.count { it.endsWith(".ts") })
    }

    /** One millisecond off and the TV lands a whole segment away. */
    @Test fun jumpPointsMatchThePlaylistToTheMillisecond() {
        var at = 0L
        val listed = session.playlist().lines().filter { it.startsWith("#EXTINF:") }.map {
            at.also { _ -> at += it.substring(8).trimEnd(',').replace(".", "").toLong() }
        }
        val points = session.jumpPoints()
        assertEquals(index.keyframes.size, points.size)
        assertTrue("every segment start can be asked for", points.containsAll(listed))
        assertEquals(points.sorted(), points)
    }

    @Test fun segmentsJoinWithoutGapsAndKeepFilmTime() {
        var audioEnd: Double? = null
        for (n in 0..7) {
            val f = session.segment(n)
            assertNotNull("segment $n; $log", f)
            val v = times(f!!, "v")
            val a = times(f, "a")
            assertEquals("video start of $n", session.starts[n], v.first(), 0.1)
            audioEnd?.let { assertEquals("audio join at $n", 0.032, a.first() - it, 0.004) }
            audioEnd = a.last()
        }
        assertEquals("one ffmpeg run", 1, starts())
    }

    /** Checked on the raw packets, because ffprobe repairs what a TV would not. */
    @Test fun everySegmentBeginsWithTablesAndItsOwnKeyframe() {
        val far = session.segmentAt(index.duration * 0.7)
        for (n in listOf(0, 1, 2, 3, far, far + 1, 5)) {
            val bytes = session.segment(n)!!.readBytes()
            assertEquals(0, bytes.size % TsPacket.SIZE)
            val packets = bytes.toList().chunked(TsPacket.SIZE).map { it.toByteArray() }
            assertEquals("segment $n", listOf(0, 0x1000), packets.take(2).map(TsPacket::pid))
            val picture = packets.first { TsPacket.pid(it) == TsPacket.VIDEO }
            assertTrue("segment $n opens on a keyframe", TsPacket.isKeyframe(picture))
            assertEquals("segment $n", session.starts[n], TsPacket.pts(picture)!!, 0.1)
        }
    }

    @Test fun jumpStartsAtTheRightPlaceWithAudioAlongside() {
        session.segment(0)
        val n = session.segmentAt(index.duration / 2)
        val f = session.segment(n)!!
        val v = times(f, "v").first()
        val a = times(f, "a").first()
        assertEquals(session.starts[n], v, 0.1)
        assertTrue("audio $a starts with video $v", abs(a - v) < 0.1)
        assertNotNull(session.segment(n + 1))
        assertEquals("restarted once", 2, starts())
    }

    @Test fun resumingIsNotDisturbedByTheOpeningSegments() {
        val n = session.segmentAt(index.duration * 0.7)
        session.prepare(index.duration * 0.7)
        assertNotNull(session.segment(0))          // what a player loads before it jumps
        assertNotNull(session.segment(1))
        assertNotNull(session.segment(n))
        assertEquals("$log", 2, starts())          // resume point + opening, no restarts
        assertEquals(session.starts[1], times(session.segment(1)!!, "v").first(), 0.1)
    }

    /**
     * When the viewer jumps, the TV drops the request it was waiting for, but the
     * server cannot see that. The old request must not take the converter back.
     */
    @Test fun anOldRequestDoesNotFightTheNewOne() {
        val count = session.starts.size
        val asked = listOf(3, count / 2, count - 4, 5, count / 3)
        val results = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
        val threads = asked.map { n ->
            Thread { results[n] = session.segment(n) != null }.also { it.start(); Thread.sleep(40) }
        }
        val began = System.nanoTime()
        threads.last().join(8_000)
        val ms = (System.nanoTime() - began) / 1_000_000
        assertEquals("newest request answered (after $ms ms, ${starts()} starts)", true, results[asked.last()])
        assertTrue("one start per jump, not ${starts()}", starts() <= asked.size)
        threads.forEach { it.join(1_000) }
        assertTrue("old requests do not hang around", threads.none { it.isAlive })
    }

    @Test fun choosesWhenToConvert() {
        fun film(vararg a: AudioTrack, video: String = "h264") = MediaIndex(10.0, video, a.toList(), DoubleArray(0))
        val dts = AudioTrack("dts", "eng", 6, true)
        assertTrue(film(dts).needsConversion)
        assertTrue(film(dts, AudioTrack("ac3", "eng", 2, false)).needsConversion)   // commentary
        assertTrue(film(dts, AudioTrack("ac3", "hin", 6, false)).needsConversion)
        assertEquals(false, film(dts, AudioTrack("ac3", "eng", 6, false)).needsConversion)
        assertEquals(false, film(AudioTrack("aac", "eng", 2, true)).needsConversion)
        assertEquals(false, film(AudioTrack("opus", "eng", 2, true), video = "V_VP9").needsConversion)
    }

    @Test fun lastSegmentIsDelivered() {
        val f = session.segment(session.starts.size - 1)
        assertNotNull("$log", f)
        assertTrue(times(f!!, "v").last() > index.duration - 1.5)
    }

    @Test fun pausesWhenFarEnoughAhead() {
        session.segment(0)
        fun made() = dir.listFiles()!!.count { it.extension == "ts" }
        var last = -1
        while (made() != last) { last = made(); Thread.sleep(1500) }
        val ahead = session.starts[last.coerceAtMost(session.starts.size - 1)]
        assertTrue("stopped at $ahead s", ahead in 15.0..110.0)
        assertEquals(1, starts())
        // reading on wakes it up again without a restart
        assertNotNull(session.segment(last))
        assertEquals(1, starts())
    }
}
