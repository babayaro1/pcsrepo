package com.personalrepo.openmovies

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.personalrepo.shared.SourcesDialog
import com.personalrepo.shared.SourcesRuntime

@CloudstreamPlugin
class OpenMoviesPlugin : Plugin() {
    override fun load(context: Context) {
        // sources.json'un GitHub adresi derleme zamanında GITHUB_REPOSITORY'den gelir;
        // kaynakların kendi adresleri ise yalnızca çalışma zamanında sources.json'dan okunur.
        SourcesRuntime.init(context, BuildConfig.SOURCES_URL)

        registerMainAPI(OpenMoviesProvider())

        // Eklenti ayarları: kaynak durumu + "Yenile" (önbelleği geçersiz kılar)
        openSettings = { ctx -> SourcesDialog.show(ctx, listOf(OpenMoviesProvider.SPEC)) }
    }
}
