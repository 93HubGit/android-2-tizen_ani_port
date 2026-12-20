package com.anilili.ui.detail

import androidx.compose.runtime.*
import com.anilili.data.AppGraph
import com.anilili.data.model.ContentClassification
import com.anilili.data.model.Media
import kotlinx.coroutines.CancellationException

/** Detail-only enrichment; never make catalogue thumbnails or playback wait for a rating. */
@Composable
internal fun rememberContentClassification(media: Media): State<ContentClassification?> =
    produceState<ContentClassification?>(null, media.id, media.idMal) {
        value = null
        if (media.idMal == null || !AppGraph.isReady) return@produceState
        try { value = AppGraph.repository.contentClassification(media) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Missing/offline rating leaves normal details and playback usable. */ }
    }
