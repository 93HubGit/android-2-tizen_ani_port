/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 * Adapted from the pinned predecessor's Mihon model converter; see PREDECESSOR.json.
 */
package com.anilili.data.extensions

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.json.*

/** Ephemeral private request state. Never use the encoded locator as portable title/chapter identity.
 * Reuses the common locator bound and strict JSON reader; no SDK object, cache or global owner.
 */
internal object MihonModelCodec {
    private const val LIMIT = 8192
    fun manga(value: SManga): String = encode("manga", buildJsonObject {
        put("url", value.url); put("title", value.title)
        put("thumbnail", JsonPrimitive(value.thumbnail_url)); put("description", JsonPrimitive(value.description))
        put("genre", JsonPrimitive(value.genre)); put("author", JsonPrimitive(value.author)); put("artist", JsonPrimitive(value.artist))
        put("status", value.status); put("initialized", value.initialized); put("strategy", value.update_strategy.name)
        put("memo", value.memo)
    }).also { manga(it) }

    fun manga(locator: String): SManga {
        val row = decode("manga", locator)
        row.fields("url", "title", "thumbnail", "description", "genre", "author", "artist", "status", "initialized", "strategy", "memo")
        return SManga.create().apply {
            url = required(row, "url"); title = required(row, "title")
            thumbnail_url = optional(row, "thumbnail"); description = optional(row, "description")
            genre = optional(row, "genre"); author = optional(row, "author"); artist = optional(row, "artist")
            status = row.getValue("status").extensionInteger(0, Int.MAX_VALUE.toLong()).toInt()
            initialized = requireNotNull(row.sourceBoolean("initialized"))
            update_strategy = UpdateStrategy.valueOf(required(row, "strategy"))
            memo = row.getValue("memo").extensionObject()
        }
    }

    fun chapter(value: SChapter): String {
        require(value.chapter_number.isFinite()) { "Invalid Comics chapter number" }
        return encode("chapter", buildJsonObject {
            put("url", value.url); put("name", value.name); put("number", value.chapter_number.toString())
            put("date", value.date_upload); put("scanlator", JsonPrimitive(value.scanlator)); put("memo", value.memo)
        }).also { chapter(it) }
    }

    fun chapter(locator: String): SChapter {
        val row = decode("chapter", locator)
        row.fields("url", "name", "number", "date", "scanlator", "memo")
        return SChapter.create().apply {
            url = required(row, "url"); name = required(row, "name")
            chapter_number = required(row, "number").toFloat().also { require(it.isFinite()) }
            date_upload = row.getValue("date").extensionInteger(0, Long.MAX_VALUE)
            scanlator = optional(row, "scanlator"); memo = row.getValue("memo").extensionObject()
        }
    }

    /** Original source URLs are identifiers, not guessed absolute web URLs or display ordinals. */
    fun mangaIdentity(value: SManga): String = extensionSha256(requiredUrl(value.url).toByteArray(Charsets.UTF_8))
    fun chapterIdentity(value: SChapter): String {
        val scanlator = value.scanlator
        require(scanlator == null || scanlator.length <= LIMIT && Charsets.UTF_8.newEncoder().canEncode(scanlator))
        return extensionSha256(extensionCanonical(buildJsonArray {
            add(requiredUrl(value.url)); add(JsonPrimitive(scanlator))
        }))
    }

    private fun requiredUrl(value: String) = value.also {
        require(it.isNotBlank() && it.length <= LIMIT && Charsets.UTF_8.newEncoder().canEncode(it))
    }
    private fun required(row: JsonObject, key: String): String = requireNotNull(optional(row, key)).also { require(it.isNotBlank()) }
    private fun optional(row: JsonObject, key: String): String? = row.getValue(key).let { raw ->
        if (raw == JsonNull) null else {
            val value = raw as? JsonPrimitive ?: error("Invalid Comics model field")
            require(value.isString && value.content.length <= LIMIT)
            value.content
        }
    }
    private fun encode(kind: String, row: JsonObject): String = buildJsonObject {
        put("schema", 1); put("kind", kind); put("value", row)
    }.toString().also { require(it.length <= LIMIT && it.toByteArray(Charsets.UTF_8).size <= LIMIT) { "Comics private locator limit" } }
    private fun decode(kind: String, locator: String): JsonObject {
        require(locator.length <= LIMIT)
        val root = extensionJson(locator.toByteArray(Charsets.UTF_8), LIMIT)
        root.fields("schema", "kind", "value")
        require(root.getValue("schema").extensionInteger(1, 1) == 1L && root.getValue("kind") == JsonPrimitive(kind))
        return root.getValue("value").extensionObject()
    }
}
