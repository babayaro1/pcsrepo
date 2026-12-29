// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.personalrepo.dizipal

import com.personalrepo.shared.DynamicMainAPI
import com.personalrepo.shared.SourceSpec
import com.personalrepo.shared.BrowserFetcher
import com.personalrepo.shared.SourcesRuntime

import android.util.Log
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Interceptor
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DiziPalProvider : DynamicMainAPI(SPEC) {
    override var name                 = "DiziPal"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = true
    override val supportedTypes       = setOf(TvType.TvSeries, TvType.Movie)

    // ! CloudFlare bypass
    override var sequentialMainPage            = true
    override var sequentialMainPageDelay       = 150L
    override var sequentialMainPageScrollDelay = 150L

    /** OkHttp'nin Cloudflare tarafından engellendiği alan adları: bunlar için doğrudan tarayıcı kullanılır. */
    private val browserHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? =
        if (extractorLink.source == name) DiziPalVideoInterceptor() else null

    /** Prefer a browser-verified newer address until sources.json is updated. */
    private suspend fun <T> withDiziPalSource(block: suspend (String) -> T): T {
        try {
            return withSource { configured ->
                val active = DiziPalDomainFallback.preferred(configured)
                try {
                    mainUrl = active
                    block(active)
                } catch (e: CancellationException) {
                    throw e
                } catch (first: Exception) {
                    if (active != configured) {
                        try {
                            mainUrl = configured
                            val result = block(configured)
                            DiziPalDomainFallback.forget(active)
                            return@withSource result
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Both known addresses failed; scan successors below.
                        }
                    }
                    val discovered = DiziPalDomainFallback.discover(active)
                    if (discovered == null) throw first
                    mainUrl = discovered
                    val result = block(discovered)
                    DiziPalDomainFallback.remember(discovered)
                    result
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            // SourceResolver can fail before withSource enters its block (DNS/HTTP 403).
            // In that case verify the configured address with the TV browser, then scan.
            val configured = withContext(Dispatchers.IO) {
                SourcesRuntime.resolver.configuredCandidate(SPEC)
            } ?: throw failure
            val active = DiziPalDomainFallback.preferred(configured)
            if (DiziPalDomainFallback.verify(active)) {
                try {
                    mainUrl = active
                    val result = block(active)
                    DiziPalDomainFallback.remember(active)
                    return result
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Verified homepage alone does not guarantee the requested page works.
                }
            }
            val discovered = DiziPalDomainFallback.discover(active) ?: throw failure
            mainUrl = discovered
            val result = block(discovered)
            DiziPalDomainFallback.remember(discovered)
            return result
        }
    }

    private fun looksLikeChallenge(code: Int, cfMitigated: String?, body: String): Boolean {
        if (cfMitigated.equals("challenge", ignoreCase = true)) return true
        if (code != 403 && code != 503) return false
        return body.contains("Just a moment", ignoreCase = true) ||
            body.contains("challenges.cloudflare.com", ignoreCase = true) ||
            body.contains("cf-chl-", ignoreCase = true)
    }

    /**
     * Sayfayı önce normal HTTP ile ister. Cloudflare engellerse (bazı ağlarda, ör. TV'nin bağlı olduğu ev
     * internetinde) aynı isteği gizli tarayıcının içinden yapar ve o alan adı için bundan sonra hep tarayıcıyı
     * kullanır. CloudflareKiller kullanılmaz: o, hiç oluşmayan cf_clearance çerezini bekleyip zaman aşımına düşüyordu.
     */
    private suspend fun fetchText(
        url: String,
        base: String,
        method: String = "GET",
        body: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String {
        val host = URI(url).host ?: ""
        if (host !in browserHosts) {
            val headers = getHeaders(base) + extraHeaders
            val res = if (method == "POST") {
                app.post(
                    url, headers = headers, timeout = HTTP_TIMEOUT_S,
                    requestBody = (body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
                )
            } else {
                app.get(url, headers = headers, timeout = HTTP_TIMEOUT_S)
            }
            val text = res.text
            if (res.code in 200..299 && !looksLikeChallenge(res.code, res.headers["Cf-Mitigated"], text)) return text
            if (res.code != 403 && res.code != 503 && !looksLikeChallenge(res.code, res.headers["Cf-Mitigated"], text)) {
                throw IOException("DiziPal HTTP ${res.code}: $url")
            }
            Log.w("DiziPal", "Doğrudan istek ${res.code} ile engellendi, tarayıcıya geçiliyor: $host")
            browserHosts.add(host)
        }
        val r = BrowserFetcher.fetch(url, method, extraHeaders, body)
        if (looksLikeChallenge(r.status, null, r.body)) throw IOException(CF_FAILED_MESSAGE)
        if (r.status !in 200..299) throw IOException("DiziPal tarayıcı HTTP ${r.status}: $url")
        return r.body
    }

    override val mainPage = mainPageOf(
        "/yabanci-dizi-izle"        to "Yeni Diziler",
        "/film-izle"                 to "Yeni Filmler",
        "/trendler"                  to "Trendler",
        "/kesfet"                    to "Keşfet",
        "/platform-bolumler/netflix" to "Netflix",
        "/platform-bolumler/prime"   to "Amazon Prime",
        "/platform-bolumler/max"     to "Max",
        "/platform-bolumler/disneyplus" to "Disney+",
        "/platform-bolumler/exxen"   to "Exxen",
        "/platform-bolumler/apple-tv" to "Apple TV+",
        "/platform-bolumler/tabii"   to "Tabii",
        "/platform-bolumler/gain"    to "GAİN",
        "/platform-bolumler/tod"     to "TOD (beIN)"
    )

    private fun resolveTargetUrl(base: String, raw: String): String {
        val cleanBase = base.trimEnd('/')
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            val pathStart = raw.indexOf('/', startIndex = raw.indexOf("://") + 3)
            return if (pathStart >= 0) cleanBase + raw.substring(pathStart) else cleanBase
        }
        val rel = if (raw.startsWith("/")) raw else "/$raw"
        return cleanBase + rel
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse = withDiziPalSource { base ->
        val categoryUrl = resolveTargetUrl(base, request.data)
        val url = if (page > 1) {
            if (categoryUrl.contains("?")) "${categoryUrl}&page=$page" else "${categoryUrl}?page=$page"
        } else {
            categoryUrl
        }

        val document = Jsoup.parse(fetchText(url, base), url)

        val home = mutableListOf<SearchResponse>()

        // 1. Yeni Next.js arayüzündeki kartlar (a.tc)
        val cards = document.select("a.tc")
        cards.forEach { element ->
            element.toCardSearchResult()?.let { res ->
                if (home.none { it.url == res.url }) {
                    home.add(res)
                }
            }
        }

        // 2. Fallback: Diğer kart ve liste elemanları
        if (home.isEmpty()) {
            document.select("a[href*='/series/'], a[href*='/movies/']").forEach { element ->
                element.toCardSearchResult()?.let { res ->
                    if (home.none { it.url == res.url }) {
                        home.add(res)
                    }
                }
            }
        }

        newHomePageResponse(request.name, home, hasNext = home.isNotEmpty())
    }

    private fun Element.toCardSearchResult(): SearchResponse? {
        val href = this.absUrl("href").takeIf { it.isNotBlank() } ?: return null
        if (!href.contains("/series/") && !href.contains("/movies/") && !href.contains("/bolum/")) return null

        val title = this.selectFirst("span.tt")?.text()?.trim()
            ?: this.selectFirst("span.ft1")?.text()?.trim()
            ?: this.selectFirst("span.tn")?.text()?.trim()
            ?: this.attr("aria-label").substringBefore(",").trim().takeIf { it.isNotEmpty() }
            ?: return null

        val imgEl = this.selectFirst("img")
        val posterUrl = imgEl?.absUrl("src")?.takeIf { it.isNotBlank() }
            ?: imgEl?.absUrl("data-src")?.takeIf { it.isNotBlank() }

        return when {
            href.contains("/series/") -> {
                newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = posterUrl }
            }
            href.contains("/movies/") -> {
                newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = posterUrl }
            }
            href.contains("/bolum/") -> {
                val seriesUrl = href.substringBeforeLast("-").replace("/bolum/", "/series/")
                newTvSeriesSearchResponse(title, seriesUrl, TvType.TvSeries) { this.posterUrl = posterUrl }
            }
            else -> null
        }
    }

    private fun SearchItem.toPostSearchResult(base: String): SearchResponse {
        val title     = this.title
        val href      = if (this.slug.startsWith("http")) this.slug else "${base.trimEnd('/')}/${this.slug.trimStart('/')}"
        val posterUrl = this.poster

        return if (this.type.equals("series", ignoreCase = true) || href.contains("/series/")) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = posterUrl }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = posterUrl }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> = withDiziPalSource { base ->
        try {
            val jsonPayload = jacksonObjectMapper().writeValueAsString(
                mapOf("action" to "searchContent", "params" to listOf(query))
            )
            val responseText = fetchText(
                "${base}/api/mj",
                base,
                method = "POST",
                body = jsonPayload,
                extraHeaders = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json, text/plain, */*",
                    "Referer" to "${base}/",
                    "Origin" to base
                )
            )

            val mapper = jacksonObjectMapper()
            val rootNode = mapper.readTree(responseText)
            val resultArrayNode = rootNode.get("result")

            if (resultArrayNode == null || !resultArrayNode.isArray) {
                return@withDiziPalSource emptyList()
            }

            val searchItems: List<SearchItem> = mapper.readValue(resultArrayNode.traverse())
            searchItems.map { it.toPostSearchResult(base) }
        } catch (e: Exception) {
            Log.e("DiziPal", "Arama Hatası: ${e.message}")
            throw e
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? = withDiziPalSource { base ->
        val targetUrl = resolveTargetUrl(base, url)
        val document = Jsoup.parse(fetchText(targetUrl, base), targetUrl)
        val html = document.html()

        val isSeries = targetUrl.contains("/series/")
        val schemaType = if (isSeries) "TVSeries" else "Movie"
        val jsonLd = extractJsonLd(html, schemaType)

        val title = jsonLd?.optString("name")?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("div.flex h2")?.text()?.trim()
            ?: document.selectFirst("span.tt")?.text()?.trim()
            ?: throw IOException("DiziPal içerik başlığı bulunamadı: $targetUrl")

        val poster = jsonLd?.optString("image")?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("div.hero img")?.attr("src")
            ?: document.selectFirst("div.fr img")?.attr("src")
            ?: document.selectFirst("div.page-top img[alt]")?.attr("src")

        val plot = jsonLd?.optString("description")?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("div.summary p")?.text()?.trim()
            ?: document.selectFirst("p.plot")?.text()?.trim()

        val year = jsonLd?.optString("datePublished")?.take(4)?.toIntOrNull()
            ?: document.selectXpath("//div[text()='Yıl']//following-sibling::div").text().trim().toIntOrNull()
            ?: Regex("""\b(19\d\d|20\d\d)\b""").find(html)?.groupValues?.get(1)?.toIntOrNull()

        if (isSeries) {
            val episodes = mutableListOf<Episode>()

            val containsSeason = jsonLd?.opt("containsSeason")
            if (containsSeason is JSONArray) {
                for (sIdx in 0 until containsSeason.length()) {
                    val seasonObj = containsSeason.optJSONObject(sIdx) ?: continue
                    val sNum = seasonObj.optInt("seasonNumber", sIdx + 1)
                    val epArr = seasonObj.optJSONArray("episode") ?: continue
                    for (eIdx in 0 until epArr.length()) {
                        val epObj = epArr.optJSONObject(eIdx) ?: continue
                        val epUrl = epObj.optString("url")
                        val epName = epObj.optString("name", "${eIdx + 1}. Bölüm")
                        val epNum = epObj.optInt("episodeNumber", eIdx + 1)
                        if (epUrl.isNotBlank()) {
                            episodes.add(
                                newEpisode(epUrl) {
                                    this.name = epName
                                    this.season = sNum
                                    this.episode = epNum
                                    this.description = epObj.optString("description").takeIf { it.isNotBlank() }
                                }
                            )
                        }
                    }
                }
            } else if (containsSeason is JSONObject) {
                val sNum = containsSeason.optInt("seasonNumber", 1)
                val epArr = containsSeason.optJSONArray("episode")
                if (epArr != null) {
                    for (eIdx in 0 until epArr.length()) {
                        val epObj = epArr.optJSONObject(eIdx) ?: continue
                        val epUrl = epObj.optString("url")
                        val epName = epObj.optString("name", "${eIdx + 1}. Bölüm")
                        val epNum = epObj.optInt("episodeNumber", eIdx + 1)
                        if (epUrl.isNotBlank()) {
                            episodes.add(
                                newEpisode(epUrl) {
                                    this.name = epName
                                    this.season = sNum
                                    this.episode = epNum
                                    this.description = epObj.optString("description").takeIf { it.isNotBlank() }
                                }
                            )
                        }
                    }
                }
            }

            // Fallback: DOM üzerindeki bölüm linkleri
            if (episodes.isEmpty()) {
                document.select("a[href*='/bolum/']").forEach { link ->
                    val epHref = link.absUrl("href").takeIf { it.isNotBlank() } ?: return@forEach
                    val text = link.text().trim()
                    val sNum = Regex("""(\d+)\.\s*Sezon""").find(text)?.groupValues?.get(1)?.toIntOrNull()
                        ?: Regex("""(\d+)x\d+""").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                    val eNum = Regex("""(\d+)\.\s*Bölüm""").find(text)?.groupValues?.get(1)?.toIntOrNull()
                        ?: Regex("""\d+x(\d+)""").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                    val epName = link.selectFirst("h2, span.tn, span.tt")?.text()?.trim() ?: text.ifEmpty { "Bölüm" }

                    if (episodes.none { it.data == epHref }) {
                        episodes.add(
                            newEpisode(epHref) {
                                this.name = epName
                                this.season = sNum
                                this.episode = eNum
                            }
                        )
                    }
                }
            }

            newTvSeriesLoadResponse(title, targetUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.year      = year
                this.plot      = plot
            }
        } else {
            newMovieLoadResponse(title, targetUrl, TvType.Movie, targetUrl) {
                this.posterUrl = poster
                this.year      = year
                this.plot      = plot
            }
        }
    }

    private fun extractJsonLd(html: String, targetType: String): JSONObject? {
        val typePattern = "\"@type\":\"$targetType\""
        val pos = html.indexOf(typePattern)
        if (pos == -1) return null

        var start = pos
        while (start > 0 && html[start] != '{') {
            start--
        }

        var braceCount = 0
        var end = start
        for (i in start until html.length) {
            if (html[i] == '{') braceCount++
            else if (html[i] == '}') {
                braceCount--
                if (braceCount == 0) {
                    end = i + 1
                    break
                }
            }
        }

        return try {
            JSONObject(html.substring(start, end))
        } catch (e: Exception) {
            null
        }
    }

    // 2. LOAD LINKS: Şifre çözme ve Iframe yakalama işlemi
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = withDiziPalSource { base ->
        val targetUrl = resolveTargetUrl(base, data)
        Log.d("DiziPal", "--> loadLinks ÇAĞRILDI")
        val html = fetchText(targetUrl, base)
        val pageDoc = Jsoup.parse(html, targetUrl)

        // 1. Yeni Next.js / React RSC içinden şifreli verileri çek
        val ctMatch   = Regex("""\\*"ciphertext\\*"\s*:\s*\\*"([^\\"]+)\\*"""").find(html)?.groupValues?.get(1)
        val ivMatch   = Regex("""\\*"iv\\*"\s*:\s*\\*"([^\\"]+)\\*"""").find(html)?.groupValues?.get(1)
        val saltMatch = Regex("""\\*"salt\\*"\s*:\s*\\*"([^\\"]+)\\*"""").find(html)?.groupValues?.get(1)
        val keyMatch  = Regex("""\\*"k\\*"\s*:\s*\\*"([A-Za-z0-9]{40,})\\*"""").find(html)?.groupValues?.get(1)

        val defaultPassphrase = "3hPn4uCjTVtfYWcjIcoJQ4cL1WWk1qxXI39egLYOmNv6IblA7eKJz68uU3eLzux1biZLCms0quEjTYniGv5z1JcKbNIsDQFSeIZOBZJz4is6pD7UyWDggWWzTLBQbHcQFpBQdClnuQaMNUHtLHTpzCvZy33p6I7wFBvL4fnXBYH84aUIyWGTRvM2G5cfoNf4705tO2kv"
        val passphrase = keyMatch ?: defaultPassphrase

        var iframeUrl = if (ctMatch != null && ivMatch != null && saltMatch != null) {
            Log.d("DiziPal", "--> Şifreli veri bulundu, decrypt işlemine geçiliyor...")
            decryptDizipalParams(ctMatch, ivMatch, saltMatch, passphrase)
        } else {
            // Fallback: Eski DOM veya doğrudan iframe ara
            val encryptedText = pageDoc.selectFirst("div[data-rm-k=true]")?.text() ?: ""
            if (encryptedText.isNotEmpty()) {
                decryptDizipalData(encryptedText)
            } else {
                Log.w("DiziPal", "--> DİKKAT: Şifreli veri DOM'da YOK! Fallback iframe aranıyor...")
                pageDoc.selectFirst("iframe")?.attr("src") ?: ""
            }
        }

        Log.d("DiziPal", "--> Iframe bağlantısı çözüldü")

        if (iframeUrl.isNotEmpty()) {
            if (iframeUrl.startsWith("//")) {
                iframeUrl = "https:$iframeUrl"
            } else if (iframeUrl.startsWith("://")) {
                iframeUrl = "https$iframeUrl"
            } else if (!iframeUrl.startsWith("http")) {
                iframeUrl = "https://$iframeUrl"
            }
            Log.d("DiziPal", "--> Iframe bağlantısı extractor'a gönderildi")

            var emitted = 0
            DizipalPlayer().getUrl(
                url = iframeUrl,
                referer = targetUrl,
                subtitleCallback = subtitleCallback,
                callback = { link ->
                    emitted++
                    callback(link)
                }
            )
            if (emitted == 0) throw IOException("DiziPal oynatıcı kaynak üretmedi: $targetUrl")
        } else {
            Log.e("DiziPal", "--> HATA: iframeUrl tamamen BOŞ. Video linki bulunamadı!")
            throw IOException("DiziPal oynatıcı bağlantısı bulunamadı")
        }
        return@withDiziPalSource true
    }

    private fun String.decodeHex(): ByteArray {
        check(length % 2 == 0) { "Hex string çift uzunlukta olmalıdır" }
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun decryptDizipalParams(ctHexOrB64: String, ivHex: String, saltHex: String, passphrase: String): String {
        return try {
            val salt = saltHex.decodeHex()
            val iv = ivHex.decodeHex()
            val ciphertext = android.util.Base64.decode(ctHexOrB64, android.util.Base64.DEFAULT)

            val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val spec = javax.crypto.spec.PBEKeySpec(passphrase.toCharArray(), salt, 999, 256)
            val secretKey = factory.generateSecret(spec)
            val secret = javax.crypto.spec.SecretKeySpec(secretKey.encoded, "AES")

            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secret, javax.crypto.spec.IvParameterSpec(iv))

            val decryptedBytes = cipher.doFinal(ciphertext)
            var finalUrl = String(decryptedBytes, Charsets.UTF_8).replace("\\/", "/")

            if (finalUrl.startsWith("//")) {
                finalUrl = "https:$finalUrl"
            } else if (finalUrl.startsWith("://")) {
                finalUrl = "https$finalUrl"
            } else if (!finalUrl.startsWith("http")) {
                finalUrl = "https://$finalUrl"
            }
            finalUrl
        } catch (e: Exception) {
            Log.e("DiziPal", "--> Decryption Hatası: ${e.message}")
            ""
        }
    }

    private fun decryptDizipalData(rawJsonText: String): String {
        return try {
            val passphrase = "3hPn4uCjTVtfYWcjIcoJQ4cL1WWk1qxXI39egLYOmNv6IblA7eKJz68uU3eLzux1biZLCms0quEjTYniGv5z1JcKbNIsDQFSeIZOBZJz4is6pD7UyWDggWWzTLBQbHcQFpBQdClnuQaMNUHtLHTpzCvZy33p6I7wFBvL4fnXBYH84aUIyWGTRvM2G5cfoNf4705tO2kv"

            val ctMatch = """"ciphertext"\s*:\s*"([^"]+)"""".toRegex().find(rawJsonText)?.groupValues?.get(1) 
                ?: return "".also { Log.e("DiziPal", "--> HATA: Regex 'ciphertext' değerini bulamadı!") }

            val ivMatch = """"iv"\s*:\s*"([^"]+)"""".toRegex().find(rawJsonText)?.groupValues?.get(1) 
                ?: return "".also { Log.e("DiziPal", "--> HATA: Regex 'iv' değerini bulamadı!") }

            val saltMatch = """"salt"\s*:\s*"([^"]+)"""".toRegex().find(rawJsonText)?.groupValues?.get(1) 
                ?: return "".also { Log.e("DiziPal", "--> HATA: Regex 'salt' değerini bulamadı!") }

            val salt = saltMatch.decodeHex()
            val iv = ivMatch.decodeHex()
            val ciphertext = android.util.Base64.decode(ctMatch, android.util.Base64.DEFAULT)

            val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val spec = javax.crypto.spec.PBEKeySpec(passphrase.toCharArray(), salt, 999, 256)
            val secretKey = factory.generateSecret(spec)
            val secret = javax.crypto.spec.SecretKeySpec(secretKey.encoded, "AES")

            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secret, javax.crypto.spec.IvParameterSpec(iv))

            val decryptedBytes = cipher.doFinal(ciphertext)
            var finalUrl = String(decryptedBytes, Charsets.UTF_8).replace("\\/", "/")

            if (finalUrl.startsWith("://")) {
                finalUrl = "https$finalUrl"
            } else if (finalUrl.startsWith("//")) {
                finalUrl = "https:$finalUrl"
            } else if (!finalUrl.startsWith("http")) {
                finalUrl = "https://$finalUrl"
            }

            finalUrl
        } catch (e: Exception) {
            Log.e("DiziPal", "--> HATA: Decryption sırasında Exception fırlatıldı! Mesaj: ${e.message}")
            ""
        }
    }

    private fun getHeaders(baseUrl: String): Map<String, String> {
        return mapOf(
            // cf_clearance çerezi, doğrulamayı geçen WebView'ın User-Agent'ına bağlıdır. Farklı bir UA
            // gönderilirse Cloudflare çerezi reddeder ve doğrulama sonsuz döngüye girer.
            "User-Agent" to (WebViewResolver.webViewUserAgent ?: FALLBACK_USER_AGENT),
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
            "Referer" to baseUrl
        )
    }

    companion object {
        private const val HTTP_TIMEOUT_S = 15L
        private const val CF_FAILED_MESSAGE =
            "DiziPal: site bu ağda hem uygulamayı hem tarayıcıyı engelliyor (Cloudflare). " +
                "\"Tarayıcıda aç\" ile siteyi bir kez açıp doğrulamayı tamamlayın, sonra \"Yeniden bağlan\"a basın."

        private const val FALLBACK_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        val SPEC = SourceSpec(
            key = "dizipal",
            identityMarker = "dizipal",
            probePath = "/",
            displayName = "DiziPal",
            acceptCloudflareChallenge = true,
        )
    }
}
