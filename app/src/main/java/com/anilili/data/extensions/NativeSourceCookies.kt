package com.anilili.data.extensions

import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Shared encrypted package/profile cookie owner for SDK requests and guarded video streaming. */
internal class NativeSourceCookies(context: NativeSourcePreferences.NativePreferenceContext,
    private val now: () -> Long = System::currentTimeMillis, private val session: String = PROCESS_SESSION,
    private val requireCurrent: () -> Unit = context::requireCurrent) : CookieJar {
    private val prefs = context.runtimePreferences("anilife_native_cookies_v1")
    private fun current() {
        try { requireCurrent() } catch (_: Exception) { throw IOException("Native source cookies were retired") }
    }
    private fun publicUrl(url: HttpUrl) {
        try { requireSourceUrl(url) } catch (_: IllegalArgumentException) { throw IOException("Native source requires public HTTPS") }
    }
    private class StoredCookie(val origin: String, val cookie: Cookie, val session: String) {
        override fun toString() = "StoredNativeCookie"
    }
    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(COOKIE_LOCK) {
        current(); publicUrl(url); read().map { it.cookie }.filter { it.matches(url) }
    }
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(COOKIE_LOCK) {
        current(); publicUrl(url)
        require(cookies.size <= 128 && cookies.all { it.toString().length <= 4096 }) { "Native cookie limit" }
        fun key(cookie: Cookie) = listOf(cookie.name, cookie.domain, cookie.path, cookie.hostOnly.toString())
        val replacements = cookies.map(::key).toSet()
        val origin = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
        val rows = (read().filter { key(it.cookie) !in replacements } + cookies.filter { it.expiresAt > now() }
            .map { StoredCookie(origin, it, if (it.persistent) "" else session) }).takeLast(128)
        val value = buildJsonObject { put("items", JsonArray(rows.map { stored -> buildJsonObject {
            put("origin", stored.origin); put("cookie", stored.cookie.toString()); put("session", stored.session)
        } })) }.toString()
        require(value.toByteArray(Charsets.UTF_8).size <= 32768) { "Native cookie byte limit" }
        if (!prefs.edit().putString("cookies", value).commit()) throw IOException("Native source cookies could not be saved")
    }
    private fun read(): List<StoredCookie> {
        val text = prefs.getString("cookies", null) ?: return emptyList()
        val root = extensionJson(text.toByteArray(Charsets.UTF_8), 32768).also { it.fields("items") }
        return root.getValue("items").extensionArray(128).mapNotNull { raw ->
            val row = raw.extensionObject().also { it.fields("origin", "cookie", "session") }
            val origin = row.getValue("origin").extensionString(512)
            val url = requireNotNull(origin.toHttpUrlOrNull()) { "Invalid native cookie origin" }.also(::publicUrl)
            val cookie = requireNotNull(Cookie.parse(url, row.getValue("cookie").extensionString(4096))) { "Invalid native cookie" }
            val storedSession = requireNotNull(row.sourceText("session", 64))
            if (cookie.expiresAt <= now() || !cookie.persistent && storedSession != session) null else StoredCookie(origin, cookie, storedSession)
        }
    }
    override fun toString() = "NativeSourceCookies"
    internal companion object {
        private val COOKIE_LOCK = Any()
        val PROCESS_SESSION = UUID.randomUUID().toString()
    }
}
