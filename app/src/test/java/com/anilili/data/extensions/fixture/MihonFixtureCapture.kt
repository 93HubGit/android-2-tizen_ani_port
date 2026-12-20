package com.anilili.data.extensions.fixture

import android.app.Application
import eu.kanade.tachiyomi.source.Source

/** Parent-loader communication for JVM fixtures only. Never included in the application. */
object MihonFixtureCapture {
    @Volatile var application: Application? = null
    @Volatile var foreign: Source? = null
    @Volatile var idOverride: Long? = null
}
