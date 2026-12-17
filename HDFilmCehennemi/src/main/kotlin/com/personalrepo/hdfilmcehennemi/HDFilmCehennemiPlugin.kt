package com.personalrepo.hdfilmcehennemi

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.personalrepo.shared.SourcesDialog
import com.personalrepo.shared.SourcesRuntime

@CloudstreamPlugin
class HDFilmCehennemiPlugin : Plugin() {
    override fun load(context: Context) {
        SourcesRuntime.init(context, BuildConfig.SOURCES_URL)

        registerMainAPI(HDFilmCehennemiProvider())

        openSettings = { ctx -> SourcesDialog.show(ctx, listOf(HDFilmCehennemiProvider.SPEC)) }
    }
}
