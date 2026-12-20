package com.anilili.data.extensions

import android.content.Context
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.CookieManagerCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.anilili.data.device.hasConservativeMemoryBudget
import com.lagradost.cloudstream3.PluginBrowserFactory
import com.lagradost.cloudstream3.PluginBrowserSession
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.Request

/** SDK browser only. Native code still has app permissions; this routes the managed helper. */
internal class NativeSourceBrowserFactory(private val owner: NativePrivateAccess,
    private val settingsDirectory: Boolean = false, private val browserProfiles: NativeBrowserProfiles? = null,
    private val cookies: NativePrivateAccess = owner) : PluginBrowserFactory {
    override suspend fun open(context: Context, request: Request): PluginBrowserSession {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(context.applicationContext === owner)
        check(cookies === owner || settingsDirectory && cookies is NativeSettingsCookieAccess && cookies.owner === owner)
        owner.requireCurrent(); requireSourceUrl(request.url)
        val store: ProfileStore?
        var name: String? = null
        if (settingsDirectory) {
            requireNativeSettingsBrowser(context)
            check(WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) { "Private browser cookie metadata is unavailable" }
            // NativeSettingsActivity configured this profile/package directory before SDK load.
            store = null
        } else {
            check(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) { "Private browser profiles are unavailable" }
            check(WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) { "Private browser cookie metadata is unavailable" }
            store = ProfileStore.getInstance()
        }
        var created: WebView? = null
        var published = false
        try {
            if (!settingsDirectory) {
                val stamp = requireNotNull(owner as? NativeSourcePreferences.NativePreferenceContext).stamp()
                requireNotNull(browserProfiles).reserve(stamp, nativeBrowserProfileAccess(requireNotNull(store)),
                    if (hasConservativeMemoryBudget(context)) 1 else 4, owner::requireCurrent) { name = it.name }
                checkNotNull(name)
            }
            owner.requireCurrent(); currentCoroutineContext().ensureActive()
            val browserView = WebView(context).also { created = it }
            name?.let { WebViewCompat.setProfile(browserView, it) }
            val manager = if (settingsDirectory) CookieManager.getInstance() else WebViewCompat.getProfile(browserView).cookieManager
            browserView.settings.allowFileAccess = false; browserView.settings.allowContentAccess = false
            val bridge = NativeBrowserCookieBridge(cookies, nativeBrowserCookieAccess(cookies, manager))
            bridge.beforeRequest(request, relevant = true)
            owner.requireCurrent(); currentCoroutineContext().ensureActive()
            val result = object : PluginBrowserSession {
                private val closed = AtomicBoolean(false)
                override val view = browserView
                override suspend fun beforeRequest(request: Request, relevant: Boolean) = bridge.beforeRequest(request, relevant)
                override suspend fun close() = withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (!closed.compareAndSet(false, true)) return@withContext
                    try { try { view.stopLoading() } finally { view.destroy() } }
                    finally {
                        try { withTimeout(3000) { bridge.finish() } }
                        finally { retire(store, name) }
                    }
                }
            }
            published = true
            return result
        } finally {
            if (!published) {
                try { created?.destroy() } finally { retire(store, name) }
            }
        }
    }
    private suspend fun retire(store: ProfileStore?, name: String?) = withContext(NonCancellable + Dispatchers.Main.immediate) {
        if (store != null && name != null) requireNotNull(browserProfiles).retire(name, nativeBrowserProfileAccess(store))
        Unit
    }
    override fun toString() = "NativeSourceBrowserFactory"
}

internal fun nativeBrowserProfileAccess(store: ProfileStore): NativeBrowserProfileAccess = object : NativeBrowserProfileAccess {
    override fun names(): List<String> { check(Looper.myLooper() == Looper.getMainLooper()); return store.allProfileNames.toList() }
    override fun delete(name: String) { check(Looper.myLooper() == Looper.getMainLooper()); store.deleteProfile(name) }
}

internal fun nativeBrowserCookieAccess(owner: NativePrivateAccess, manager: CookieManager): NativeBrowserCookieAccess =
    object : NativeBrowserCookieAccess {
        override suspend fun set(url: HttpUrl, cookie: Cookie) = withContext(Dispatchers.Main.immediate) {
            owner.requireCurrent()
            withTimeout(2000) { suspendCancellableCoroutine<Unit> { continuation ->
                manager.setCookie(url.toString(), cookie.toString()) { saved ->
                    if (continuation.isActive) {
                        if (saved) continuation.resume(Unit) else continuation.resumeWith(Result.failure(IllegalStateException("Private browser cookie was refused")))
                    }
                }
            } }
        }
        override fun info(url: HttpUrl): List<String> {
            owner.requireCurrent()
            check(WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO))
            return CookieManagerCompat.getCookieInfo(manager, url.toString())
        }
    }
