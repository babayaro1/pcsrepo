package com.personalrepo.hdfilmcehennemi

import android.util.Log
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.base64Decode
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.personalrepo.shared.DynamicMainAPI
import com.personalrepo.shared.SourceSpec
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class HDFilmCehennemiProvider : DynamicMainAPI(SPEC) {

    override var name = "HDFilmCehennemi"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // Cloudflare tek tek çözülsün; paralel 14 istek CloudflareKiller'ı kilitlemesin
    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 150L
    override var sequentialMainPageScrollDelay = 150L

    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val interceptor by lazy { CloudflareInterceptor(cloudflareKiller) }
    private val mapper by lazy { jacksonObjectMapper() }

    class CloudflareInterceptor(private val cloudflareKiller: CloudflareKiller) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val response = chain.proceed(request)
            val isCfHeader = response.header("Cf-Mitigated").equals("challenge", ignoreCase = true)
            val bodyText = response.peekBody(1024 * 1024).string()

            if (isCfHeader ||
                bodyText.contains("Just a moment", ignoreCase = true) ||
                bodyText.contains("challenges.cloudflare.com", ignoreCase = true) ||
                bodyText.contains("cf-chl-", ignoreCase = true)
            ) {
                response.close()
                return cloudflareKiller.intercept(chain)
            }

            return response
        }
    }

    override val mainPage = mainPageOf(
        "/" to "Yeni Eklenen Filmler",
        "/yabancidiziizle-2" to "Yeni Eklenen Diziler",
        "/category/tavsiye-filmler-izle2" to "Tavsiye Filmler",
        "/imdb-7-puan-uzeri-filmler" to "IMDB 7+ Filmler",
        "/en-cok-yorumlananlar-1" to "En Çok Yorumlananlar",
        "/en-cok-begenilen-filmleri-izle" to "En Çok Beğenilenler",
        "/tur/aile-filmleri-izleyin-6" to "Aile Filmleri",
        "/tur/aksiyon-filmleri-izleyin-3" to "Aksiyon Filmleri",
        "/tur/animasyon-filmlerini-izleyin-4" to "Animasyon Filmleri",
        "/tur/belgesel-filmlerini-izle-1" to "Belgesel Filmleri",
        "/tur/bilim-kurgu-filmlerini-izleyin-2" to "Bilim Kurgu Filmleri",
        "/tur/komedi-filmlerini-izleyin-1" to "Komedi Filmleri",
        "/tur/korku-filmlerini-izle-2/" to "Korku Filmleri",
        "/tur/romantik-filmleri-izle-1" to "Romantik Filmleri",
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

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse = withSource { base ->
        val baseCategoryUrl = resolveTargetUrl(base, request.data)
        val targetUrl = if (page > 1) "${baseCategoryUrl.trimEnd('/')}/page/$page" else baseCategoryUrl
        val document = app.get(
            targetUrl,
            timeout = 15000,
            interceptor = interceptor,
            headers = getHeaders(base),
        ).document
        val home = document.select("div.section-content a.poster").mapNotNull { it.toSearchResult() }
        newHomePageResponse(request.name, home)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val title = selectFirst("strong.poster-title")?.text() ?: return null
        val href = fixUrlNull(attr("href")) ?: return null
        val posterUrl = fixUrlNull(selectFirst("img")?.attr("data-src"))

        return newMovieSearchResponse(title, href, TvType.Movie) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun search(query: String): List<SearchResponse> = withSource { base ->
        val responseText = app.get(
            "$base/search?q=$query",
            headers = mapOf("X-Requested-With" to "fetch"),
            interceptor = interceptor,
        ).text

        val response = runCatching { mapper.readValue<Results>(responseText) }.getOrNull()
            ?: return@withSource emptyList()
        val searchResults = mutableListOf<SearchResponse>()

        response.results.forEach { resultHtml ->
            val document = Jsoup.parse(resultHtml)
            val title = document.selectFirst("h4.title")?.text() ?: return@forEach
            val href = fixUrlNull(document.selectFirst("a")?.attr("href")) ?: return@forEach
            val posterUrl = fixUrlNull(document.selectFirst("img")?.attr("src"))
                ?: fixUrlNull(document.selectFirst("img")?.attr("data-src"))

            searchResults.add(
                newMovieSearchResponse(title, href, TvType.Movie) {
                    this.posterUrl = posterUrl?.replace("/thumb/", "/list/")
                }
            )
        }

        searchResults
    }

    override suspend fun load(url: String): LoadResponse? = withSource { base ->
        val targetUrl = resolveTargetUrl(base, url)
        val document = app.get(targetUrl, interceptor = interceptor).document

        val title = document.selectFirst("h1.section-title")?.text()?.substringBefore(" izle")
            ?: return@withSource null
        val poster = fixUrlNull(document.select("aside.post-info-poster img.lazyload").lastOrNull()?.attr("data-src"))
        val tags = document.select("div.post-info-genres a").map { it.text() }
        val year = document.selectFirst("div.post-info-year-country a")?.text()?.trim()?.toIntOrNull()
        val tvType = if (document.select("div.seasons").isEmpty()) TvType.Movie else TvType.TvSeries
        val description = document.selectFirst("article.post-info-content > p")?.text()?.trim()
        val score = Score.from10(
            document.selectFirst("div.post-info-imdb-rating span")?.text()?.substringBefore("(")?.trim()
        )
        val actors = document.select("div.post-info-cast a").mapNotNull {
            val actorName = it.selectFirst("strong")?.text() ?: return@mapNotNull null
            Actor(actorName, it.select("img").attr("data-src"))
        }

        val recommendations = document.select("div.section-slider-container div.slider-slide").mapNotNull {
            val recName = it.selectFirst("a")?.attr("title") ?: return@mapNotNull null
            val recHref = fixUrlNull(it.selectFirst("a")?.attr("href")) ?: return@mapNotNull null
            val recPosterUrl = fixUrlNull(it.selectFirst("img")?.attr("data-src"))
                ?: fixUrlNull(it.selectFirst("img")?.attr("src"))

            newTvSeriesSearchResponse(recName, recHref, TvType.TvSeries) {
                this.posterUrl = recPosterUrl
            }
        }

        val trailer = document.selectFirst("div.post-info-trailer button")
            ?.attr("data-modal")
            ?.substringAfter("trailer/")
            ?.takeIf { it.isNotBlank() }
            ?.let { "https://www.youtube.com/embed/$it" }

        if (tvType == TvType.TvSeries) {
            val episodes = document.select("div.seasons-tab-content a").mapNotNull {
                val epName = it.selectFirst("h4")?.text()?.trim() ?: return@mapNotNull null
                val epHref = fixUrlNull(it.attr("href")) ?: return@mapNotNull null
                val epEpisode = Regex("""(\d+)\. ?Bölüm""").find(epName)?.groupValues?.get(1)?.toIntOrNull()
                val epSeason = Regex("""(\d+)\. ?Sezon""").find(epName)?.groupValues?.get(1)?.toIntOrNull() ?: 1

                newEpisode(epHref) {
                    this.name = epName
                    this.season = epSeason
                    this.episode = epEpisode
                }
            }

            newTvSeriesLoadResponse(title, targetUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.year = year
                this.plot = description
                this.tags = tags
                this.score = score
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
            }
        } else {
            newMovieLoadResponse(title, targetUrl, TvType.Movie, targetUrl) {
                this.posterUrl = poster
                this.year = year
                this.plot = description
                this.tags = tags
                this.score = score
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
            }
        }
    }

    private suspend fun invokeLocalSource(
        base: String,
        source: String,
        url: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val script = app.get(url, referer = "$base/", interceptor = interceptor).document
            .select("script")
            .find { it.data().contains("sources:") }
            ?.data() ?: return
        val videoData = getAndUnpack(script).substringAfter("file_link=\"").substringBefore("\";")
        val subData = script.substringAfter("tracks: [").substringBefore("]")

        callback.invoke(
            newExtractorLink(
                source = source,
                name = source,
                url = base64Decode(videoData),
                type = INFER_TYPE,
            ) {
                this.referer = "$base/"
                this.quality = Qualities.Unknown.value
            }
        )

        runCatching { mapper.readValue<List<SubSource>>("[$subData]") }
            .getOrNull()
            ?.filter { it.kind == "captions" }
            ?.forEach {
                subtitleCallback.invoke(
                    newSubtitleFile(it.label.toString(), fixUrl(it.file.toString()))
                )
            }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean = withSource { base ->
        val targetUrl = resolveTargetUrl(base, data)
        Log.d(TAG, "data » $targetUrl")
        val document = app.get(targetUrl, interceptor = interceptor).document

        document.select("div.alternative-links").map { element ->
            element to element.attr("data-lang").uppercase()
        }.forEach { (element, langCode) ->
            element.select("button.alternative-link").map { button ->
                button.text().replace("(HDrip Xbet)", "").trim() + " $langCode" to button.attr("data-video")
            }.forEach { (source, videoID) ->
                val apiGet = app.get(
                    "$base/video/$videoID/",
                    headers = mapOf(
                        "Content-Type" to "application/json",
                        "X-Requested-With" to "fetch",
                    ),
                    referer = targetUrl,
                    interceptor = interceptor,
                ).text

                var iframe = Regex("""data-src=\\"([^"]+)""").find(apiGet)?.groupValues?.get(1)?.replace("\\", "")
                    ?: return@forEach
                if (iframe.contains("?rapidrame_id=")) {
                    iframe = "$base/playerr/" + iframe.substringAfter("?rapidrame_id=")
                }

                Log.d(TAG, "$source » $videoID » $iframe")
                invokeLocalSource(base, source, iframe, subtitleCallback, callback)
            }
        }

        true
    }

    private fun getHeaders(baseUrl: String): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
        "Referer" to "${baseUrl.trimEnd('/')}/",
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class SubSource(
        @JsonProperty("file") val file: String? = null,
        @JsonProperty("label") val label: String? = null,
        @JsonProperty("kind") val kind: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Results(
        @JsonProperty("results") val results: List<String> = arrayListOf(),
    )

    companion object {
        private const val TAG = "HDCH"

        val SPEC = SourceSpec(
            key = "hdfilmcehennemi",
            identityMarker = "hdfilmcehennemi",
            probePath = "/",
            displayName = "HDFilmCehennemi",
            acceptCloudflareChallenge = true,
        )
    }
}
