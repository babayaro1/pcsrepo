package com.personalrepo.shared

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class FetchException(val kind: Kind, message: String, val status: Int = 0) : Exception(message) {
    enum class Kind { TIMEOUT, DNS, TLS, REDIRECT, IO }
}

class HttpResponse(
    val status: Int,
    val body: String,
    val finalUrl: String,
    /** Gövde maxBytes sınırında kesildiyse true. */
    val truncated: Boolean,
)

/** Eklenti çekirdeğinin ihtiyaç duyduğu en küçük HTTP arayüzü (testlerde değiştirilebilir). */
interface HttpFetcher {
    @Throws(FetchException::class)
    fun get(
        url: String,
        timeoutMs: Int,
        noCache: Boolean,
        sameHostRedirectsOnly: Boolean,
        maxBytes: Int,
    ): HttpResponse
}

/** Ek bağımlılık gerektirmeyen, JDK/Android HttpURLConnection tabanlı uygulama. */
class UrlConnectionFetcher(private val userAgent: String = "PersonalCloudStreamRepo/1.0") : HttpFetcher {

    override fun get(
        url: String,
        timeoutMs: Int,
        noCache: Boolean,
        sameHostRedirectsOnly: Boolean,
        maxBytes: Int,
    ): HttpResponse {
        var current = url
        var redirects = 0
        while (true) {
            val conn = try {
                URL(current).openConnection() as HttpURLConnection
            } catch (e: IOException) {
                throw FetchException(FetchException.Kind.IO, "bağlantı açılamadı")
            }
            try {
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", userAgent)
                conn.setRequestProperty("Accept", "*/*")
                if (noCache) {
                    conn.setRequestProperty("Cache-Control", "no-cache")
                    conn.setRequestProperty("Pragma", "no-cache")
                    conn.useCaches = false
                }

                val code = conn.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")
                        ?: throw FetchException(FetchException.Kind.REDIRECT, "yönlendirme hedefi yok", code)
                    val next = URL(URL(current), location).toString()
                    if (++redirects > MAX_REDIRECTS) {
                        throw FetchException(FetchException.Kind.REDIRECT, "çok fazla yönlendirme", code)
                    }
                    if (current.startsWith("https://") && !next.startsWith("https://")) {
                        throw FetchException(FetchException.Kind.REDIRECT, "https adresinden http adresine yönlendirme", code)
                    }
                    if (sameHostRedirectsOnly && SourceUrl.hostOf(current) != SourceUrl.hostOf(next)) {
                        throw FetchException(
                            FetchException.Kind.REDIRECT,
                            "başka bir alan adına yönlendiriyor (${SourceUrl.hostOf(next)}); resmi yeni adresi sources.json'a yazın",
                            code,
                        )
                    }
                    current = next
                    continue
                }

                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val (body, truncated) = stream?.use { readLimited(it, maxBytes) } ?: ("" to false)
                return HttpResponse(code, body, current, truncated)
            } catch (e: FetchException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw FetchException(FetchException.Kind.TIMEOUT, "zaman aşımı")
            } catch (e: UnknownHostException) {
                throw FetchException(FetchException.Kind.DNS, "alan adı çözümlenemedi")
            } catch (e: SSLException) {
                throw FetchException(FetchException.Kind.TLS, "TLS/sertifika hatası")
            } catch (e: IOException) {
                throw FetchException(FetchException.Kind.IO, "bağlantı hatası: ${e.javaClass.simpleName}")
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): Pair<String, Boolean> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var truncated = false
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) {
                out.write(buf, 0, maxBytes - out.size())
                truncated = true
                break
            }
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8") to truncated
    }

    private companion object {
        const val MAX_REDIRECTS = 4
    }
}
