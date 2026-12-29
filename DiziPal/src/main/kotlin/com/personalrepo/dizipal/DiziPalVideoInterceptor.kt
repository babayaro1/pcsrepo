package com.personalrepo.dizipal

import okhttp3.Interceptor
import okhttp3.Response
import java.io.InterruptedIOException

/** Keeps a temporary HTTP 429 on an HLS segment from immediately ending playback. */
internal class DiziPalVideoInterceptor(
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sleepMs: (Long) -> Unit = Thread::sleep,
) : Interceptor {
    private val lock = Any()
    private var nextRequestAtMs = 0L

    override fun intercept(chain: Interceptor.Chain): Response = synchronized(lock) {
        val request = chain.request()
        if (request.method != "GET") return@synchronized chain.proceed(request)

        for (retry in 0..MAX_RETRIES) {
            waitForCooldown()
            val response = chain.proceed(request)
            if (response.code != 429 || retry == MAX_RETRIES) return@synchronized response

            val retryAfterSeconds = response.header("Retry-After")?.trim()?.toLongOrNull()
            if (retryAfterSeconds != null && retryAfterSeconds > MAX_RETRY_AFTER_SECONDS) {
                return@synchronized response
            }
            val delayMs = retryAfterSeconds?.coerceAtLeast(0)?.times(1_000)
                ?: (15_000L shl retry)
            response.close()
            nextRequestAtMs = maxOf(nextRequestAtMs, nowMs() + delayMs)
        }
        error("Ulaşılamayan yeniden deneme durumu")
    }

    private fun waitForCooldown() {
        val remaining = nextRequestAtMs - nowMs()
        if (remaining <= 0) return
        try {
            sleepMs(remaining)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("DiziPal video isteği iptal edildi").apply { initCause(e) }
        }
    }

    private companion object {
        const val MAX_RETRIES = 3
        const val MAX_RETRY_AFTER_SECONDS = 120L
    }
}
