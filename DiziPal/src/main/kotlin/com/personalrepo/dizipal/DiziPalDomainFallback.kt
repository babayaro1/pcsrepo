package com.personalrepo.dizipal

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.personalrepo.shared.BrowserFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Browser-verified address used while the GitHub source configuration catches up. */
object DiziPalDomainFallback {
    private const val TAG = "DiziPal"
    private const val PREFS_NAME = "personal_repo_dizipal_domains"
    private const val PREF_URL = "verified_url"
    private const val LOOKAHEAD = 7
    private const val PROBE_TIMEOUT_MS = 8_000L
    private const val DISCOVERY_BUDGET_MS = 30_000L
    private const val RETRY_BACKOFF_MS = 2 * 60_000L
    private val domain = Regex("^https://dizipal([1-9][0-9]*)\\.com$", RegexOption.IGNORE_CASE)
    private val discoveryLock = Mutex()
    private var lastAttemptBase = ""
    private var lastAttemptAtMs = 0L

    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun number(url: String): Int? = domain.matchEntire(url)?.groupValues?.get(1)?.toIntOrNull()

    /** A newer address already verified by this device wins over stale sources.json. */
    fun preferred(configured: String): String {
        val saved = prefs?.getString(PREF_URL, null) ?: return configured
        val configuredNumber = number(configured) ?: return configured
        val savedNumber = number(saved) ?: return configured
        return if (savedNumber > configuredNumber) saved else configured
    }

    fun forget(url: String) {
        val store = prefs ?: return
        if (store.getString(PREF_URL, null) == url) store.edit().remove(PREF_URL).apply()
    }

    fun remember(url: String) {
        if (number(url) != null) prefs?.edit()?.putString(PREF_URL, url)?.apply()
    }

    /** Check a configured candidate in the same browser used by the provider. */
    suspend fun verify(url: String): Boolean {
        if (number(url) == null) return false
        return try {
            val response = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                BrowserFetcher.fetch("$url/", timeoutMs = PROBE_TIMEOUT_MS)
            }
            response != null && response.status == 200 && looksLikeSite(response.body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Adres adayı doğrulanamadı: $url (${e.javaClass.simpleName})")
            false
        }
    }

    /** Try the next numbered domains. An HTTP or Cloudflare error never promotes a candidate. */
    suspend fun discover(start: String): String? = discoveryLock.withLock {
        val from = number(start) ?: return@withLock null
        val stored = prefs?.getString(PREF_URL, null)
        val high = maxOf(from, number(stored ?: "") ?: from)
        val now = System.currentTimeMillis()
        if (lastAttemptBase == start && now - lastAttemptAtMs in 0 until RETRY_BACKOFF_MS) {
            return@withLock null
        }
        lastAttemptBase = start
        lastAttemptAtMs = now

        withTimeoutOrNull(DISCOVERY_BUDGET_MS) {
            var found: String? = null
            for (n in high + 1..high + LOOKAHEAD) {
                val candidate = "https://dizipal$n.com"
                if (verify(candidate)) {
                    Log.i(TAG, "Yeni DiziPal adresi tarayıcıda doğrulandı: $candidate")
                    found = candidate
                    break
                }
            }
            found
        }
    }

    private fun looksLikeSite(html: String): Boolean {
        if (html.length > 2 * 1024 * 1024) return false
        val text = html.lowercase()
        return "dizipal" in text &&
            "/yabanci-dizi-izle" in text &&
            "/film-izle" in text &&
            ("/series/" in text || "/movies/" in text || "/platform-bolumler/" in text) &&
            "cf-chl-" !in text && "challenges.cloudflare.com" !in text
    }
}
