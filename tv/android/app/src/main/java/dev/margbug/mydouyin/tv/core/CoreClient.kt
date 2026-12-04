package dev.margbug.mydouyin.tv.core

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** A non-2xx reply from the core, carrying the contract's error body (§4). */
class CoreException(val status: Int, val detail: ErrorDetail) :
    IOException(detail.message.ifEmpty { "HTTP $status" })

@Serializable
internal class WebAuthCookie(val name: String, val value: String)

/**
 * Typed client for the Go core's loopback API (docs/tv-core-contract.md §6).
 * Every `/api/v1` request carries `Authorization: Bearer <token>`.
 */
class CoreClient(
    val endpoint: CoreEndpoint,
    http: OkHttpClient = defaultHttp(),
    private val reconnectDelayMs: (attempt: Int) -> Long = { attempt -> (1000L shl attempt.coerceAtMost(4)).coerceAtMost(15_000L) },
) {
    private val api: HttpUrl = endpoint.apiBaseUrl.trimEnd('/').toHttpUrl()

    /**
     * OkHttp client that signs every request to the core's own host:port. It only talks to the core on
     * loopback, so it skips the system proxy (a Wi-Fi or VPN proxy cannot reach this device's 127.0.0.1).
     */
    val http: OkHttpClient = http.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .addInterceptor { chain ->
            val req = chain.request()
            if (isCoreUrl(req.url) && req.header("Authorization") == null) {
                chain.proceed(req.newBuilder().header("Authorization", "Bearer ${endpoint.token}").build())
            } else {
                chain.proceed(req)
            }
        }
        .build()

    private val authImportHttp by lazy {
        this.http.newBuilder().followRedirects(false).build()
    }

    fun isCoreUrl(url: HttpUrl): Boolean = url.host == api.host && url.port == api.port

    /** URL of the core's image proxy for a remote cover (handles Referer, overseas proxy and HEIC). */
    fun imageUrl(url: String, source: Mode): String {
        val parsed = url.toHttpUrlOrNullSafe() ?: return url
        if (isCoreUrl(parsed)) return url
        return v1("image").addQueryParameter("url", url).addQueryParameter("source", source.id).build().toString()
    }

    // --- modes & browsing ---

    suspend fun health(): Health = get(v1("health"))
    suspend fun modes(): List<ModeInfo> = get<ModesResponse>(v1("modes")).modes
    suspend fun channels(mode: Mode): List<ChannelTab> = get<ChannelsResponse>(v1("modes", mode.id, "channels")).channels

    suspend fun feed(mode: Mode, channel: String, cursor: String = "", filter: Map<String, String> = emptyMap()): FeedPage =
        get(
            v1("modes", mode.id, "feed")
                .addQueryParameter("channel", channel)
                .addQueryParameter("cursor", cursor)
                .addQueryParameter("filter", encodeFilter(filter)),
        )

    suspend fun detail(card: MediaCard): Detail =
        get(
            v1("modes", card.source.id, "detail")
                .addQueryParameter("id", card.id)
                .addQueryParameter("siteKey", card.extra["siteKey"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: "")
                .addQueryParameter("extra", if (card.extra.isEmpty()) "" else card.extra.toString()),
        )

    suspend fun comments(mode: Mode, id: String, cursor: String = ""): CommentPage =
        get(v1("modes", mode.id, "comments").addQueryParameter("id", id).addQueryParameter("cursor", cursor))

    // --- search ---

    suspend fun search(query: String, mode: Mode? = null, cursor: String = ""): SearchResponse =
        get(
            v1("search").addQueryParameter("q", query)
                .addQueryParameter("mode", mode?.id ?: "all")
                .addQueryParameter("cursor", cursor),
        )

    suspend fun suggest(query: String, mode: Mode? = null): SuggestResponse =
        get(v1("search", "suggest").addQueryParameter("q", query).addQueryParameter("mode", mode?.id ?: "all"))

    /** Deletes one recent query, or all of them when [query] is empty. */
    suspend fun deleteRecent(query: String = "") {
        send<Unit>("DELETE", v1("search", "recent").addQueryParameter("q", query))
    }

    // --- playback ---

    suspend fun play(request: PlayRequest): PlaySession = post(v1("play"), request)
    suspend fun reportProgress(report: ProgressReport) { post<ProgressReport, Unit>(v1("play", "progress"), report) }
    suspend fun interact(request: InteractRequest): PlayActions = post(v1("play", "interact"), request)

    /** Fetches one danmaku segment; [endpoint] is the session's relative or absolute endpoint. */
    suspend fun danmaku(endpoint: String, segment: Int): List<DanmakuItem> {
        val url = resolve(endpoint).newBuilder().setQueryParameter("seg", segment.toString())
        return get<DanmakuPage>(url).items
    }

    suspend fun subtitleText(url: String): String = text(resolve(url))

    /** Opens a live danmaku stream; the caller closes the returned socket. */
    fun danmakuSocket(wsEndpoint: String, listener: WebSocketListener): WebSocket =
        http.newWebSocket(Request.Builder().url(resolve(wsEndpoint)).build(), listener)

    // --- hub history ---

    suspend fun history(limit: Int = 60): List<MediaCard> =
        get<HistoryResponse>(v1("hub", "history").addQueryParameter("limit", limit.toString())).items

    suspend fun deleteHistory(source: Mode, id: String) {
        send<Unit>("DELETE", v1("hub", "history").addQueryParameter("source", source.id).addQueryParameter("id", id))
    }

    // --- MyTV sources, disks, live ---

    suspend fun tvboxSources(): TvboxSources = get(v1("tvbox", "sources"))
    suspend fun deleteSource(id: String, kind: String) {
        send<Unit>("DELETE", v1("tvbox", "sources", id).addQueryParameter("kind", kind))
    }
    suspend fun activateSource(id: String) { post<Map<String, String>, Unit>(v1("tvbox", "sources", id, "activate"), emptyMap()) }
    suspend fun diskList(sourceId: String, path: String): List<DiskEntry> =
        get<DiskListing>(v1("tvbox", "disk", "list").addQueryParameter("sourceId", sourceId).addQueryParameter("path", path)).entries
    suspend fun liveGroups(): List<LiveGroup> = get<LiveGroups>(v1("tvbox", "live", "groups")).groups

    // --- accounts ---

    suspend fun authStatus(): AuthStatus = get(v1("auth", "status"))
    suspend fun qrStart(mode: Mode): QrStart = post(v1("auth", mode.id, "qr", "start"), emptyMap<String, String>())
    suspend fun qrPoll(mode: Mode, sessionId: String): QrPoll =
        get(v1("auth", mode.id, "qr", "poll").addQueryParameter("sessionId", sessionId))

    internal suspend fun importAuth(mode: Mode, cookies: List<WebAuthCookie>): AuthModeStatus {
        val url = v1("auth", mode.id, "import").build()
        return decode(AuthModeStatus.serializer(), execute("POST", url, json(cookies), authImportHttp))
    }

    suspend fun logout(mode: Mode) { post<Map<String, String>, Unit>(v1("auth", mode.id, "logout"), emptyMap()) }

    // --- settings & native ---

    suspend fun settings(): TvSettings = get(v1("settings"))
    suspend fun saveSettings(settings: TvSettings): TvSettings = send("PUT", v1("settings"), json(settings))
    suspend fun reportProxy(proxyUrl: String) { post<ProxyUpdate, Unit>(v1("native", "proxy"), ProxyUpdate(proxyUrl)) }

    // --- companion ---

    suspend fun discoverCompanions(): List<CompanionPeer> = get<CompanionPeers>(v1("companion", "discover")).peers
    suspend fun pair(request: PairRequest): PairResult = post(v1("companion", "pair"), request)
    suspend fun companionStatus(): CompanionStatus = get(v1("companion", "status"))
    suspend fun companionSync() { post<Map<String, String>, Unit>(v1("companion", "sync"), emptyMap()) }
    suspend fun unpair() { send<Unit>("DELETE", v1("companion", "pair")) }

    // --- events ---

    /**
     * `WS /api/v1/events` as a cold flow that reconnects with backoff until collection stops.
     * [onConnected] fires on every (re)connect so callers can refetch state they may have missed.
     */
    fun events(onConnected: () -> Unit = {}): Flow<CoreEvent> = channelFlow {
        var attempt = 0
        while (isActive) {
            val closed = CompletableDeferred<Unit>()
            val socket = http.newWebSocket(
                Request.Builder().url(v1("events").build()).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        attempt = 0
                        onConnected()
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        trySend(CoreEvent.parse(text))
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        closed.complete(Unit)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.complete(Unit) }
                },
            )
            try {
                closed.await()
            } finally {
                socket.cancel()
            }
            delay(reconnectDelayMs(attempt++))
        }
    }

    /** Opens `WS /api/v1/native/bridge`. */
    fun bridgeSocket(listener: WebSocketListener): WebSocket =
        http.newWebSocket(Request.Builder().url(v1("native", "bridge").build()).build(), listener)

    // --- plumbing ---

    private fun v1(vararg segments: String): HttpUrl.Builder =
        api.newBuilder().addPathSegments("api/v1").apply { segments.forEach { addPathSegment(it) } }

    private fun resolve(pathOrUrl: String): HttpUrl =
        api.resolve(pathOrUrl) ?: throw IOException("bad core url: $pathOrUrl")

    private suspend inline fun <reified T> get(url: HttpUrl.Builder): T = send("GET", url)

    private suspend inline fun <reified B, reified T> post(url: HttpUrl.Builder, body: B): T =
        send("POST", url, json(body))

    private suspend inline fun <reified T> send(method: String, url: HttpUrl.Builder, body: RequestBody? = null): T =
        decode(serializer(), execute(method, url.build(), body))

    private inline fun <reified B> json(body: B): RequestBody =
        CoreJson.encodeToString(serializer<B>(), body).toRequestBody(JSON)

    private fun <T> decode(serializer: KSerializer<T>, body: String): T {
        @Suppress("UNCHECKED_CAST")
        if (serializer.descriptor.serialName == "kotlin.Unit") return Unit as T
        return CoreJson.decodeFromString(serializer, body.ifBlank { "{}" })
    }

    private suspend fun text(url: HttpUrl): String = execute("GET", url, null)

    private suspend fun execute(method: String, url: HttpUrl, body: RequestBody?, transport: OkHttpClient = http): String {
        val request = Request.Builder().url(url).method(method, body ?: if (method == "GET") null else EMPTY).build()
        return withContext(Dispatchers.IO) {
            transport.newCall(request).await().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = runCatching { CoreJson.decodeFromString(ErrorBody.serializer(), text).error }
                        .getOrDefault(ErrorDetail())
                    throw CoreException(response.code, detail.takeIf { it.message.isNotEmpty() } ?: detail.copy(message = "HTTP ${response.code}"))
                }
                text
            }
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val EMPTY = ByteArray(0).toRequestBody(null)

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        /** `filter` is one URL-encoded `k=v&...` string (contract §6). */
        fun encodeFilter(filter: Map<String, String>): String =
            filter.filterValues { it.isNotEmpty() }.entries.joinToString("&") { (k, v) ->
                "${java.net.URLEncoder.encode(k, "UTF-8")}=${java.net.URLEncoder.encode(v, "UTF-8")}"
            }
    }
}

private fun String.toHttpUrlOrNullSafe(): HttpUrl? = runCatching { toHttpUrl() }.getOrNull()

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) { cont.resume(response) { _, _, _ -> response.close() } }
        override fun onFailure(call: Call, e: IOException) { cont.resumeWithException(e) }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
