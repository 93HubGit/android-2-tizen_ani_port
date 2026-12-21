package com.anilili.data.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Both replies belong to this invocation's same embed/file ID, never another episode or audio. */
internal fun megaPlaySubtitleTracks(playable: JsonObject?, captionFallback: JsonObject?): List<JsonObject> =
    listOfNotNull(playable, captionFallback).flatMap { (it["tracks"] as? JsonArray).orEmpty() }
        .mapNotNull { it as? JsonObject }.filter { track ->
            val kind = (track["kind"] as? JsonPrimitive)?.contentOrNull?.lowercase()
            val file = track["file"] as? JsonPrimitive
            (kind == null || kind in setOf("captions", "subtitles")) && file?.isString == true && file.content.isNotBlank()
        }.distinct()
