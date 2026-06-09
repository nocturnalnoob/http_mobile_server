package com.example.http_server.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OpenSubtitlesProxyTest {

    @Test
    fun searchForwardsQueryLanguagesAndRequiredHeaders() {
        val client = FakeOpenSubtitlesClient().apply {
            getResponses += UpstreamHttpResponse(200, """{"data":[]}""")
        }
        val logs = mutableListOf<String>()
        val proxy = OpenSubtitlesProxy(client, logs::add)

        val response = proxy.search("my movie", "en,hi")

        assertEquals(200, response.statusCode)
        assertEquals("application/json", response.contentType)
        assertEquals("""{"data":[]}""", response.body)

        val call = client.calls.single()
        assertEquals("GET", call.method)
        assertEquals(
            "https://api.opensubtitles.com/api/v1/subtitles?query=my+movie&languages=en%2Chi",
            call.url,
        )
        assertEquals("W5KBCcJTJ4pg4nW8qzgiszqYtQrNHbuI", call.headers["Api-Key"])
        assertEquals("StreamDeck v1.0", call.headers["User-Agent"])
        assertEquals("application/json", call.headers["Accept"])
        assertTrue(logs.contains("OpenSubtitles request: GET /subtitles"))
        assertTrue(logs.contains("OpenSubtitles search status: 200 (11 bytes)"))
    }

    @Test
    fun downloadPostsNumericFileIdThenReturnsSubtitleText() {
        val client = FakeOpenSubtitlesClient().apply {
            postResponses += UpstreamHttpResponse(200, """{"link":"https://cdn.example/sub.srt"}""")
            getResponses += UpstreamHttpResponse(200, "1\n00:00:01,000 --> 00:00:02,000\nHello")
        }
        val logs = mutableListOf<String>()
        val proxy = OpenSubtitlesProxy(client, logs::add)

        val response = proxy.download("12345")

        assertEquals(200, response.statusCode)
        assertEquals("text/plain; charset=utf-8", response.contentType)
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\nHello", response.body)

        val post = client.calls[0]
        assertEquals("POST", post.method)
        assertEquals("https://api.opensubtitles.com/api/v1/download", post.url)
        assertEquals("""{"file_id":12345}""", post.body)
        assertEquals("W5KBCcJTJ4pg4nW8qzgiszqYtQrNHbuI", post.headers["Api-Key"])
        assertEquals("StreamDeck v1.0", post.headers["User-Agent"])
        assertEquals("application/json", post.headers["Content-Type"])

        val getSubtitle = client.calls[1]
        assertEquals("GET", getSubtitle.method)
        assertEquals("https://cdn.example/sub.srt", getSubtitle.url)
        assertEquals("StreamDeck v1.0", getSubtitle.headers["User-Agent"])

        assertTrue(logs.contains("OpenSubtitles request: POST /download"))
        assertTrue(logs.contains("OpenSubtitles request: GET subtitle file"))
    }

    @Test
    fun searchNetworkFailureReturnsCorsReadableProxyErrorBody() {
        val client = FakeOpenSubtitlesClient().apply {
            getError = IOException("timeout")
        }
        val logs = mutableListOf<String>()
        val proxy = OpenSubtitlesProxy(client, logs::add)

        val response = proxy.search("movie", "en")

        assertEquals(502, response.statusCode)
        assertEquals("application/json; charset=utf-8", response.contentType)
        assertTrue(response.body.contains("OpenSubtitles search failed"))
        assertTrue(logs.contains("OpenSubtitles search failed: timeout"))
    }

    private data class Call(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val body: String? = null,
    )

    private class FakeOpenSubtitlesClient : OpenSubtitlesHttpClient {
        val calls = mutableListOf<Call>()
        val getResponses = ArrayDeque<UpstreamHttpResponse>()
        val postResponses = ArrayDeque<UpstreamHttpResponse>()
        var getError: IOException? = null

        override fun get(url: String, headers: Map<String, String>): UpstreamHttpResponse {
            calls += Call("GET", url, headers)
            getError?.let { throw it }
            return getResponses.removeFirst()
        }

        override fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
        ): UpstreamHttpResponse {
            calls += Call("POST", url, headers, body)
            return postResponses.removeFirst()
        }
    }
}
