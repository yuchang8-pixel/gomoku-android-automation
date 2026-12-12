package com.mistygomoku.auto

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.Closeable
import java.io.FilterInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/** Runs the live calculator in a dedicated WebView and returns its final move. */
internal class WebEngine(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val readyLatch = CountDownLatch(1)
    private val nextRequestId = AtomicLong()
    private val activeSearch = AtomicReference<SearchWaiter?>(null)
    private var webView: WebView? = null
    private var pageLoaded = false
    private var closed = false

    @Volatile
    private var ready = false

    @Volatile
    var selectedBuild: String = "尚未启动"
        private set

    @Volatile
    var lastEngineMessage: String = "正在加载 gomocalc.com"
        private set

    @SuppressLint("SetJavaScriptEnabled")
    fun initialize(timeoutSeconds: Long = 90): Boolean {
        val adapter = appContext.assets.open("gomocalc-adapter.js").bufferedReader().use { it.readText() }
        mainHandler.post {
            if (closed) return@post
            ServiceWorkerController.getInstance().setServiceWorkerClient(EngineDataClient())
            val view = WebView(appContext)
            webView = view
            view.settings.javaScriptEnabled = true
            view.settings.domStorageEnabled = true
            view.settings.allowFileAccess = false
            view.settings.allowContentAccess = false
            val dataClient = EngineDataClient()
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    dataClient.shouldInterceptRequest(request)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.isForMainFrame && !isCalculator(request.url)

                override fun onPageFinished(view: WebView, url: String) {
                    if (pageLoaded || view !== webView || !isCalculator(Uri.parse(url))) return
                    pageLoaded = true
                    view.evaluateJavascript(adapter) { checkReady(view) }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) startupFailure("官网加载失败：${error.description}")
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    response: WebResourceResponse,
                ) {
                    if (request.isForMainFrame) startupFailure("官网返回 HTTP ${response.statusCode}")
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (view === webView) {
                        webView = null
                        ready = false
                        val message = "官网 WebView 渲染进程结束"
                        activeSearch.get()?.let { finish(it, null, message) }
                        startupFailure(message)
                    }
                    view.destroy()
                    return true
                }
            }
            view.loadUrl(CALCULATOR_URL)
        }
        val loaded = readyLatch.await(timeoutSeconds, TimeUnit.SECONDS) && ready
        if (!loaded) startupFailure(lastEngineMessage)
        return loaded
    }

    private fun checkReady(view: WebView) {
        if (view !== webView || readyLatch.count == 0L) return
        view.evaluateJavascript("window.gomokuAssistant?.status() ?? null") { raw ->
            if (view !== webView || readyLatch.count == 0L) return@evaluateJavascript
            val status = jsonObject(raw)
            if (status?.optBoolean("ready") == true) {
                selectedBuild = status.getString("build")
                lastEngineMessage = selectedBuild
                ready = true
                readyLatch.countDown()
            } else {
                lastEngineMessage = status?.optString("message").orEmpty().ifBlank { "官网页面未就绪" }
                mainHandler.postDelayed({ checkReady(view) }, POLL_MS)
            }
        }
    }

    fun search(
        cells: IntArray,
        playerStone: Int,
        thinkSeconds: Int,
        threadCount: Int,
        hashMegabytes: Int,
    ): String? {
        if (!ready || cells.size != BOARD_SIZE * BOARD_SIZE) return null
        val moves = reconstructPosition(cells, playerStone) ?: return null
        val timeout = thinkSeconds.coerceIn(1, 25)
        val waiter = SearchWaiter(nextRequestId.incrementAndGet())
        if (!activeSearch.compareAndSet(null, waiter)) return null

        val request = JSONObject()
            .put("id", waiter.id)
            .put("moves", moves)
            .put("playerStone", playerStone)
            .put("turnTime", timeout * 1000)
            .put("threads", threadCount.coerceIn(1, 8))
            .put("hashSize", hashMegabytes.coerceIn(128, 1024))

        mainHandler.post {
            if (activeSearch.get() !== waiter) return@post
            val view = webView ?: return@post
            view.evaluateJavascript("window.gomokuAssistant?.submit($request)") {
                pollResult(view, waiter, cells)
            }
        }

        try {
            // A canceled single-thread search may still be finishing in the page.
            if (waiter.latch.await((timeout + MAX_TURN_SECONDS + 15).toLong(), TimeUnit.SECONDS)) return waiter.result
            lastEngineMessage = "官网搜索超时"
            return null
        } finally {
            if (activeSearch.compareAndSet(waiter, null)) cancelOnPage(waiter)
        }
    }

    private fun pollResult(view: WebView, waiter: SearchWaiter, cells: IntArray) {
        if (activeSearch.get() !== waiter || view !== webView) return
        view.evaluateJavascript("window.gomokuAssistant?.poll(${waiter.id}) ?? null") { raw ->
            if (activeSearch.get() !== waiter || view !== webView) return@evaluateJavascript
            val response = jsonObject(raw)
            when {
                response == null -> finish(waiter, null, "官网引擎接口不可用")
                response.has("error") -> finish(waiter, null, response.getString("error"))
                response.has("move") -> {
                    val move = response.optJSONArray("move")
                    val x = move?.optInt(0, -1) ?: -1
                    val y = move?.optInt(1, -1) ?: -1
                    if (x in 0 until BOARD_SIZE && y in 0 until BOARD_SIZE &&
                        cells[y * BOARD_SIZE + x] == 0
                    ) {
                        finish(waiter, "$x,$y", "官网返回落点 ($x,$y)")
                    } else {
                        finish(waiter, null, "官网返回无效落点：$move")
                    }
                }
                else -> mainHandler.postDelayed({ pollResult(view, waiter, cells) }, POLL_MS)
            }
        }
    }

    private fun finish(waiter: SearchWaiter, result: String?, message: String) {
        if (!activeSearch.compareAndSet(waiter, null)) return
        lastEngineMessage = message
        waiter.result = result
        waiter.latch.countDown()
    }

    fun stop() {
        val waiter = activeSearch.getAndSet(null) ?: return
        cancelOnPage(waiter)
        waiter.latch.countDown()
    }

    private fun cancelOnPage(waiter: SearchWaiter) {
        mainHandler.post {
            webView?.evaluateJavascript("window.gomokuAssistant?.cancel(${waiter.id})", null)
        }
    }

    override fun close() {
        ready = false
        readyLatch.countDown()
        stop()
        mainHandler.post {
            closed = true
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    private fun startupFailure(message: String) {
        if (ready) return
        lastEngineMessage = message
        Log.w(TAG, message)
        readyLatch.countDown()
    }

    private fun reconstructPosition(cells: IntArray, playerStone: Int): JSONArray? {
        val black = cells.indices.filter { cells[it] == 1 }
        val white = cells.indices.filter { cells[it] == 2 }
        val expectedBlack = white.size + if (playerStone == 2) 1 else 0
        if (playerStone !in 1..2 || black.size != expectedBlack) {
            lastEngineMessage = "棋子数量与执棋颜色不一致：黑${black.size}/白${white.size}，棋色=$playerStone"
            return null
        }

        // A screenshot has stone locations and colors, but no complete move history.
        val moves = JSONArray()
        for ((index, blackCell) in black.withIndex()) {
            moves.put(coordinate(blackCell))
            if (index < white.size) moves.put(coordinate(white[index]))
        }
        return moves
    }

    private fun coordinate(index: Int): JSONArray =
        JSONArray().put(index % BOARD_SIZE).put(index / BOARD_SIZE)

    private fun jsonObject(value: String?): JSONObject? =
        value?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun isCalculator(uri: Uri): Boolean =
        uri.scheme == "https" && uri.host == "www.gomocalc.com" && (uri.port == -1 || uri.port == 443)

    /** Streams the live weights when WebView's service-worker fetch cannot cache them. */
    private inner class EngineDataClient : ServiceWorkerClient() {
        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
            if (request.method != "GET" || !isCalculator(request.url) ||
                request.url.path != "/build/rapfi.data"
            ) return null
            val connection = URL(request.url.toString()).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            return try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    connection.disconnect()
                    return null
                }
                val source = object : FilterInputStream(connection.inputStream) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            connection.disconnect()
                        }
                    }
                }
                val headers = mutableMapOf("Cross-Origin-Resource-Policy" to "cross-origin")
                connection.getHeaderField("Content-Length")?.let { headers["Content-Length"] = it }
                WebResourceResponse("application/octet-stream", null, 200, "OK", headers, source)
            } catch (error: Exception) {
                connection.disconnect()
                Log.w(TAG, "官网引擎数据下载失败", error)
                null
            }
        }
    }

    private class SearchWaiter(val id: Long) {
        val latch = CountDownLatch(1)
        var result: String? = null
    }

    private companion object {
        const val CALCULATOR_URL = "https://www.gomocalc.com/#/"
        const val BOARD_SIZE = 15
        const val MAX_TURN_SECONDS = 25
        const val POLL_MS = 200L
        const val TAG = "GomocalcWebEngine"
    }
}
