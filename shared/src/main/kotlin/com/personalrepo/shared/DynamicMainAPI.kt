package com.personalrepo.shared

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Adresi sources.json'dan gelen sağlayıcılar için taban sınıf.
 * Alt sınıflar mainUrl'u elle YAZMAZ; [withSource] içinde güncel adresi alır.
 */
abstract class DynamicMainAPI(protected val sourceSpec: SourceSpec) : MainAPI() {

    /** Çözümleme bitene dek geçerli olmayan yer tutucu; asıl adres [resolveBase] ile gelir. */
    override var mainUrl: String = "https://sources.invalid"

    protected suspend fun resolveBase(force: Boolean = false): String = withContext(Dispatchers.IO) {
        val result = SourcesRuntime.resolver.resolve(sourceSpec, force)
        val base = result.baseUrl
            ?: throw ErrorLoadingException("${sourceSpec.displayName}: ${result.message}")
        mainUrl = base
        base
    }

    /**
     * [block]'u güncel adresle çalıştırır. Hata alırsa önbelleği geçersiz kılıp adresi yeniden çözer;
     * adres değiştiyse bir kez daha dener. Böylece alan adı değişikliği sırasında kullanıcı bir şey yapmaz.
     */
    protected suspend fun <T> withSource(block: suspend (base: String) -> T): T {
        val base = resolveBase()
        return try {
            block(base)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val fresh = resolveBase(force = true)
            if (fresh != base) block(fresh) else throw e
        }
    }
}
