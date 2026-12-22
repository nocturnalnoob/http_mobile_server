package com.example.http_server.util

import java.util.Locale

object MimeTypes {

    private val MIME_BY_EXTENSION = mapOf(
        // Video
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
        "flv" to "video/x-flv",
        "wmv" to "video/x-ms-wmv",
        "mpeg" to "video/mpeg",
        "mpg" to "video/mpeg",
        "3gp" to "video/3gpp",
        "ts" to "video/mp2t",
        // Audio
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "wav" to "audio/wav",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/opus",
        "wma" to "audio/x-ms-wma",
        // Images
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "bmp" to "image/bmp",
        "svg" to "image/svg+xml",
        "heic" to "image/heic",
        // Documents / text
        "pdf" to "application/pdf",
        "txt" to "text/plain; charset=utf-8",
        "log" to "text/plain; charset=utf-8",
        "md" to "text/markdown; charset=utf-8",
        "json" to "application/json; charset=utf-8",
        "xml" to "application/xml; charset=utf-8",
        "csv" to "text/csv; charset=utf-8",
        "srt" to "text/plain; charset=utf-8",
        "vtt" to "text/vtt; charset=utf-8",
        // Web assets
        "html" to "text/html; charset=utf-8",
        "htm" to "text/html; charset=utf-8",
        "css" to "text/css; charset=utf-8",
        "js" to "application/javascript; charset=utf-8",
        "woff2" to "font/woff2",
        // Archives
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
    )

    fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.US)

    fun forName(name: String): String =
        MIME_BY_EXTENSION[extensionOf(name)] ?: "application/octet-stream"

    fun isVideo(name: String): Boolean = forName(name).startsWith("video/")
    fun isAudio(name: String): Boolean = forName(name).startsWith("audio/")
    fun isImage(name: String): Boolean = forName(name).startsWith("image/")

    fun category(name: String): String = when {
        isVideo(name) -> "video"
        isAudio(name) -> "audio"
        isImage(name) -> "image"
        forName(name) == "application/pdf" -> "pdf"
        forName(name).startsWith("text/") -> "text"
        else -> "file"
    }
}
