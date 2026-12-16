package com.anilili.data.extensions.fixture

/** Parent-loaded test observation only; never included in the plugin archive or production APK. */
object NativeFixtureCapture {
    @Volatile var owner: com.lagradost.cloudstream3.plugins.BasePlugin? = null
    @Volatile var videoGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    @Volatile var videoDrained = false
}
