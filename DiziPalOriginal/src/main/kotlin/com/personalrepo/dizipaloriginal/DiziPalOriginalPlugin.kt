package com.personalrepo.dizipaloriginal

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.personalrepo.shared.SourcesDialog
import com.personalrepo.shared.SourcesRuntime

@CloudstreamPlugin
class DiziPalOriginalPlugin : Plugin() {
    override fun load(context: Context) {
        SourcesRuntime.init(context, BuildConfig.SOURCES_URL)

        registerMainAPI(DiziPalOriginalProvider())

        openSettings = { ctx -> SourcesDialog.show(ctx, listOf(DiziPalOriginalProvider.SPEC)) }
    }
}
