package com.personalrepo.shared

import java.util.concurrent.ConcurrentHashMap

/**
 * Bir içerik kaynağının tanımı. Adres BURADA YOKTUR; adres yalnızca GitHub'daki sources.json'da durur.
 *
 * @param key sources.json içindeki anahtar
 * @param identityMarker yeni adresin gerçekten aynı yetkili kaynağa ait olduğunu kanıtlayan,
 *        probePath sayfasında bulunması zorunlu metin. Alan adı değişse bile aynı kalan bir ize
 *        (site başlığı, dosya adı, API alanı vb.) işaret etmelidir. Adres değişikliği, bu iz
 *        bulunmadıkça kabul edilmez.
 * @param probePath doğrulama isteğinin atılacağı yol
 */
data class SourceSpec(
    val key: String,
    val identityMarker: String,
    val probePath: String = "/",
    val displayName: String = key,
    val acceptCloudflareChallenge: Boolean = false,
) {
    init {
        require(identityMarker.isNotBlank()) { "identityMarker boş olamaz: adres doğrulaması için zorunlu" }
    }
}

enum class Origin {
    /** Az önce ağ üzerinden doğrulandı. */
    VERIFIED_NOW,

    /** Yakın zamanda doğrulanmıştı; önbellekten verildi. */
    VERIFIED_CACHE,

    /** Güncel adres kullanılamadı; son doğrulanmış adrese dönüldü. */
    LAST_GOOD,

    /** Hiç doğrulanmış adres yok. */
    NONE,
}

data class Resolution(
    val key: String,
    val baseUrl: String?,
    val origin: Origin,
    val message: String,
) {
    val ok: Boolean get() = baseUrl != null
}

/**
 * sources.json'dan kaynak adreslerini çözer.
 *
 *  - Yapılandırma GitHub'dan çekilir ve [ttlMs] süresince önbellekte tutulur; forceRefresh önbelleği atlar.
 *  - Aday adres önce doğrulanır (https, DNS, zaman aşımı, HTTP durumu, kimlik izi); geçemezse
 *    son doğrulanmış adres kullanılır.
 *  - Bozuk/ulaşılamayan sources.json son geçerli yapılandırmayı bozmaz.
 *  - Her kaynak kendi kilidiyle çalışır; bir kaynağın hatası ya da yavaşlığı diğerini etkilemez.
 *
 * İş parçacığı güvenlidir. Bloklayan I/O yapar; çağıran arka plan iş parçacığında çalıştırmalıdır.
 */
