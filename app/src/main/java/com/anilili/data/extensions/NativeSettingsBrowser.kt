package com.anilili.data.extensions

import android.content.Context
import android.os.Build
import android.webkit.WebView
import androidx.webkit.ProcessGlobalConfig
import androidx.webkit.WebViewFeature

internal class NativeSettingsBrowserUnavailable : IllegalStateException("Private source browser storage is unavailable")

/** Configure before any SDK/native constructor can touch android.webkit in this fresh process.
 * Separate profile/package directories prevent sharing the app login/player browser's cookie jar.
 * This is browser storage routing, not a native-code sandbox or a cookie-import mechanism.
 */
internal fun configureNativeSettingsBrowser(context: Context, domain: String) {
    require(EXTENSION_HASH.matches(domain))
    val suffix = "anilife_native_$domain"
    if (Build.VERSION.SDK_INT >= 28) {
        WebView.setDataDirectorySuffix(suffix)
    } else if (WebViewFeature.isStartupFeatureSupported(context, WebViewFeature.STARTUP_FEATURE_SET_DATA_DIRECTORY_SUFFIX)) {
        ProcessGlobalConfig.apply(ProcessGlobalConfig().setDataDirectorySuffix(context, suffix))
    } else throw NativeSettingsBrowserUnavailable()
}
