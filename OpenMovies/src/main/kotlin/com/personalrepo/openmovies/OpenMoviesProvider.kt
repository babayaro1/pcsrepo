package com.personalrepo.openmovies

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.personalrepo.shared.DynamicMainAPI
import com.personalrepo.shared.SourceSpec

/**
 * Örnek sağlayıcı. İçerik: Blender Vakfı'nın Creative Commons Attribution (CC-BY) lisanslı
 * açık filmleri (Sintel, Big Buck Bunny, Tears of Steel) — kullanımı serbesttir.
 *
 * Bu sınıfta alan adı YOKTUR. Filmlerin yalnızca kaynak üzerindeki göreli yolları vardır;
 * sunucu adresi sources.json içindeki "open_movies" anahtarından çalışma zamanında gelir.
 */
class OpenMoviesProvider : DynamicMainAPI(SPEC) {

    override var name = "Açık Filmler (Örnek)"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie)

    override val mainPage = mainPageOf("all" to "Açık Lisanslı Filmler (CC-BY)")

    private data class Film(
        val id: String,
        val title: String,
        val year: Int,
        val plot: String,
        /** Kaynak kökünden göreli yol; sunucu adresiyle birleştirilir. */
        val path: String,
        val quality: Int,
    )

    private val catalog = listOf(
        Film(
            id = "sintel-trailer",
            title = "Sintel (Fragman)",
            year = 2010,
            plot = "Blender Vakfı'nın Sintel filminin fragmanı. © Blender Foundation | durian.blender.org (CC-BY 3.0)",
            path = "/durian/trailer/sintel_trailer-720p.mp4",
            quality = Qualities.P720.value,
        ),
        Film(
            id = "bbb-trailer",
            title = "Big Buck Bunny (Fragman)",
            year = 2008,
            plot = "Blender Vakfı'nın Big Buck Bunny filminin fragmanı. © Blender Foundation | peach.blender.org (CC-BY 3.0)",
            path = "/peach/trailer/trailer_480p.mov",
            quality = Qualities.P480.value,
        ),
        Film(
            id = "tears-of-steel",
            title = "Tears of Steel",
            year = 2012,
            plot = "Blender Vakfı'nın bilim kurgu kısa filmi. © Blender Foundation | mango.blender.org (CC-BY 3.0)",
            path = "/demo/movies/ToS/tears_of_steel_720p.mov",
            quality = Qualities.P720.value,
        ),
    )

    /**
     * CloudStream, SearchResponse/LoadResponse adreslerini otomatik "https://<mainUrl>/<id>" biçimine
     * çevirebilir. Bu yüzden gelen değerden yalnızca son yol parçasını (kimliği) alıp eşleştiririz.
     */
    private fun findFilm(ref: String): Film? {
        val id = ref.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        return catalog.firstOrNull { it.id == id }
    }

    private fun Film.toSearchResponse(): SearchResponse =
        newMovieSearchResponse(title, id, TvType.Movie) { this.year = this@toSearchResponse.year }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // Adresi çözmek, kaynak erişilemiyorsa kullanıcıya anlamlı bir hata göstermeyi sağlar.
        resolveBase()
        return newHomePageResponse(request.name, catalog.map { it.toSearchResponse() }, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        return catalog.filter { it.title.contains(q, ignoreCase = true) }.map { it.toSearchResponse() }
    }

    override suspend fun load(url: String): LoadResponse {
        val film = findFilm(url) ?: throw ErrorLoadingException("Film bulunamadı: $url")
        return newMovieLoadResponse(film.title, film.id, TvType.Movie, film.id) {
            year = film.year
            plot = film.plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val film = findFilm(data) ?: return false
        return withSource { base ->
            callback(
                newExtractorLink(name, film.title, base + film.path, ExtractorLinkType.VIDEO) {
                    quality = film.quality
                }
            )
            true
        }
    }

    companion object {
        /**
         * Kimlik izi: yeni adres bu klasör listesinde "sintel_trailer-720p.mp4" dosyasını
         * sunmuyorsa yetkili kaynağın resmi adresi sayılmaz ve reddedilir.
         */
        val SPEC = SourceSpec(
            key = "open_movies",
            identityMarker = "sintel_trailer-720p.mp4",
            probePath = "/durian/trailer/",
            displayName = "Açık Filmler",
        )
    }
}
