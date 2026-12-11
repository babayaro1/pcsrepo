package com.personalrepo.jetfilmizle

import android.util.Log
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.personalrepo.shared.DynamicMainAPI
import com.personalrepo.shared.SourceSpec
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * JetFilmizle sağlayıcısı (referans: Kekik-cloudstream).
 *
 * Alan adı kodda tutulmaz; çalışma zamanında sources.json içindeki "jetfilmizle" anahtarından
 * çözümlenir ve doğrulanır.
 */
class JetFilmizleProvider : DynamicMainAPI(SPEC) {

    override var name = "JetFilmizle"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie)

    override val mainPage = mainPageOf(
        "/" to "Son Filmler",
        "/saglayici/netflix" to "Netflix",
        "/gunun-kesleri" to "Editörün Seçimi",
        "/yerli-filmler" to "Türk Filmleri",
        "/diziler" to "Diziler",
        "/nette-ilkler" to "Nette İlk Filmler",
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

    private fun Element.extractPosterUrl(): String? {
        val dataSrc = attr("data-src").takeIf { it.isNotBlank() }
        return fixUrlNull(dataSrc ?: attr("src"))
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = fixUrlNull(selectFirst("a")?.attr("href")) ?: return null
        var title = selectFirst(".card-title a")?.text()?.trim() ?: return null
        title = title.substringBeforeLast(" izle").trim()

        val posterUrl = selectFirst(".film-poster img")?.extractPosterUrl()
        val tvType = if (href.contains("/dizi/", ignoreCase = true)) TvType.TvSeries else TvType.Movie

        return newMovieSearchResponse(title, href, tvType) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        return withSource { base ->
            val path = request.data.trimEnd('/')
            val categoryUrl = if (path.isEmpty()) base else "$base$path"
            val pageUrl = if (page == 1) categoryUrl else "$categoryUrl/page/$page"
            val document = app.get(pageUrl).document
            val home = document.select("div.film-card").mapNotNull { it.toSearchResult() }
            newHomePageResponse(request.name, home)
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return withSource { base ->
            val document = app.post(
                "$base/arama?q=",
                referer = "$base/",
                data = mapOf("s" to query),
            ).document
            document.select("div.film-card").mapNotNull { it.toSearchResult() }
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        return withSource { base ->
            val targetUrl = resolveTargetUrl(base, url)
            val document = app.get(targetUrl).document

            val title = document.selectFirst("h1.film-title")?.ownText()?.trim()
                ?: document.selectFirst("h1.film-title")?.text()?.substringBefore("(")?.trim()
                ?: return@withSource null

            val poster = document.selectFirst("img.film-poster")?.extractPosterUrl()

            val traktUrl = document.selectFirst("a.trakt")?.attr("href")
            var year = traktUrl?.substringAfterLast("-")?.toIntOrNull()
            if (year == null) {
                val textMatch = Regex("""\b(19|20)\d{2}\b""").find(document.text())
                year = textMatch?.value?.toIntOrNull()
            }

            val description = document.selectFirst("div.description-text")?.text()?.trim()
            val tags = document.select("div.catss a, div.film-categories a").map { it.text().trim() }

            val actors = document.select("div.oyuncu, div.cast-item").mapNotNull {
                val actorName = it.selectFirst("div.name, span.actor-name")?.text()?.trim() ?: return@mapNotNull null
                val actorPoster = it.selectFirst("img")?.extractPosterUrl()
                Actor(actorName, actorPoster)
            }

            val recommendations = document.select("div#benzers article, div.film-card").mapNotNull {
                var recName = it.selectFirst(".card-title a")?.text()?.trim()
                    ?: it.selectFirst("h2 a, h3 a")?.text()?.trim()
                    ?: return@mapNotNull null
                recName = recName.substringBeforeLast(" izle").trim()

                val recHref = fixUrlNull(it.selectFirst("a")?.attr("href")) ?: return@mapNotNull null
                val recPosterUrl = it.selectFirst("img")?.extractPosterUrl()

                newMovieSearchResponse(recName, recHref, TvType.Movie) {
                    this.posterUrl = recPosterUrl
                }
            }

            newMovieLoadResponse(title, targetUrl, TvType.Movie, targetUrl) {
                this.posterUrl = poster
                this.year = year
                this.plot = description
                this.tags = tags
                this.recommendations = recommendations
                addActors(actors)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        return withSource { base ->
            val targetUrl = resolveTargetUrl(base, data)
            Log.d(TAG, "loadLinks » $targetUrl")

            val document = app.get(
                targetUrl,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Referer" to "$base/",
                ),
            ).document

            val filmId = document.selectFirst("input[name=film_id]")?.attr("value")
            Log.d(TAG, "film_id » $filmId")
            if (filmId.isNullOrBlank()) {
                Log.e(TAG, "film_id bulunamadı!")
                return@withSource false
            }

            val playerTypes = listOf("dublaj", "altyazili")
            val sourceButtons = document.select(".player-source-btn")
            val maxIndex = sourceButtons.mapNotNull { it.attr("data-source-index").toIntOrNull() }.maxOrNull() ?: 4

            for (playerType in playerTypes) {
                for (sourceIndex in 0..maxIndex) {
                    try {
                        Log.d(TAG, "jetplayer POST » film_id=$filmId source=$sourceIndex type=$playerType")

                        val responseText = app.post(
                            "$base/jetplayer",
                            headers = mapOf(
                                "User-Agent" to USER_AGENT,
                                "Referer" to targetUrl,
                                "X-Requested-With" to "XMLHttpRequest",
                                "Content-Type" to "application/x-www-form-urlencoded",
                            ),
                            data = mapOf(
                                "film_id" to filmId,
                                "source_index" to sourceIndex.toString(),
                                "player_type" to playerType,
                            ),
                        ).text

                        if (responseText.isBlank()) continue

                        val responseDoc = Jsoup.parse(responseText)
                        val iframeEl = responseDoc.selectFirst("iframe") ?: continue
                        var iframeSrc = iframeEl.attr("src").takeIf { it.isNotBlank() } ?: continue
                        if (iframeSrc.startsWith("//")) iframeSrc = "https:$iframeSrc"

                        Log.d(TAG, "iframe bulundu » $iframeSrc")
                        loadExtractor(iframeSrc, targetUrl, subtitleCallback, callback)
                    } catch (e: Exception) {
                        Log.e(TAG, "Kaynak yükleme hatası [idx=$sourceIndex type=$playerType]: ${e.message}")
                    }
                }
            }

            true
        }
    }

    companion object {
        private const val TAG = "JTF"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        val SPEC = SourceSpec(
            key = "jetfilmizle",
            identityMarker = "JetFilmizle",
            probePath = "/",
            displayName = "JetFilmizle",
        )
    }
}
