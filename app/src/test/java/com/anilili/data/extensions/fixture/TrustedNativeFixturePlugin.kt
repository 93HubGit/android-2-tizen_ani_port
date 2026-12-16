package com.anilili.data.extensions.fixture

import android.content.Context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorApi

/** Network-free JVM archive fixture. Never packaged as a source or used to claim DEX proof. */
class TrustedNativeFixturePlugin : Plugin() {
    private var owner: Context? = null

    override fun load(context: Context) {
        owner = context
        val prefs = context.getSharedPreferences("native_fixture", Context.MODE_PRIVATE)
        check(!prefs.getBoolean("needs_resources", false) || resources != null)
        registerMainAPI(First())
        registerMainAPI(Second())
        registerExtractorAPI(Extractor())
        if (prefs.getBoolean("invalidate_on_load", false)) prefs.edit().putBoolean("valid", false).commit()
        check(!prefs.getBoolean("throw_load", false)) { "fixture load failure" }
    }

    override fun beforeUnload() {
        val prefs = owner?.getSharedPreferences("native_fixture", Context.MODE_PRIVATE) ?: return
        prefs.edit().putInt("unloads", prefs.getInt("unloads", 0) + 1).commit()
        check(!prefs.getBoolean("throw_unload", false)) { "fixture unload failure" }
    }

    class First : MainAPI() {
        override var name = "Shared display name"
        override var mainUrl = "https://first.example.invalid"
        override suspend fun search(query: String): List<SearchResponse> {
            check(query == "fixture-query")
            return emptyList()
        }
    }
    class Second : MainAPI() {
        override var name = "Shared display name"
        override var mainUrl = "https://second.example.invalid"
    }
    class Extractor : ExtractorApi() {
        override val name = "Owned fixture extractor"
        override val mainUrl = "https://extractor.example.invalid"
        override val requiresReferer = false
    }
}
