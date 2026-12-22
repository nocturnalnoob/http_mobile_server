package com.example.http_server.server

import android.content.res.AssetManager
import com.example.http_server.util.MimeTypes
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Lightweight embedded HTTP server (NanoHTTPD) that exposes the device file system over the local
 * network. It serves a small single-page web UI from app assets, a JSON directory-listing API, and
 * a raw file endpoint that supports HTTP Range requests so video/audio can be seeked while playing.
 */
class HttpFileServer(
    port: Int,
    private val rootDir: File,
    private val assets: AssetManager,
    private val openSubtitlesProxy: OpenSubtitlesProxy = OpenSubtitlesProxy(logger = ServerState::log),
    private val audioFixer: AudioFixer? = null,
    private val thumbnailer: ThumbnailMaker? = null,
    private val onRequest: () -> Unit = {},
) : NanoHTTPD(port) {

    private val canonicalRoot: File = rootDir.canonicalFile

    override fun serve(session: IHTTPSession): Response {
        val isOpenSubtitles = session.uri.startsWith("/os/")
        onRequest()
        return try {
            when {
                session.uri == "/api/list" -> handleList(session)
                session.uri == "/raw" -> handleRaw(session)
                session.uri == "/api/info" -> handleInfo()
                session.uri == "/ping" -> handlePing()
                session.uri == "/thumb" -> handleThumb(session)
                session.uri == "/fix" -> handleFix(session)
                session.uri.startsWith("/fixhls/") -> handleFixHls(session)
                isOpenSubtitles -> handleOpenSubtitles(session)
                else -> handleStatic(session)
            }
        } catch (e: Exception) {
            ServerState.log("Error: ${e.message}")
            val response = errorResponse(Response.Status.INTERNAL_ERROR, "Internal error: ${e.message}")
            // CORS must be present even on failures for /os/* so the TV app can read the error.
            if (isOpenSubtitles) addCors(response) else response
        }
    }

    // region: directory listing API

    private fun handleList(session: IHTTPSession): Response {
        val relPath = session.parameters["path"]?.firstOrNull().orEmpty()
        val target = resolveSafe(relPath)
            ?: return errorResponse(Response.Status.FORBIDDEN, "Access denied")

        if (!target.exists()) {
            return errorResponse(Response.Status.NOT_FOUND, "Not found")
        }
        if (!target.isDirectory) {
            return errorResponse(Response.Status.BAD_REQUEST, "Not a directory")
        }

        ServerState.log("Browse: /${relPathOf(target)}")

        val entries = JSONArray()
        val children = target.listFiles()
            ?.filter { it.canRead() && !it.isHidden }
            ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            ?: emptyList()

        for (child in children) {
            val entry = JSONObject().apply {
                put("name", child.name)
                put("path", relPathOf(child))
                put("isDir", child.isDirectory)
                put("size", if (child.isDirectory) 0L else child.length())
                put("modified", child.lastModified())
                if (!child.isDirectory) {
                    put("mime", MimeTypes.forName(child.name))
                    put("kind", MimeTypes.category(child.name))
                }
            }
            entries.put(entry)
        }

        val payload = JSONObject().apply {
            put("path", relPathOf(target))
            put("name", if (target == canonicalRoot) "Home" else target.name)
            put("isRoot", target == canonicalRoot)
            put("entries", entries)
        }

        return jsonResponse(payload.toString())
    }

    private fun handleInfo(): Response {
        val payload = JSONObject().apply {
            put("name", "Android File Server")
            put("root", canonicalRoot.absolutePath)
        }
        return jsonResponse(payload.toString())
    }

    /**
     * Capability probe for the StreamDeck TV app. ffmpeg=true advertises that
     * this server can convert unsupported audio tracks itself via /fix.
     */
    private fun handlePing(): Response {
        val payload = JSONObject().apply {
            put("ok", true)
            put("name", "Android File Server")
            put("ffmpeg", audioFixer?.available == true)
            put("thumbs", thumbnailer != null)
            put("vod", audioFixer?.available == true)
        }
        return addCors(jsonResponse(payload.toString()))
    }

    /**
     * JPEG preview frame for a video (`/thumb?path=<rel>&w=480`) - the TV app
     * uses it as card artwork. Cached on disk, so repeat requests are instant.
     */
    private fun handleThumb(session: IHTTPSession): Response {
        val maker = thumbnailer
            ?: return addCors(errorResponse(Response.Status.NOT_FOUND, "thumbnails disabled"))
        val relPath = session.parameters["path"]?.firstOrNull().orEmpty()
        val file = resolveSafe(relPath)
            ?: return addCors(errorResponse(Response.Status.FORBIDDEN, "Access denied"))
        if (!file.isFile || MimeTypes.category(file.name) != "video") {
            return addCors(errorResponse(Response.Status.NOT_FOUND, "Not a video"))
        }
        val width = session.parameters["w"]?.firstOrNull()?.toIntOrNull() ?: 480
        val jpg = maker.thumbnail(file, width)
            ?: return addCors(errorResponse(Response.Status.NOT_FOUND, "No frame"))
        val response = newFixedLengthResponse(
            Response.Status.OK, "image/jpeg", FileInputStream(jpg), jpg.length(),
        )
        response.addHeader("Cache-Control", "max-age=604800")
        return addCors(response)
    }

    /**
     * Streams a video with its audio converted to AAC (video copied) using the
     * bundled ffmpeg. Accepts `path=<rel>` or `src=<url>`; same-device /raw
     * urls are mapped back to the local file so ffmpeg reads from disk.
     */
    private fun handleFix(session: IHTTPSession): Response {
        val fixer = audioFixer
        if (fixer == null || !fixer.available) {
            return addCors(errorResponse(Response.Status.INTERNAL_ERROR, "ffmpeg is not available"))
        }
        val t = session.parameters["t"]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
        val pathParam = session.parameters["path"]?.firstOrNull()
        val src = session.parameters["src"]?.firstOrNull()

        val input: String = when {
            !pathParam.isNullOrBlank() -> resolveSafe(pathParam)?.absolutePath
            !src.isNullOrBlank() -> {
                val rel = Regex("""/raw\?path=([^&]+)""").find(src)?.let {
                    java.net.URLDecoder.decode(it.groupValues[1], "UTF-8")
                }
                val local = rel?.let { resolveSafe(it) }
                when {
                    local != null && local.exists() -> local.absolutePath
                    src.startsWith("http://") || src.startsWith("https://") -> src
                    else -> null
                }
            }
            else -> null
        } ?: return addCors(errorResponse(Response.Status.BAD_REQUEST, "need path= or src="))

        if (session.parameters["vod"]?.firstOrNull() == "1" && File(input).isFile) {
            return addCors(handleVod(session, fixer, File(input), t))
        }
        ServerState.log("AudioFix: ${File(input).name} @ ${t.toInt()}s")

        // Samsung AVPlay cannot open an endless chunked MP4; it gets a live
        // HLS playlist instead. Browsers keep the fragmented-MP4 pipe.
        if (session.parameters["fmt"]?.firstOrNull() == "hls") {
            if (!fixer.startHls(input, t)) {
                return addCors(errorResponse(Response.Status.INTERNAL_ERROR, "audio conversion failed to start"))
            }
            return addCors(jsonResponse(JSONObject().put("playlist", "/fixhls/index.m3u8").toString()))
        }
        val response = newChunkedResponse(Response.Status.OK, "video/mp4", fixer.stream(input, t))
        return addCors(response)
    }

    /**
     * `vod=1`: a complete, seekable version of a film on this phone. With
     * `auto=1` the film is only converted if the TV needs it; otherwise the
     * answer is `{"direct":true}` and the TV plays the original.
     */
    private fun handleVod(session: IHTTPSession, fixer: AudioFixer, file: File, t: Double): Response {
        val index = fixer.index(file)
            ?: return errorResponse(Response.Status.INTERNAL_ERROR, "cannot read this video")
        val track = session.parameters["a"]?.firstOrNull()?.toIntOrNull()?.takeIf { it in index.audio.indices }
            ?: index.mainTrack
        if (session.parameters["auto"]?.firstOrNull() == "1" && !index.needsConversion) {
            return jsonResponse(JSONObject().put("direct", true)
                .put("keyframes", jumps(index.keyframes.map { ((it - 0.02) * 1000).toLong().coerceAtLeast(0) })).toString())
        }
        // without a keyframe index the film cannot be cut at known times
        if (index.keyframes.size < 2) return jsonResponse(JSONObject().put("live", true).put("duration", index.duration).toString())
        val open = fixer.open(file, track, t)
            ?: return errorResponse(Response.Status.INTERNAL_ERROR, "no audio to convert")
        val tracks = JSONArray()
        index.audio.forEach {
            tracks.put(JSONObject().put("codec", it.codec).put("language", it.language).put("channels", it.channels))
        }
        return jsonResponse(
            JSONObject().put("playlist", "/fixhls/${open.id}/index.m3u8").put("vod", true)
                .put("duration", index.duration).put("track", track).put("tracks", tracks)
                .put("keyframes", jumps(open.session.jumpPoints())).toString(),
        )
    }

    /**
     * The places (seconds) a TV can jump to. Samsung's player always moves on to the
     * next keyframe, up to 10 s too far, so the TV app asks for the nearest itself.
     */
    private fun jumps(ms: List<Long>) = JSONArray().apply {
        var last = -1000L
        for (t in ms) if (t - last >= 1000) {
            put(t / 1000.0)
            last = t
        }
    }

    /** `/fixhls/<session>/index.m3u8` and `/fixhls/<session>/<n>.ts`. */
    private fun handleVodFile(id: String, name: String, fixer: AudioFixer): Response {
        val open = fixer.current?.takeIf { it.id == id }
            ?: return errorResponse(Response.Status.NOT_FOUND, "conversion has ended")
        val session = open.session
        ServerState.playing(open.source, open.sound)
        if (name == "index.m3u8") {
            return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", session.playlist())
        }
        val file = name.removeSuffix(".ts").toIntOrNull()?.let { session.segment(it) }
            ?: return errorResponse(Response.Status.NOT_FOUND, "segment not available")
        return newFixedLengthResponse(Response.Status.OK, "video/mp2t", FileInputStream(file), file.length())
    }

    /** Serves the live HLS playlist/segments produced by the audio fixer. */
    private fun handleFixHls(session: IHTTPSession): Response {
        val fixer = audioFixer
            ?: return addCors(errorResponse(Response.Status.NOT_FOUND, "no conversion session"))
        val name = session.uri.removePrefix("/fixhls/")
        val parts = name.split('/')
        if (parts.size == 2) return addCors(handleVodFile(parts[0], parts[1], fixer))
        if (name.isBlank() || name.contains("..") || name.contains('/')) {
            return addCors(errorResponse(Response.Status.FORBIDDEN, "Access denied"))
        }
        val file = File(fixer.hlsDir, name)
        if (!file.exists() || !file.isFile) {
            return addCors(errorResponse(Response.Status.NOT_FOUND, "not found"))
        }
        val mime = if (name.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "video/mp2t"
        val response = newFixedLengthResponse(
            Response.Status.OK, mime, FileInputStream(file), file.length(),
        )
        response.addHeader("Cache-Control", "no-store")
        return addCors(response)
    }

    // endregion

    // region: OpenSubtitles proxy

    /**
     * Proxies OpenSubtitles API calls so the API key stays server-side and the mandatory
     * User-Agent header is always sent (the Tizen/Samsung TV app gets 403-blocked otherwise).
     * Every response, including errors and the OPTIONS preflight, carries permissive CORS headers.
     */
    private fun handleOpenSubtitles(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return addCors(newFixedLengthResponse(Response.Status.OK, "text/plain", ""))
        }
        return when (session.uri) {
            "/os/search" -> addCors(handleOsSearch(session))
            "/os/download" -> addCors(handleOsDownload(session))
            else -> addCors(errorResponse(Response.Status.NOT_FOUND, "Unknown OpenSubtitles route"))
        }
    }

    private fun handleOsSearch(session: IHTTPSession): Response {
        val query = session.parameters["query"]?.firstOrNull().orEmpty()
        val languages = session.parameters["languages"]?.firstOrNull().orEmpty()
        return openSubtitlesProxy.search(query, languages).toNanoResponse()
    }

    private fun handleOsDownload(session: IHTTPSession): Response {
        val fileIdRaw = session.parameters["file_id"]?.firstOrNull().orEmpty()
        return openSubtitlesProxy.download(fileIdRaw).toNanoResponse()
    }

    private fun statusOf(httpCode: Int): Response.IStatus {
        Response.Status.values().firstOrNull { it.requestStatus == httpCode }?.let { return it }
        return object : Response.IStatus {
            override fun getDescription(): String = "$httpCode Status"
            override fun getRequestStatus(): Int = httpCode
        }
    }

    private fun addCors(response: Response): Response {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "*")
        return response
    }

    private fun ProxyHttpResponse.toNanoResponse(): Response =
        newFixedLengthResponse(statusOf(statusCode), contentType, body)

    // endregion

    // region: raw file streaming with HTTP Range support

    /**
     * A film can be one single long request, so reading it also counts as activity.
     * With [playing] it is shown as the film being watched, once more has been read
     * than a TV needs just to look at the file.
     */
    private fun fileStream(file: File, playing: Boolean) = object : FileInputStream(file) {
        private var total = 0L

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            onRequest()
            val n = super.read(b, off, len)
            if (n > 0) total += n
            if (playing && total > 3_000_000) ServerState.playing(file, null)
            return n
        }
    }

    private fun handleRaw(session: IHTTPSession): Response {
        val relPath = session.parameters["path"]?.firstOrNull().orEmpty()
        val file = resolveSafe(relPath)
            ?: return errorResponse(Response.Status.FORBIDDEN, "Access denied")

        if (!file.exists() || file.isDirectory || !file.canRead()) {
            return errorResponse(Response.Status.NOT_FOUND, "File not found")
        }

        val mime = MimeTypes.forName(file.name)
        val fileLength = file.length()
        val rangeHeader = session.headers["range"]

        // Optional explicit download via ?download=1
        val asAttachment = session.parameters["download"]?.firstOrNull() == "1"
        val film = !asAttachment && MimeTypes.isVideo(file.name)

        if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) {
            ServerState.log("Stream: ${file.name}")
            val response = newFixedLengthResponse(
                Response.Status.OK, mime, fileStream(file, film), fileLength,
            )
            response.addHeader("Accept-Ranges", "bytes")
            if (asAttachment) {
                response.addHeader("Content-Disposition", "attachment; filename=\"${file.name}\"")
            }
            return response
        }

        // Parse "bytes=start-end"
        val spec = rangeHeader.substring("bytes=".length).trim()
        val dashIndex = spec.indexOf('-')
        val startStr = if (dashIndex >= 0) spec.substring(0, dashIndex) else spec
        val endStr = if (dashIndex >= 0) spec.substring(dashIndex + 1) else ""

        var start = startStr.toLongOrNull() ?: 0L
        var end = endStr.toLongOrNull() ?: (fileLength - 1)

        if (start < 0) start = 0
        if (end > fileLength - 1) end = fileLength - 1

        if (start > end || start >= fileLength) {
            val response = newFixedLengthResponse(
                Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "",
            )
            response.addHeader("Content-Range", "bytes */$fileLength")
            return response
        }

        val contentLength = end - start + 1
        ServerState.log("Stream (range): ${file.name} [$start-$end]")

        val stream = boundedStream(file, start, contentLength, film)
        val response = newFixedLengthResponse(
            Response.Status.PARTIAL_CONTENT, mime, stream, contentLength,
        )
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Content-Range", "bytes $start-$end/$fileLength")
        if (asAttachment) {
            response.addHeader("Content-Disposition", "attachment; filename=\"${file.name}\"")
        }
        return response
    }

    /** Returns a stream positioned at [start] that yields at most [length] bytes. */
    private fun boundedStream(file: File, start: Long, length: Long, playing: Boolean): InputStream {
        val raw = fileStream(file, playing)
        var skipped = 0L
        while (skipped < start) {
            val s = raw.skip(start - skipped)
            if (s <= 0) break
            skipped += s
        }
        return object : InputStream() {
            private var remaining = length

            override fun read(): Int {
                if (remaining <= 0) return -1
                val b = raw.read()
                if (b != -1) remaining--
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val toRead = minOf(len.toLong(), remaining).toInt()
                val read = raw.read(b, off, toRead)
                if (read > 0) remaining -= read
                return read
            }

            override fun close() = raw.close()
        }
    }

    // endregion

    // region: static SPA assets

    private fun handleStatic(session: IHTTPSession): Response {
        val path = session.uri.trimStart('/').ifEmpty { "index.html" }
        // Block traversal in asset path.
        if (path.contains("..")) {
            return errorResponse(Response.Status.FORBIDDEN, "Access denied")
        }
        val assetPath = "web/$path"
        return try {
            val stream = assets.open(assetPath)
            val mime = MimeTypes.forName(path)
            newChunkedResponse(Response.Status.OK, mime, stream)
        } catch (e: Exception) {
            // Fallback to index.html so the SPA can handle unknown client-side routes.
            try {
                val stream = assets.open("web/index.html")
                newChunkedResponse(Response.Status.OK, "text/html; charset=utf-8", stream)
            } catch (e2: Exception) {
                errorResponse(Response.Status.NOT_FOUND, "Not found")
            }
        }
    }

    // endregion

    // region: helpers

    /** Resolves a request-relative path against the root, rejecting anything outside the root. */
    private fun resolveSafe(relPath: String): File? {
        val cleaned = relPath.trim().trimStart('/')
        val candidate = if (cleaned.isEmpty()) canonicalRoot else File(canonicalRoot, cleaned)
        val canonical = candidate.canonicalFile
        return if (canonical == canonicalRoot || canonical.path.startsWith(canonicalRoot.path + File.separator)) {
            canonical
        } else {
            null
        }
    }

    private fun relPathOf(file: File): String {
        val rootPath = canonicalRoot.path
        val filePath = file.canonicalFile.path
        return when {
            filePath == rootPath -> ""
            filePath.startsWith(rootPath + File.separator) ->
                filePath.substring(rootPath.length + 1)
            else -> ""
        }
    }

    private fun jsonResponse(body: String): Response {
        val response = newFixedLengthResponse(
            Response.Status.OK, "application/json; charset=utf-8", body,
        )
        response.addHeader("Cache-Control", "no-store")
        return response
    }

    private fun errorResponse(status: Response.Status, message: String): Response {
        val body = JSONObject().put("error", message).toString()
        return newFixedLengthResponse(status, "application/json; charset=utf-8", body)
    }

    // endregion
}
