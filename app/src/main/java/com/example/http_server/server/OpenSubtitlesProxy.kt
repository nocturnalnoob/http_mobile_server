package com.example.http_server.server

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ProxyHttpResponse(
    val statusCode: Int,
    val contentType: String,
    val body: String,
)

data class UpstreamHttpResponse(
    val statusCode: Int,
    val body: String,
)

interface OpenSubtitlesHttpClient {
    fun get(url: String, headers: Map<String, String>): UpstreamHttpResponse
    fun post(url: String, headers: Map<String, String>, body: String): UpstreamHttpResponse
}

class HttpUrlConnectionOpenSubtitlesClient : OpenSubtitlesHttpClient {
    override fun get(url: String, headers: Map<String, String>): UpstreamHttpResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
        return connection.readResponse()
    }

    override fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): UpstreamHttpResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
        connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        return connection.readResponse()
    }

    private fun HttpURLConnection.readResponse(): UpstreamHttpResponse {
        val code = responseCode
        val stream = if (code in 200..299) inputStream else (errorStream ?: inputStream)
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        disconnect()
        return UpstreamHttpResponse(code, text)
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 20_000
    }
}

class OpenSubtitlesProxy(
    private val client: OpenSubtitlesHttpClient = HttpUrlConnectionOpenSubtitlesClient(),
    private val logger: (String) -> Unit = {},
    private val ownKey: () -> String = { "" },
) {
    private val osHeaders
        get() = mapOf(
            "Api-Key" to ownKey().ifBlank { OS_API_KEY },
            "User-Agent" to OS_USER_AGENT,
        )

    fun search(query: String, languages: String): ProxyHttpResponse {
        if (query.isBlank()) {
            return jsonError(400, "Missing query")
        }

        return runCatching {
            // Query params MUST be in alphabetical order: the API 301-redirects to
            // its canonical URL otherwise, and some HTTP clients drop the Api-Key
            // header when following the redirect, which turns into a 403.
            val url = buildString {
                append(OS_BASE)
                append("/subtitles?")
                if (languages.isNotBlank()) {
                    append("languages=")
                    append(URLEncoder.encode(languages, "UTF-8"))
                    append("&")
                }
                append("query=")
                append(URLEncoder.encode(query, "UTF-8"))
            }

            logger("OpenSubtitles search: $query")
            logger("OpenSubtitles request: GET /subtitles")

            val response = client.get(
                url = url,
                headers = osHeaders + ("Accept" to "application/json"),
            )

            logger("OpenSubtitles search status: ${response.statusCode} (${response.body.length} bytes)")
            ProxyHttpResponse(
                statusCode = response.statusCode,
                contentType = "application/json",
                body = response.body,
            )
        }.getOrElse { error ->
            logger("OpenSubtitles search failed: ${error.message ?: error.javaClass.simpleName}")
            jsonError(502, "OpenSubtitles search failed: ${error.message ?: "network error"}")
        }
    }

    fun download(fileIdRaw: String): ProxyHttpResponse {
        val fileId = fileIdRaw.toLongOrNull()
            ?: return jsonError(400, "Missing or invalid file_id")

        return runCatching {
            logger("OpenSubtitles download: file_id=$fileId")
            logger("OpenSubtitles request: POST /download")

            val requestBody = JSONObject().put("file_id", fileId).toString()
            val linkResponse = client.post(
                url = "$OS_BASE/download",
                headers = osHeaders + mapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json",
                ),
                body = requestBody,
            )

            logger("OpenSubtitles download status: ${linkResponse.statusCode} (${linkResponse.body.length} bytes)")
            if (linkResponse.statusCode !in 200..299) {
                return@runCatching ProxyHttpResponse(
                    statusCode = linkResponse.statusCode,
                    contentType = "application/json",
                    body = linkResponse.body,
                )
            }

            val link = JSONObject(linkResponse.body).optString("link", "")
            if (link.isBlank()) {
                logger("OpenSubtitles download failed: no link in response")
                return@runCatching jsonError(502, "OpenSubtitles returned no link")
            }

            logger("OpenSubtitles request: GET subtitle file")
            val fileResponse = client.get(
                url = link,
                headers = mapOf("User-Agent" to OS_USER_AGENT),
            )
            logger("OpenSubtitles file status: ${fileResponse.statusCode} (${fileResponse.body.length} bytes)")

            if (fileResponse.statusCode !in 200..299) {
                jsonError(502, "Could not fetch subtitle file")
            } else {
                ProxyHttpResponse(
                    statusCode = 200,
                    contentType = "text/plain; charset=utf-8",
                    body = fileResponse.body,
                )
            }
        }.getOrElse { error ->
            logger("OpenSubtitles download failed: ${error.message ?: error.javaClass.simpleName}")
            jsonError(502, "OpenSubtitles download failed: ${error.message ?: "network error"}")
        }
    }

    private fun jsonError(statusCode: Int, message: String): ProxyHttpResponse =
        ProxyHttpResponse(
            statusCode = statusCode,
            contentType = "application/json; charset=utf-8",
            body = JSONObject().put("error", message).toString(),
        )

    private companion object {
        const val OS_BASE = "https://api.opensubtitles.com/api/v1"
        const val OS_API_KEY = "W5KBCcJTJ4pg4nW8qzgiszqYtQrNHbuI"
        const val OS_USER_AGENT = "StreamDeck v1.0"
    }
}
