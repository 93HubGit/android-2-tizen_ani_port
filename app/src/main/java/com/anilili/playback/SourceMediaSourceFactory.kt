package com.anilili.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.*

/** Reuse the existing player/data-source/DRM owners for typed split video and external audio. */
@UnstableApi
@Suppress("DEPRECATION")
internal class SourceMediaSourceFactory(private val delegate: MediaSource.Factory, private val dataSource: DataSource.Factory,
    private val activeSource: () -> String?) : MediaSource.Factory by delegate {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val key = activeSource() ?: return delegate.createMediaSource(mediaItem)
        val local = requireNotNull(mediaItem.localConfiguration)
        val components = LocalStreamProxy.sourceComposition(key, local.uri.toString()) ?: return delegate.createMediaSource(mediaItem)
        val withoutSubtitles = mediaItem.buildUpon().setSubtitleConfigurations(emptyList()).build()
        val main = if (components.parts.isEmpty()) delegate.createMediaSource(withoutSubtitles) else {
            ConcatenatingMediaSource2.Builder().setMediaItem(withoutSubtitles).apply {
                components.parts.forEach { part ->
                    val item = withoutSubtitles.buildUpon().setUri(part.uri).setMimeType(part.mimeType).build()
                    add(delegate.createMediaSource(item), maxOf(1L, requireNotNull(part.durationUs) / 1000))
                }
            }.build()
        }
        val sources = mutableListOf(main)
        components.audio.forEach { audio ->
            val item = MediaItem.Builder().setUri(audio.uri).setMimeType(audio.mimeType)
                .setDrmConfiguration(local.drmConfiguration).build()
            sources += delegate.createMediaSource(item)
        }
        local.subtitleConfigurations.forEach { subtitle ->
            // Public Media3 path advertises tracks without downloading every language at prepare.
            // The existing text renderer explicitly accepts both this format and modern cue tracks.
            sources += SingleSampleMediaSource.Factory(dataSource).setLoadErrorHandlingPolicy(StreamRefusalLoadErrorPolicy())
                .createMediaSource(subtitle, C.TIME_UNSET)
        }
        return if (sources.size == 1) main else MergingMediaSource(true, false, *sources.toTypedArray())
    }
}
