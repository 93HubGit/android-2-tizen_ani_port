package com.anilili.data.model

import kotlinx.serialization.Serializable

/** An attributed metadata advisory, never a rating inferred from score, genres or adult flags. */
@Serializable
data class ContentClassification(val label: String, val source: String, val scheme: String,
    val region: String? = null, val description: String? = null) {
    init {
        require(label.length in 1..64 && source.length in 1..160 && scheme.length in 1..64)
        require(label.isNotBlank() && source.isNotBlank() && scheme.isNotBlank())
        require(listOfNotNull(label, source, scheme, description).all { value -> value.none { it < ' ' || it == '\u007f' } })
        require(description == null || description.length <= 256)
        require(region == null || Regex("[A-Z]{2}").matches(region))
    }
}

internal fun reportedContentClassification(raw: String?, source: String, scheme: String,
    region: String? = null): ContentClassification? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 256 && it.none { c -> c < ' ' || c == '\u007f' } } ?: return null
    if (text.lowercase() in setOf("unknown", "n/a", "null", "-")) return null
    val label = text.substringBefore(" - ").trim().takeIf { it.length in 1..64 } ?: return null
    return runCatching { ContentClassification(label, source, scheme, region, text.takeIf { it != label }) }.getOrNull()
}
