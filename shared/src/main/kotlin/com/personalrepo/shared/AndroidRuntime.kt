package com.personalrepo.shared

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/** SharedPreferences tabanlı kalıcı depo: son doğrulanmış yapılandırma uygulama yeniden açılsa da korunur. */
class PrefsStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    override fun remove(key: String) { prefs.edit().remove(key).apply() }
}

/** Eklenti başına tek bir [SourceResolver]. Plugin.load() içinde [init] çağrılır. */
object SourcesRuntime {
    @Volatile
    private var instance: SourceResolver? = null

    fun init(context: Context, configUrl: String) {
        if (instance != null) return
        synchronized(this) {
            if (instance != null) return
            val prefs = context.applicationContext.getSharedPreferences("personal_repo_sources", Context.MODE_PRIVATE)
            instance = SourceResolver(
                configUrl = configUrl,
                http = UrlConnectionFetcher(),
                store = PrefsStore(prefs),
                log = { Log.d("PersonalRepo", it) },
            )
        }
    }

    val resolver: SourceResolver
        get() = instance ?: throw IllegalStateException("SourcesRuntime.init() çağrılmadı")
}

/** Eklenti ayarları: kaynak durumunu gösterir, "Yenile" ile önbelleği geçersiz kılıp yeniden çeker. */
object SourcesDialog {
    fun show(context: Context, specs: List<SourceSpec>, force: Boolean = false, versionLabel: String? = null) {
        val ui = Handler(Looper.getMainLooper())
        ui.post {
            Toast.makeText(
                context,
                if (force) "Yapılandırma yeniden indiriliyor…" else "Kaynaklar kontrol ediliyor…",
                Toast.LENGTH_SHORT,
            ).show()
        }
        Thread {
            val lines = specs.map { spec ->
                val r = try {
                    SourcesRuntime.resolver.resolve(spec, forceRefresh = force)
                } catch (e: Exception) {
                    null
                }
                val head = "• ${spec.displayName}"
                if (r == null) "$head\n  hata: çözümleyici başlatılamadı"
                else "$head\n  adres: ${r.baseUrl ?: "yok"}\n  durum: ${r.origin}\n  ${r.message}"
            }
            ui.post {
                try {
                    AlertDialog.Builder(context)
                        .setTitle(if (versionLabel != null) "Kaynak durumu · $versionLabel" else "Kaynak durumu")
                        .setMessage(
                            (listOfNotNull(versionLabel?.let { "Eklenti sürümü: $it" }) + lines).joinToString("\n\n")
                        )
                        .setPositiveButton("Yenile") { _, _ -> show(context, specs, force = true, versionLabel = versionLabel) }
                        .setNegativeButton("Kapat", null)
                        .show()
                } catch (e: Exception) {
                    Log.w("PersonalRepo", "Ayar penceresi gösterilemedi: ${e.message}")
                }
            }
        }.start()
    }
}
