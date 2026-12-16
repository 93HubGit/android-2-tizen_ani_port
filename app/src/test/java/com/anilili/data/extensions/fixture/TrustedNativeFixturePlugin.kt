package com.anilili.data.extensions.fixture

import android.content.Context
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorApi

/** Network-free JVM archive fixture. Never packaged as a source or used to claim DEX proof. */
class TrustedNativeFixturePlugin : Plugin() {
    private var owner: Context? = null

    init {
        val context = com.lagradost.cloudstream3.CloudStreamApp.getContext()
        val prefs = context?.getSharedPreferences("native_fixture", Context.MODE_PRIVATE)
        if (prefs?.getBoolean("constructor_parent", false) == true) {
            registerMainAPI(com.lagradost.cloudstream3.metaproviders.TraktProvider())
            registerExtractorAPI(com.lagradost.cloudstream3.extractors.Mediafire())
            val existing = com.lagradost.cloudstream3.APIHolder.allProviders.withLock {
                com.lagradost.cloudstream3.APIHolder.allProviders.first { it.mainUrl == "https://unrelated.example.invalid" }
            }
            registerMainAPI(existing)
            registerExtractorAPI(com.lagradost.cloudstream3.utils.extractorApis.first())
            check(!prefs.getBoolean("throw_constructor", false)) { "fixture constructor failure" }
        }
    }

    override fun load(context: Context) {
        owner = context
        val prefs = context.getSharedPreferences("native_fixture", Context.MODE_PRIVATE)
        if (prefs.getBoolean("sdk_write", false)) com.lagradost.cloudstream3.CloudStreamApp.setKey("login", "staged-native-fixture")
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
