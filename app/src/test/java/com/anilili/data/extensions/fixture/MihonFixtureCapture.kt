package com.anilili.data.extensions.fixture

import android.app.Application
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CompletableDeferred

/** Parent-loader communication for JVM fixtures only. Never included in the application. */
object MihonFixtureCapture {
    @Volatile var application: Application? = null
    @Volatile var foreign: Source? = null
    @Volatile var idOverride: Long? = null
    @Volatile var searchEntered: CompletableDeferred<Unit>? = null
    @Volatile var searchGate: CompletableDeferred<Unit>? = null
}
