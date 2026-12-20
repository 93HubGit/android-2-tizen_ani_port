package com.anilili.data.remote

import com.anilili.data.model.StudioNode
import java.io.IOException
import kotlinx.serialization.json.*

/** Missing/partial responses are lookup errors; only a valid empty studios array means no match. */
internal fun studioSuggestionsFromResponse(json: Json, body: String): List<StudioNode> {
    if (body.length > 1024 * 1024) throw IOException("Studio search response is too large")
    val root = json.parseToJsonElement(body) as? JsonObject ?: studioLookupIncomplete()
    if (root["errors"]?.takeUnless { it == JsonNull }?.let { it !is JsonArray || it.isNotEmpty() } == true) studioLookupIncomplete()
    val rows = ((root["data"] as? JsonObject)?.get("Page") as? JsonObject)?.get("studios") as? JsonArray ?: studioLookupIncomplete()
    if (rows.size > 25) studioLookupIncomplete()
    return rows.map { value ->
        val row = value as? JsonObject ?: studioLookupIncomplete()
        val id = (row["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: studioLookupIncomplete()
        val name = (row["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: studioLookupIncomplete()
        val animation = (row["isAnimationStudio"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: studioLookupIncomplete()
        if (id <= 0 || name.length > 512) studioLookupIncomplete()
        StudioNode(id = id, name = name, isAnimationStudio = animation)
    }.filter { it.isAnimationStudio }.distinctBy { it.id }
}

private fun studioLookupIncomplete(): Nothing = throw IOException("Studio search could not be loaded completely")
