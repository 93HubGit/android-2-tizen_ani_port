package com.anilili.data.extensions

import android.content.Context
import java.io.Closeable

/** Foreground settings cookie edits use the existing user lease's atomic configuration commit. */
internal class NativeSettingsCookieAccess(private val context: Context, internal val owner: NativePrivateAccess) : NativePrivateAccess {
    init {
        check(context.applicationContext === owner)
        when (context) {
            is NativeSourcePreferences.NativePreferenceContext -> context.requireUserSettings()
            is NativeSettingsPrivateContext -> context.requireCurrent()
            else -> error("Cookie edits need the original native settings owner")
        }
    }
    override val cookieSession get() = owner.cookieSession
    override fun runtimePreferences(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun requireCurrent() = owner.requireCurrent()
    override fun onClose(resource: Closeable) = owner.onClose(resource)
    override fun release(resource: Closeable) = owner.release(resource)
    override fun toString() = "NativeSettingsCookieAccess"
}
