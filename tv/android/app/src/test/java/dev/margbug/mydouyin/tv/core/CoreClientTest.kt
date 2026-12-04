package dev.margbug.mydouyin.tv.core

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class CoreClientTest {
    private val server = MockWebServer()
    private lateinit var client: CoreClient

    @Before
    fun setUp() {
        server.start()
        client = CoreClient(
            CoreEndpoint(apiBaseUrl = server.url("/").toString().trimEnd('/'), token = "t0k3n"),
            reconnectDelayMs = { 10 },
        )
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun everyRequestCarriesTheBearerToken() = runBlocking {
        server.enqueue(json("""{"modes":[{"id":"bili","name":"MyBili","accentColor":"#FB7299","signedIn":true}]}"""))
        val modes = client.modes()
        assertEquals(Mode.BILI, modes.single().id)
        assertTrue(modes.single().signedIn)
        val req = server.takeRequest()
        assertEquals("/api/v1/modes", req.path)
        assertEquals("Bearer t0k3n", req.getHeader("Authorization"))
    }

    @Test
    fun coreRequestsSkipTheSystemProxy() = runBlocking {
        val system = ProxySelector.getDefault()
        // A Wi-Fi or VPN proxy elsewhere cannot reach this device's loopback core (#8).
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI) = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("192.0.2.1", 9)))
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
        })
        try {
            val proxied = CoreClient(CoreEndpoint(apiBaseUrl = server.url("/").toString().trimEnd('/'), token = "t0k3n"))
            server.enqueue(json("""{"modes":[{"id":"bili"}]}"""))
            assertEquals(Mode.BILI, proxied.modes().single().id)
        } finally {
            ProxySelector.setDefault(system)
        }
    }

    @Test
    fun feedSendsChannelCursorAndEncodedFilter() = runBlocking {
        server.enqueue(json("""{"items":[{"source":"tvbox","id":"m1","title":"三体"}],"nextCursor":"2","hasMore":true}"""))
        val page = client.feed(Mode.TVBOX, "movie", "1", linkedMapOf("type" to "科幻", "year" to "2026", "area" to ""))
        assertEquals("三体", page.items.single().title)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/api/v1/modes/tvbox/feed", url.encodedPath)
        assertEquals("movie", url.queryParameter("channel"))
        assertEquals("1", url.queryParameter("cursor"))
        // One URL-encoded k=v&... value; empty values are dropped.
        val filter = url.queryParameter("filter")!!
        assertEquals("type=科幻&year=2026", filter.split('&').joinToString("&") { URLDecoder.decode(it, "UTF-8") })
    }

    @Test
    fun playPostsTheRequestAndParsesTheSession() = runBlocking {
        server.enqueue(json("""{"sessionId":"s1","source":"bili","id":"BV1","streamUrl":"http://127.0.0.1:1/s/x/stream.mpd","streamType":"dash","audioUrl":"http://127.0.0.1:1/a.m4s"}"""))
        val session = client.play(PlayRequest(Mode.BILI, "BV1", episodeIndex = 2))
        assertEquals(StreamType.DASH, session.streamKind)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/v1/play", req.path)
        val sent = CoreJson.decodeFromString(PlayRequest.serializer(), req.body.readUtf8())
        assertEquals(2, sent.episodeIndex)
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/json"))
    }

    @Test
    fun errorsCarryTheContractErrorBody() = runBlocking {
        server.enqueue(json("""{"error":{"code":"need_proxy","message":"需要海外代理","action":"proxy"}}""", 502))
        try {
            client.feed(Mode.TIKTOK, "foryou")
            fail("expected CoreException")
        } catch (e: CoreException) {
            assertEquals(502, e.status)
            assertEquals(ErrorAction.PROXY, e.detail.action)
            assertEquals("需要海外代理", e.message)
        }
        server.enqueue(MockResponse().setResponseCode(500).setBody("panic"))
        try {
            client.health()
            fail("expected CoreException")
        } catch (e: CoreException) {
            assertEquals("HTTP 500", e.message)
        }
    }

    @Test
    fun deleteAndDanmakuSegmentUrls() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        client.deleteHistory(Mode.RENREN, "s 1")
        val del = server.takeRequest()
        assertEquals("DELETE", del.method)
        assertEquals("s 1", del.requestUrl!!.queryParameter("id"))

        server.enqueue(json("""{"items":[{"timeSec":3,"text":"hi"}]}"""))
        assertEquals("hi", client.danmaku("/api/v1/danmaku?source=bili&id=BV1&ep=0", 4).single().text)
        val dm = server.takeRequest().requestUrl!!
        assertEquals("4", dm.queryParameter("seg"))
        assertEquals("BV1", dm.queryParameter("id"))
    }

    @Test
    fun imagesGoThroughTheCoreProxyOnce() {
        val proxied = client.imageUrl("https://p3.douyinpic.com/a.heic", Mode.HONGGUO)
        assertTrue(proxied, proxied.startsWith(server.url("/api/v1/image").toString()))
        assertTrue(proxied.contains("source=hongguo"))
        // Already a core URL: left alone.
        assertEquals(proxied, client.imageUrl(proxied, Mode.HONGGUO))
    }

    @Test
    fun eventsReconnectAfterTheServerDrops() = runBlocking {
        val connections = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("Bearer t0k3n", request.getHeader("Authorization"))
                val n = connections.incrementAndGet()
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("""{"type":"toast","payload":{"message":"conn $n"}}""")
                        webSocket.close(1000, "bye")
                    }
                })
            }
        }
        var connects = 0
        val events = withTimeout(10_000) { client.events(onConnected = { connects++ }).take(2).toList() }
        assertEquals(listOf(CoreEvent.Toast("conn 1"), CoreEvent.Toast("conn 2")), events)
        assertTrue(connects >= 2)
    }
}
