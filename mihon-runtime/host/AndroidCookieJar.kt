// SPDX-License-Identifier: Apache-2.0
// Adapted from the pinned Tachiyomi/Mihon host API; see UPSTREAM.json and the bundled licence.
package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Same SDK API, backed by the existing private cookie owner rather than global WebView state. */
class AndroidCookieJar internal constructor(private val delegate: CookieJar, private val requireCurrent: () -> Unit,
    private val clear: () -> Unit) : CookieJar {
    private constructor(original: AndroidCookieJar) : this(original.delegate, original.requireCurrent, original.clear)
    constructor() : this(Injekt.get<NetworkHelper>().cookieJar)

    /** Direct platform cookie access needs the app's private browser owner, not a default jar. */
    val manager: CookieManager? get() { requireCurrent(); return null }
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        requireCurrent(); delegate.saveFromResponse(url, cookies); requireCurrent()
    }
    override fun loadForRequest(url: HttpUrl): List<Cookie> = get(url)
    fun get(url: HttpUrl): List<Cookie> {
        requireCurrent()
        return delegate.loadForRequest(url).also { requireCurrent() }
    }

    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val selected = get(url).filter { cookieNames == null || it.name in cookieNames }
        val expires = if (maxAge < 0) 1L else System.currentTimeMillis() + maxAge.toLong() * 1000
        val replacements = selected.map { cookie ->
            Cookie.Builder().name(cookie.name).value("").path(cookie.path).expiresAt(expires).apply {
                if (cookie.hostOnly) hostOnlyDomain(cookie.domain) else domain(cookie.domain)
                if (cookie.secure) secure()
                if (cookie.httpOnly) httpOnly()
            }.build()
        }
        saveFromResponse(url, replacements)
        return selected.size
    }

    fun removeAll() { requireCurrent(); clear(); requireCurrent() }
}
