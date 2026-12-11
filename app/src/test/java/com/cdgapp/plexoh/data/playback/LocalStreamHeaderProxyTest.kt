package com.cdgapp.plexoh.data.playback

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalStreamHeaderProxyTest {

    @Test
    fun tokenizedLanProxyForwardsHeadersAndRewritesHlsSegments() {
        val upstream = UpstreamFixture()
        val headers = mapOf(
            "Cookie" to "session=private",
            "User-Agent" to "Plexoh test"
        )
        val proxy = LocalStreamHeaderProxy(
            baseHeaders = headers,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            advertisedHost = "127.0.0.1",
            requireAccessToken = true
        )
        val client = OkHttpClient.Builder()
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

        try {
            val playlistUrl = proxy.registerUrl(upstream.playlistUrl, headers)
            assertTrue(Regex("/[a-f0-9]{32}/proxy\\?u=").containsMatchIn(playlistUrl))

            val playlist = client.newCall(Request.Builder().url(playlistUrl).build())
                .execute()
                .use { response ->
                    assertEquals(200, response.code)
                    response.body?.string().orEmpty()
                }
            val segmentUrl = playlist.lineSequence().firstOrNull { it.startsWith("http://") }
            assertNotNull(segmentUrl)

            val segment = client.newCall(Request.Builder().url(segmentUrl!!).build())
                .execute()
                .use { response ->
                    assertEquals(200, response.code)
                    response.body?.string().orEmpty()
                }

            assertEquals("segment-data", segment)
            upstream.awaitRequests()
            assertEquals(listOf("/playlist.m3u8", "/segment.ts"), upstream.paths)
            assertEquals(listOf("session=private", "session=private"), upstream.cookies)
            upstream.assertHealthy()
        } finally {
            proxy.close()
            upstream.close()
        }
    }

    private class UpstreamFixture : AutoCloseable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val requests = mutableListOf<Pair<String, String?>>()
        private var serverError: Throwable? = null
        val playlistUrl = "http://127.0.0.1:${server.localPort}/playlist.m3u8"
        private val thread = Thread(::serveRequests, "local-stream-proxy-test-upstream").apply {
            isDaemon = true
            start()
        }

        val paths: List<String>
            get() = synchronized(requests) { requests.map { it.first } }

        val cookies: List<String?>
            get() = synchronized(requests) { requests.map { it.second } }

        private fun serveRequests() {
            try {
                repeat(2) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = BufferedReader(
                            InputStreamReader(socket.getInputStream(), Charsets.UTF_8)
                        )
                        val requestPath = reader.readLine()
                            ?.split(' ')
                            ?.getOrNull(1)
                            .orEmpty()
                        var cookie: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) break
                            if (line.startsWith("Cookie:", ignoreCase = true)) {
                                cookie = line.substringAfter(':').trim()
                            }
                        }
                        synchronized(requests) { requests += requestPath to cookie }

                        val (contentType, body) = if (requestPath == "/playlist.m3u8") {
                            "application/vnd.apple.mpegurl" to
                                "#EXTM3U\n#EXTINF:1,\nsegment.ts\n#EXT-X-ENDLIST\n"
                        } else {
                            "video/mp2t" to "segment-data"
                        }
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val output = socket.getOutputStream()
                        output.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: $contentType\r\n" +
                                    "Content-Length: ${bytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.US_ASCII)
                        )
                        output.write(bytes)
                        output.flush()
                    }
                }
            } catch (error: Throwable) {
                serverError = error
            }
        }

        fun awaitRequests() {
            thread.join(5_000)
            assertTrue("Upstream fixture did not finish", !thread.isAlive)
        }

        fun assertHealthy() {
            serverError?.let { throw AssertionError("Upstream fixture failed", it) }
        }

        override fun close() {
            server.close()
            thread.join(1_000)
        }
    }
}
