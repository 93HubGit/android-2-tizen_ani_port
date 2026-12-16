package com.anilili.playback

import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.*
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor

/** Reuse the existing player/data-source/DRM owners for typed split video and external audio. */
@UnstableApi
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
            val format = Format.Builder().setSampleMimeType(subtitle.mimeType).setLanguage(subtitle.language)
                .setLabel(subtitle.label).setSelectionFlags(subtitle.selectionFlags).setRoleFlags(subtitle.roleFlags).setId(subtitle.id).build()
            val parsers = DefaultSubtitleParserFactory()
            require(parsers.supportsFormat(format)) { "Source subtitle format unavailable" }
            val cues = format.buildUpon().setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES).setCodecs(format.sampleMimeType)
                .setCueReplacementBehavior(parsers.getCueReplacementBehavior(format)).build()
            val extractors = ExtractorsFactory { arrayOf(SubtitleExtractor(parsers.create(format), null)) }
            sources += ProgressiveMediaSource.Factory(dataSource, extractors)
                .enableLazyLoadingWithSingleTrack(SubtitleExtractor.TRACK_ID, cues)
                .setLoadErrorHandlingPolicy(StreamRefusalLoadErrorPolicy())
                .createMediaSource(MediaItem.fromUri(subtitle.uri))
        }
        return if (sources.size == 1) main else MergingMediaSource(true, false, *sources.toTypedArray())
    }
}
