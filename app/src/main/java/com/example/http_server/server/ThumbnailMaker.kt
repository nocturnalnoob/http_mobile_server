package com.example.http_server.server

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Makes JPEG preview frames for video files so the StreamDeck TV app can show
 * real artwork on its cards (`GET /thumb?path=<rel>&w=480`).
 *
 * Uses Android's MediaMetadataRetriever first (no extra process), then the
 * bundled ffmpeg for containers/codecs the platform extractor can't open
 * (e.g. some MKV/HEVC files). Results are cached on disk keyed by
 * path + mtime + width, so each frame is decoded only once.
 */
class ThumbnailMaker(
    context: Context,
    private val ffmpeg: File? = null,
    private val logger: (String) -> Unit = {},
) {
    private val cacheDir = File(context.cacheDir, "thumbs").apply { mkdirs() }

    /** Returns a cached or freshly made JPEG, or null when no frame could be read. */
    fun thumbnail(video: File, width: Int): File? {
        val w = width.coerceIn(160, 960)
        val name = key(video, w)
        val out = File(cacheDir, "$name.jpg")
        if (out.isFile && out.length() > 0) return out

        // the TV and this app's own screen often want the same picture at the same time
        synchronized(LOCKS[(name.hashCode() and 0xFF) % LOCKS.size]) {
            if (out.isFile && out.length() > 0) return out   // made while we waited
            if (!GATE.tryAcquire(20, TimeUnit.SECONDS)) return null
            try {
                val tmp = File(cacheDir, out.name + ".tmp")
                val ok = fromRetriever(video, w, tmp) || fromFfmpeg(video, w, tmp)
                if (!ok || !tmp.isFile || tmp.length() == 0L) {
                    tmp.delete()
                    return null
                }
                tmp.renameTo(out)
                trimCache()
                return out
            } finally {
                GATE.release()
            }
        }
    }

    private fun fromRetriever(video: File, w: Int, dest: File): Boolean {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(video.absolutePath)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val atUs = pickTimeMs(durMs) * 1000
            val vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val h = if (vw > 0 && vh > 0) (w.toLong() * vh / vw).toInt().coerceAtLeast(1) else w * 9 / 16
            val bmp: Bitmap = (if (Build.VERSION.SDK_INT >= 27) {
                mmr.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            } else {
                mmr.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.let { Bitmap.createScaledBitmap(it, w, h, true) }
            }) ?: return false
            FileOutputStream(dest).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp.recycle()
            true
        } catch (e: Exception) {
            logger("Thumb (retriever) failed for ${video.name}: ${e.message}")
            false
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun fromFfmpeg(video: File, w: Int, dest: File): Boolean {
        val bin = ffmpeg ?: return false
        if (!bin.canExecute()) return false
        return try {
            val args = listOf(
                bin.absolutePath, "-hide_banner", "-loglevel", "error", "-nostdin",
                "-ss", "120", "-i", video.absolutePath,
                "-frames:v", "1", "-vf", "scale=$w:-2", "-q:v", "4",
                "-f", "image2", "-y", dest.absolutePath,
            )
            val p = ProcessBuilder(args).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readText()
            if (!p.waitFor(25, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return false
            }
            p.exitValue() == 0 && dest.length() > 0
        } catch (e: Exception) {
            logger("Thumb (ffmpeg) failed for ${video.name}: ${e.message}")
            false
        }
    }

    /** ~10% in skips studio logos and black intros, capped so long files stay fast to seek. */
    private fun pickTimeMs(durMs: Long): Long =
        if (durMs <= 0) 60_000L else (durMs / 10).coerceIn(2_000L, 300_000L)

    private fun key(video: File, w: Int): String {
        val raw = "${video.absolutePath}|${video.lastModified()}|${video.length()}|$w"
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Keeps the cache under ~80 MB by deleting the oldest frames. */
    private fun trimCache() {
        val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        val limit = 80L * 1024 * 1024
        if (total <= limit) return
        for (f in files.sortedBy { it.lastModified() }) {
            total -= f.length()
            f.delete()
            if (total <= limit * 3 / 4) break
        }
    }

    private companion object {
        /** A TV home screen asks for a whole row at once; decoding is heavy work for a phone. */
        val GATE = Semaphore(2)
        val LOCKS = Array(16) { Any() }
    }
}
