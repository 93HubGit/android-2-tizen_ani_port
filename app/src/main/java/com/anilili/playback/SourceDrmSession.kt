package com.anilili.playback

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.*
import com.anilili.data.extensions.SourceVideoTransport
import java.io.IOException
import java.util.UUID

/** Only typed SDK ClearKey metadata enters this callback. No key or license URL enters MediaItem. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun sourceClearKeyCallback(source: SourceVideoTransport, opaqueUri: String): MediaDrmCallback = object : MediaDrmCallback {
    private fun unavailable(): MediaDrmCallbackException {
        val uri = Uri.parse(opaqueUri)
        return MediaDrmCallbackException(DataSpec(uri), uri, emptyMap(), 0L, IOException("Source DRM session unavailable"))
    }
    override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray = throw unavailable()
    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray {
        var result: ByteArray? = null
        try {
            val drm = requireNotNull(source.inlineDrm())
            require(uuid == drm.uuid && request.data.size <= 65536)
            result = drm.response()
            source.requireCurrent()
            return result
        } catch (_: Exception) { result?.fill(0); throw unavailable() }
    }
    override fun toString() = "SourceClearKeyCallback"
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun sourceClearKeyManager(source: SourceVideoTransport, opaqueUri: String): DrmSessionManager {
    val drm = source.inlineDrm() ?: return DrmSessionManager.DRM_UNSUPPORTED
    return DefaultDrmSessionManager.Builder().setUuidAndExoMediaDrmProvider(drm.uuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
        .setPlayClearSamplesWithoutKeys(false).build(sourceClearKeyCallback(source, opaqueUri))
}
