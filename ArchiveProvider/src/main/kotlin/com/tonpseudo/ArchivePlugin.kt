package com.tonpseudo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/** Point d'entrée : CloudStream charge cette classe et enregistre le provider. */
@CloudstreamPlugin
class ArchivePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(ArchiveProvider())
    }
}
