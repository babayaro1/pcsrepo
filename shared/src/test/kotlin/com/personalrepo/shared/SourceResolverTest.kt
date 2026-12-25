package com.personalrepo.shared

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SourceResolverTest {

    private val marker = "KIMLIK-IZI-123"
    private val spec = SourceSpec("movies", identityMarker = marker, probePath = "/probe")
    private val relaxed = UrlPolicy(allowHttp = true, allowPrivateHosts = true)

    private lateinit var github: TestSite   // sources.json'u sunan sahte GitHub
    private lateinit var siteA: TestSite    // eski/mevcut yetkili kaynak
    private lateinit var siteB: TestSite    // yeni adres
    private val sites = mutableListOf<TestSite>()
    private var now = 1_000_000L
    private val store = MemoryStore()

    @Before
    fun setUp() {
        github = TestSite().also { sites += it }
        siteA = TestSite().also { sites += it }
        siteB = TestSite().also { sites += it }
        siteA.route("/probe", body = "hoş geldiniz $marker")
        siteB.route("/probe", body = "hoş geldiniz $marker")
        setConfig("""{"movies":"${siteA.base}"}""")
    }

    @After
    fun tearDown() = sites.forEach { it.close() }

    private fun setConfig(json: String, status: Int = 200) = github.route("/sources.json", status, json)

    private fun resolver(timeoutMs: Int = 2_000, store: KeyValueStore = this.store) = SourceResolver(
        configUrl = github.base + "/sources.json",
        http = UrlConnectionFetcher(),
        store = store,
        policy = relaxed,
        clock = { now },
        ttlMs = 10 * 60 * 1000L,
        timeoutMs = timeoutMs,
    )

    // ------------------------------------------------------------------ temel akış

    @Test
    fun resolvesAndVerifiesAddressFromGitHubConfig() {
        val r = resolver().resolve(spec)
        assertEquals(siteA.base, r.baseUrl)
        assertEquals(Origin.VERIFIED_NOW, r.origin)
    }

    @Test
    fun configuredCandidateRemainsAvailableWhenStandardProbeIsBlocked() {
        siteA.route("/probe", status = 403, body = "Forbidden")
        val resolver = resolver()

        assertNull(resolver.resolve(spec).baseUrl)
        assertEquals(siteA.base, resolver.configuredCandidate(spec))
    }

    @Test
    fun secondCallWithinTtlUsesCacheWithoutNetwork() {
        val resolver = resolver()
        resolver.resolve(spec)
        val again = resolver.resolve(spec)
        assertEquals(Origin.VERIFIED_CACHE, again.origin)
        assertEquals(1, github.hits("/sources.json"))
        assertEquals(1, siteA.hits("/probe"))
    }

    @Test
    fun forceRefreshBypassesCacheAndPicksUpNewAddress() {
        val resolver = resolver()
        resolver.resolve(spec)

        // GitHub'da tek satır değişti: adres B oldu. Yeniden derleme yok, aynı resolver nesnesi.
        setConfig("""{"movies":"${siteB.base}"}""")
        assertEquals("TTL içinde önbellek eski adresi verir", siteA.base, resolver.resolve(spec).baseUrl)

        val forced = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteB.base, forced.baseUrl)
        assertEquals(Origin.VERIFIED_NOW, forced.origin)
        assertEquals(2, github.hits("/sources.json"))
    }

    @Test
    fun addressChangeIsPickedUpAfterTtlExpiresWithoutAnyUserAction() {
        val resolver = resolver()
        resolver.resolve(spec)
        setConfig("""{"movies":"${siteB.base}"}""")
        now += 11 * 60 * 1000L
        assertEquals(siteB.base, resolver.resolve(spec).baseUrl)
    }

    // ------------------------------------------------------------------ yeni adres doğrulama

    @Test
    fun newAddressWithoutIdentityMarkerIsRejectedAndLastGoodKept() {
        val resolver = resolver()
        resolver.resolve(spec)
        siteB.route("/probe", body = "bambaşka bir site")
        setConfig("""{"movies":"${siteB.base}"}""")

        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertEquals(Origin.LAST_GOOD, r.origin)
        assertTrue(r.message, r.message.contains("kimlik"))
    }

    @Test
    fun newAddressReturningHttpErrorIsRejected() {
        val resolver = resolver()
        resolver.resolve(spec)
        siteB.route("/probe", status = 503, body = marker)
        setConfig("""{"movies":"${siteB.base}"}""")

        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertEquals(Origin.LAST_GOOD, r.origin)
        assertTrue(r.message, r.message.contains("HTTP 503"))
    }

    @Test
    fun nonExistentDomainIsDetectedAsNxdomain() {
        val resolver = resolver()
        resolver.resolve(spec)
        setConfig("""{"movies":"http://alan-adi-yok-9f3k2.invalid"}""")

        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertEquals(Origin.LAST_GOOD, r.origin)
        assertTrue(r.message, r.message.contains("NXDOMAIN"))
    }

    @Test
    fun slowAddressTriggersTimeoutAndIsRejected() {
        val resolver = resolver(timeoutMs = 300)
        resolver.resolve(spec)
        siteB.route("/probe", body = marker, delayMs = 2_000)
        setConfig("""{"movies":"${siteB.base}"}""")

        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertTrue(r.message, r.message.contains("zaman aşımı"))
    }

    @Test
    fun redirectToAnotherHostIsNotFollowed() {
        val resolver = resolver()
        resolver.resolve(spec)
        // Aynı makineye işaret etse bile farklı ad (localhost) = farklı alan adı
        siteB.route("/probe", status = 302, location = "http://localhost:${siteA.base.substringAfterLast(':')}/probe")
        setConfig("""{"movies":"${siteB.base}"}""")

        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertEquals(Origin.LAST_GOOD, r.origin)
        assertTrue(r.message, r.message.contains("yönlendir"))
    }

    @Test
    fun failedCandidateIsNotRetriedOnEveryCallWithinBackoff() {
        val resolver = resolver()
        resolver.resolve(spec)
        siteB.route("/probe", status = 500)
        setConfig("""{"movies":"${siteB.base}"}""")
        resolver.resolve(spec, forceRefresh = true)
        resolver.resolve(spec)
        resolver.resolve(spec)
        assertEquals(1, siteB.hits("/probe"))
    }

    // ------------------------------------------------------------------ bozuk yapılandırma koruması

    @Test
    fun invalidJsonOnGitHubKeepsPreviousConfiguration() {
        val resolver = resolver()
        resolver.resolve(spec)
        setConfig("{ bozuk json ")
        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
    }

    @Test
    fun emptiedConfigFileKeepsPreviousConfiguration() {
        val resolver = resolver()
        resolver.resolve(spec)
        setConfig("{}")
        assertEquals(siteA.base, resolver.resolve(spec, forceRefresh = true).baseUrl)
    }

    @Test
    fun unreachableConfigAndDeadSourceStillServesLastVerifiedAddress() {
        val resolver = resolver()
        resolver.resolve(spec)
        setConfig("hata", status = 500)
        siteA.route("/probe", status = 503)

        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertEquals(Origin.LAST_GOOD, r.origin)
    }

    @Test
    fun lastVerifiedConfigurationSurvivesAppRestartWhenGitHubIsDown() {
        resolver().resolve(spec)

        // "Uygulama yeniden başladı": yeni çözümleyici, aynı kalıcı depo, GitHub erişilemiyor.
        setConfig("kapalı", status = 502)
        val restarted = resolver().resolve(spec)
        assertEquals(siteA.base, restarted.baseUrl)
    }

    @Test
    fun noConfigAndNoHistoryGivesClearNoneResult() {
        setConfig("kapalı", status = 500)
        val r = resolver(store = MemoryStore()).resolve(spec)
        assertNull(r.baseUrl)
        assertEquals(Origin.NONE, r.origin)
        assertFalse(r.ok)
        assertTrue(r.message, r.message.contains("HTTP 500"))
    }

    @Test
    fun firstRunWithUnverifiableCandidateYieldsNone() {
        siteA.route("/probe", body = "yanlış site")
        val r = resolver(store = MemoryStore()).resolve(spec)
        assertEquals(Origin.NONE, r.origin)
    }

    @Test
    fun removedKeyFallsBackToLastGood() {
        val resolver = resolver()
        resolver.resolve(spec)
        setConfig("""{"other":"${siteB.base}"}""")
        val r = resolver.resolve(spec, forceRefresh = true)
        assertEquals(siteA.base, r.baseUrl)
        assertTrue(r.message, r.message.contains("anahtarı yok"))
    }

    // ------------------------------------------------------------------ bağımsızlık

    @Test
    fun oneSourceFailingDoesNotAffectAnother() {
        val good = SourceSpec("good", marker, "/probe")
        val bad = SourceSpec("bad", marker, "/probe")
        siteB.route("/probe", status = 500)
        setConfig("""{"good":"${siteA.base}","bad":"${siteB.base}"}""")

        val resolver = resolver()
        val results = resolver.refreshAll(listOf(bad, good))

        assertEquals(Origin.NONE, results[0].origin)
        assertEquals(Origin.VERIFIED_NOW, results[1].origin)
        assertEquals(siteA.base, results[1].baseUrl)
        assertNotNull(resolver.lastResult("bad"))
    }

    @Test
    fun oneBadAddressLineDoesNotBlockOtherSources() {
        setConfig("""{"movies":"${siteA.base}","broken":"not a url"}""")
        assertEquals(siteA.base, resolver().resolve(spec).baseUrl)
    }

    @Test
    fun specWithoutIdentityMarkerIsNotAllowed() {
        try {
            SourceSpec("x", identityMarker = " ")
            org.junit.Assert.fail("IllegalArgumentException beklenirdi")
        } catch (e: IllegalArgumentException) {
            // beklenen: kimlik izi olmadan adres doğrulanamaz
        }
    }
}