class SourceResolver(
    private val configUrl: String,
    private val http: HttpFetcher,
    private val store: KeyValueStore,
    private val policy: UrlPolicy = UrlPolicy(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val log: (String) -> Unit = {},
) {
    private class ConfigSnapshot(
        val accepted: Map<String, String>,
        val rejected: Map<String, String>,
        val fetchedAt: Long,
        val note: String,
    )

    private val configLock = Any()
    private var memConfig: ConfigSnapshot? = null
    private val keyLocks = ConcurrentHashMap<String, Any>()
    private val lastResults = ConcurrentHashMap<String, Resolution>()

    /** Aday adres doğrulaması başarısız olduysa kısa süre tekrar denemeyi önler. key -> (aday, zaman) */
    private val recentFailures = ConcurrentHashMap<String, Pair<String, Long>>()

    fun resolve(spec: SourceSpec, forceRefresh: Boolean = false): Resolution {
        val lock = keyLocks.getOrPut(spec.key) { Any() }
        return synchronized(lock) {
            val result = try {
                doResolve(spec, forceRefresh)
            } catch (e: Exception) {
                // Hiçbir istisna çağırana (dolayısıyla diğer kaynaklara) sızmaz.
                log("[${spec.key}] beklenmeyen hata: ${e.javaClass.simpleName}: ${e.message}")
                fallback(spec, "beklenmeyen hata: ${e.message ?: e.javaClass.simpleName}")
            }
            lastResults[spec.key] = result
            log("[${spec.key}] ${result.origin} ${result.baseUrl ?: "-"} :: ${result.message}")
            result
        }
    }

    /** Son bilinen sonuçlar (ayar ekranı için). */
    fun lastResult(key: String): Resolution? = lastResults[key]

    /** Yapılandırmadaki aday adresi döndürür; ağ üzerinden site doğrulaması YAPMAZ.
     * Çağıran, bu adresi kullanmadan önce kendi doğrulamasını yapmak zorundadır.
     */
    fun configuredCandidate(spec: SourceSpec): String? = loadConfig(false).accepted[spec.key]

    /** Önbelleği geçersiz kılarak tüm kaynakları yeniden çözer. Her kaynak bağımsızdır. */
    fun refreshAll(specs: List<SourceSpec>): List<Resolution> = specs.map { resolve(it, forceRefresh = true) }

    // ---------------------------------------------------------------- iç işleyiş

    private fun doResolve(spec: SourceSpec, force: Boolean): Resolution {
        val now = clock()
        val cfg = loadConfig(force)
        val good = store.get(urlKey(spec.key))
        val goodAt = store.get(atKey(spec.key))?.toLongOrNull()

        val candidate = cfg.accepted[spec.key]
        if (candidate == null) {
            val why = cfg.rejected[spec.key]?.let { "sources.json'daki adres geçersiz: $it" }
                ?: if (cfg.accepted.isEmpty()) cfg.note else "sources.json içinde '${spec.key}' anahtarı yok"
            return fallback(spec, why)
        }

        if (!force && candidate == good && goodAt != null && now - goodAt in 0 until ttlMs) {
            return Resolution(spec.key, good, Origin.VERIFIED_CACHE, "önbellekten (doğrulanmış)")
        }

        if (!force) {
            val failed = recentFailures[spec.key]
            if (failed != null && failed.first == candidate && now - failed.second in 0 until FAILURE_BACKOFF_MS) {
                return lastResults[spec.key] ?: fallback(spec, "yakın zamanda doğrulanamadı")
            }
        }

        val failure = verify(candidate, spec)
        if (failure == null) {
            recentFailures.remove(spec.key)
            store.put(urlKey(spec.key), candidate)
            store.put(atKey(spec.key), now.toString())
            val changed = if (good != null && good != candidate) " (adres değişti: $good → $candidate)" else ""
            return Resolution(spec.key, candidate, Origin.VERIFIED_NOW, "doğrulandı$changed")
        }

        recentFailures[spec.key] = candidate to now
        return fallback(spec, "adres $candidate doğrulanamadı: $failure")
    }

    private fun fallback(spec: SourceSpec, reason: String): Resolution {
        val good = store.get(urlKey(spec.key))
        return if (good != null) {
            Resolution(spec.key, good, Origin.LAST_GOOD, "$reason — son doğrulanmış adres kullanılıyor")
        } else {
            Resolution(spec.key, null, Origin.NONE, "$reason — kullanılabilir doğrulanmış adres yok")
        }
    }

    /** null = doğrulandı; aksi halde başarısızlık nedeni. */
    private fun verify(candidate: String, spec: SourceSpec): String? {
        val path = if (spec.probePath.startsWith("/")) spec.probePath else "/${spec.probePath}"
        val response = try {
            http.get(
                candidate + path,
                timeoutMs = timeoutMs,
                noCache = true,
                sameHostRedirectsOnly = true,
                maxBytes = PROBE_MAX_BYTES,
            )
        } catch (e: FetchException) {
            return describe(e)
        }
        if (response.status !in 200..299) {
            val isCfChallenge = spec.acceptCloudflareChallenge &&
                response.status in listOf(403, 503) &&
                (response.body.contains("challenges.cloudflare.com", ignoreCase = true) ||
                    response.body.contains("Just a moment", ignoreCase = true) ||
                    response.body.contains("cf-chl-", ignoreCase = true))
            if (isCfChallenge) return null
            return "HTTP ${response.status}"
        }
        if (!response.body.contains(spec.identityMarker, ignoreCase = true)) {
            return "kimlik doğrulaması başarısız: sayfa beklenen içeriği taşımıyor, adres yetkili kaynağa ait görünmüyor"
        }
        return null
    }

    private fun describe(e: FetchException): String = when (e.kind) {
        FetchException.Kind.DNS -> "alan adı çözümlenemedi (NXDOMAIN/DNS hatası)"
        FetchException.Kind.TIMEOUT -> "bağlantı zaman aşımı (${timeoutMs} ms)"
        FetchException.Kind.TLS -> "TLS/sertifika hatası"
        FetchException.Kind.REDIRECT -> e.message ?: "yönlendirme hatası"
        FetchException.Kind.IO -> e.message ?: "bağlantı hatası"
    }

    private fun loadConfig(force: Boolean): ConfigSnapshot = synchronized(configLock) {
        val now = clock()
        val cached = memConfig
        if (!force && cached != null && now - cached.fetchedAt in 0 until ttlMs) return cached

        val snapshot = try {
            val url = if (force) {
                configUrl + (if ('?' in configUrl) "&" else "?") + "nocache=$now"
            } else {
                configUrl
            }
            val response = http.get(
                url,
                timeoutMs = timeoutMs,
                noCache = true,
                sameHostRedirectsOnly = false,
                maxBytes = SourcesParser.MAX_BYTES,
            )
            if (response.status !in 200..299) throw ConfigException("sources.json alınamadı: HTTP ${response.status}")
            if (response.truncated) throw ConfigException("sources.json çok büyük")

            val parsed = SourcesParser.parse(response.body, policy)
            store.put(KEY_CONFIG_RAW, response.body)
            ConfigSnapshot(parsed.accepted, parsed.rejected, now, "güncel yapılandırma alındı")
        } catch (e: Exception) {
            val reason = when (e) {
                is FetchException -> describe(e)
                is ConfigException -> e.message ?: "geçersiz yapılandırma"
                else -> e.message ?: e.javaClass.simpleName
            }
            log("sources.json kullanılamadı: $reason")
            val previous = cached ?: restoreFromStore()
            // Başarısızlıkta kısa süre sonra yeniden dene (ttl'nin tamamını bekleme).
            val retryAt = now - ttlMs + CONFIG_RETRY_MS
            ConfigSnapshot(
                previous?.accepted ?: emptyMap(),
                previous?.rejected ?: emptyMap(),
                retryAt,
                "sources.json kullanılamadı ($reason); son geçerli yapılandırma kullanılıyor",
            )
        }
        memConfig = snapshot
        snapshot
    }

    private fun restoreFromStore(): ConfigSnapshot? {
        val raw = store.get(KEY_CONFIG_RAW) ?: return null
        return try {
            val parsed = SourcesParser.parse(raw, policy)
            ConfigSnapshot(parsed.accepted, parsed.rejected, 0L, "kayıtlı yapılandırma")
        } catch (e: ConfigException) {
            null
        }
    }

    private fun urlKey(key: String) = "src.$key.url"
    private fun atKey(key: String) = "src.$key.verifiedAt"

    companion object {
        const val DEFAULT_TTL_MS = 10 * 60 * 1000L
        const val DEFAULT_TIMEOUT_MS = 8_000
        private const val FAILURE_BACKOFF_MS = 30_000L
        private const val CONFIG_RETRY_MS = 30_000L
        private const val PROBE_MAX_BYTES = 512 * 1024
        private const val KEY_CONFIG_RAW = "cfg.raw"
    }
}
