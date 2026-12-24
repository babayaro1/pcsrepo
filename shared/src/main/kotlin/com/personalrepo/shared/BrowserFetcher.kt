package com.personalrepo.shared

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class BrowserResponse(val status: Int, val body: String)

/**
 * İstekleri gizli bir WebView'ın İÇİNDEN (tarayıcının kendi fetch()'iyle) yapar.
 *
 * Neden: Bazı ağlarda Cloudflare, uygulamanın düz HTTP isteklerini (OkHttp) "challenge" ile engelliyor
 * ama gerçek tarayıcıyı doğrulama sormadan geçiriyor. Bu durumda cf_clearance çerezi hiç oluşmadığı için
 * CloudStream'in CloudflareKiller'ı boşuna bekleyip zaman aşımına düşüyor. Tarayıcının içinden yapılan
 * istekler ise tarayıcı muamelesi gördüğü için geçiyor.
 *
 * WebView bir kez sitenin kendi adresinde (hafif bir sayfa: /robots.txt) açılır; sonraki tüm istekler
 * aynı köken üzerinden fetch() ile yapılır. Tek WebView, ana iş parçacığında yönetilir.
 */
object BrowserFetcher {
    private const val TAG = "PersonalRepo"
    private const val BRIDGE = "PRBridge"
    private const val ORIGIN_TIMEOUT_MS = 45_000L

    @Volatile
    private var appContext: Context? = null

    private val main = Handler(Looper.getMainLooper())
    private val originLock = Mutex()
    // A single WebView cannot safely navigate to another origin during an active fetch.
    private val requestLock = Mutex()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<BrowserResponse>>()
    private val ids = AtomicLong()

    // Yalnızca ana iş parçacığında erişilir.
    private var webView: WebView? = null
    private var pageWaiter: CompletableDeferred<Unit>? = null
    private var loadingOrigin: String? = null

    @Volatile
    private var readyOrigin: String? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @Suppress("unused")
    private class Bridge {
        @JavascriptInterface
        fun done(id: String, status: Int, body: String) {
            pending.remove(id)?.complete(BrowserResponse(status, body))
        }

        @JavascriptInterface
        fun fail(id: String, message: String) {
            pending.remove(id)?.completeExceptionally(IOException("tarayıcı isteği başarısız: $message"))
        }
    }

    /** [url]'yi tarayıcı içinden ister. Yalnızca GET/POST ve aynı köken içindir. */
    suspend fun fetch(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        timeoutMs: Long = 30_000L,
    ): BrowserResponse = requestLock.withLock {
        ensureOrigin(originOf(url))

        val id = "r${ids.incrementAndGet()}"
        val result = CompletableDeferred<BrowserResponse>()
        pending[id] = result

        val opts = JSONObject()
        opts.put("method", method)
        opts.put("credentials", "include")
        val h = JSONObject()
        headers.forEach { (k, v) -> if (k.lowercase() !in FORBIDDEN_HEADERS) h.put(k, v) }
        opts.put("headers", h)
        if (body != null) opts.put("body", body)

        val js = "(function(){fetch(" + JSONObject.quote(url) + "," + opts + ")" +
            ".then(function(r){return r.text().then(function(t){" + BRIDGE + ".done('" + id + "',r.status,t);});})" +
            ".catch(function(e){" + BRIDGE + ".fail('" + id + "',String(e));});})();"

        main.post {
            val wv = webView
            if (wv == null) {
                pending.remove(id)?.completeExceptionally(IOException("tarayıcı hazır değil"))
            } else {
                wv.evaluateJavascript(js, null)
            }
        }

        try {
            withTimeout(timeoutMs) { result.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw IOException("tarayıcı isteği zaman aşımına uğradı: $url")
        }
    }

    private suspend fun ensureOrigin(origin: String) {
        if (readyOrigin == origin) return
        originLock.withLock {
            if (readyOrigin == origin) return
            val context = appContext ?: throw IOException("BrowserFetcher.init() çağrılmadı")
            val waiter = CompletableDeferred<Unit>()
            main.post {
                try {
                    val wv = webView ?: createWebView(context).also { webView = it }
                    pageWaiter = waiter
                    loadingOrigin = origin
                    wv.loadUrl("$origin/robots.txt")
                } catch (e: Throwable) {
                    waiter.completeExceptionally(IOException("WebView açılamadı: ${e.message}"))
                }
            }
            try {
                withTimeout(ORIGIN_TIMEOUT_MS) { waiter.await() }
            } catch (e: TimeoutCancellationException) {
                throw IOException("Site tarayıcıda da açılamadı (Cloudflare doğrulaması geçilemedi)")
            }
            readyOrigin = origin
            Log.d(TAG, "Tarayıcı kökeni hazır: $origin")
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.blockNetworkImage = true
        wv.addJavascriptInterface(Bridge(), BRIDGE)
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (url == null || runCatching { originOf(url) }.getOrNull() != loadingOrigin) return
                // Cloudflare doğrulama sayfasıysa kendi kendine çözülüp sayfayı yeniden yükler; bekle.
                view.evaluateJavascript("document.title") { title ->
                    val t = title ?: ""
                    val isChallenge = t.contains("Just a moment", true) ||
                        t.contains("Bir dakika", true) || t.contains("Attention Required", true)
                    if (!isChallenge) pageWaiter?.complete(Unit)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && request.url?.toString()?.startsWith("${loadingOrigin}/") == true) {
                    pageWaiter?.completeExceptionally(IOException("Site tarayıcıda açılamadı: ${error.description}"))
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                Log.w(TAG, "WebView işlemi kapandı; yeniden oluşturulacak")
                if (webView === view) {
                    webView = null
                    readyOrigin = null
                }
                pending.values.forEach { it.completeExceptionally(IOException("tarayıcı kapandı")) }
                pending.clear()
                try { view.destroy() } catch (_: Throwable) {}
                return true
            }
        }
        return wv
    }

    private fun originOf(url: String): String {
        val u = URI(url)
        val port = if (u.port == -1) "" else ":${u.port}"
        return "${u.scheme}://${u.host}$port"
    }

    private val FORBIDDEN_HEADERS = setOf(
        "user-agent", "referer", "origin", "cookie", "host", "accept-encoding", "connection", "content-length",
    )
}
