package com.personalrepo.jetfilmizle

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.personalrepo.shared.SourcesDialog
import com.personalrepo.shared.SourcesRuntime

@CloudstreamPlugin
class JetFilmizlePlugin : Plugin() {
    override fun load(context: Context) {
        SourcesRuntime.init(context, BuildConfig.SOURCES_URL)

        registerMainAPI(JetFilmizleProvider())
        registerExtractorAPI(PixelDrain())

        openSettings = { ctx -> SourcesDialog.show(ctx, listOf(JetFilmizleProvider.SPEC)) }
    }
}
