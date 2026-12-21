// SPDX-License-Identifier: Apache-2.0
package eu.kanade.tachiyomi

import android.app.Application
import android.content.pm.PackageInfo
import cc.anilife.mihon.runtime.MihonSourceBindings
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Published legacy host metadata API. Instance methods/INSTANCE are part of its JVM contract. */
object AppInfo {
    @Suppress("DEPRECATION")
    fun getVersionCode(): Int = read { it.versionCode }

    fun getVersionName(): String = read { it.versionName ?: "unknown" }

    private inline fun <T> read(value: (PackageInfo) -> T): T {
        val current = MihonSourceBindings.ownedGuard()
        current()
        val application = Injekt.get<Application>()
        val result = value(application.packageManager.getPackageInfo(application.packageName, 0))
        current()
        return result
    }
}
