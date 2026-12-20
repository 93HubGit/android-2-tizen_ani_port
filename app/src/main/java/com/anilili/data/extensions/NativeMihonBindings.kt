/*
 * Copyright 2015 Javier Tomás
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from the Aniyomi/Mihon host registration. See PREDECESSOR.json.
 */
package com.anilili.data.extensions

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import cc.anilife.mihon.runtime.MihonSourceBindings
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.OkHttpClient
import uy.kohesive.injekt.api.addSingleton

/** An adapter over the existing private owner; this neither approves packages nor admits runtime IO. */
@OptIn(ExperimentalSerializationApi::class)
internal suspend fun <T> withNativeMihonBindings(owner: NativeSourcePreferences.NativePreferenceContext,
    network: NativeSourceNetwork, userAgent: String = "Anilife Sources", client: OkHttpClient = network.client,
    action: suspend () -> T): T {
    val original = network.client
    require(client.cookieJar === original.cookieJar && client.dispatcher === original.dispatcher
        && client.connectionPool === original.connectionPool && client.dns === original.dns
        && client.cache === original.cache && client.proxy === original.proxy && client.proxySelector === original.proxySelector
        && client.followRedirects == original.followRedirects && client.followSslRedirects == original.followSslRedirects
        && client.callTimeoutMillis in 1..original.callTimeoutMillis
        && client.connectTimeoutMillis in 1..original.connectTimeoutMillis
        && client.readTimeoutMillis in 1..original.readTimeoutMillis
        && client.authenticator === original.authenticator && client.proxyAuthenticator === original.proxyAuthenticator
        && client.interceptors.take(original.interceptors.size) == original.interceptors
        && client.networkInterceptors.take(original.networkInterceptors.size) == original.networkInterceptors) {
        "Comics transport must retain its original private owner"
    }
    return MihonSourceBindings.withBindings(owner::requireCurrent, {
        addSingleton<Application>(MihonSourceApplication(owner))
        addSingleton(NetworkHelper(owner, client, userAgent, network::clearCookies))
        addSingleton(Json { ignoreUnknownKeys = true; explicitNulls = false })
        addSingleton<ProtoBuf>(ProtoBuf)
    }, action)
}

/** The SDK requests Application, but every preference remains the original encrypted context. */
private class MihonSourceApplication(private val owner: NativeSourcePreferences.NativePreferenceContext) : Application() {
    private val requireCurrent = MihonSourceBindings.ownedGuard()
    init { attachBaseContext(owner) }
    override fun getApplicationContext(): Context { requireCurrent(); return this }
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        requireCurrent()
        return owner.getSharedPreferences(name, mode)
    }
}
