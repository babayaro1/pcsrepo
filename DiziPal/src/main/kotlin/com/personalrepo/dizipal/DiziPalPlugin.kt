package com.personalrepo.dizipal

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.personalrepo.shared.BrowserFetcher
import com.personalrepo.shared.SourcesDialog
import com.personalrepo.shared.SourcesRuntime

@CloudstreamPlugin
class DiziPalPlugin : Plugin() {
    override fun load(context: Context) {
        SourcesRuntime.init(context, BuildConfig.SOURCES_URL)
        BrowserFetcher.init(context)
        DiziPalDomainFallback.init(context)

        registerMainAPI(DiziPalProvider())
        registerExtractorAPI(DizipalPlayer())

        openSettings = { ctx ->
            SourcesDialog.show(ctx, listOf(DiziPalProvider.SPEC), versionLabel = BuildConfig.PLUGIN_VERSION)
        }
    }
}
