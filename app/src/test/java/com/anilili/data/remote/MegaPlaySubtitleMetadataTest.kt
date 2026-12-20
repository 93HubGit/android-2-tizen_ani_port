package com.anilili.data.remote

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MegaPlaySubtitleMetadataTest {
    private fun answer(body: String) = Json.parseToJsonElement(body).jsonObject
    private val captions = answer("""{"tracks":[{"file":"https://captions.example/en.vtt","label":"English","kind":"captions","default":true}]}""")
    @Test fun aLaterPlayableReplyCannotEraseCaptionsFromTheSameFilesMetadataOnlyReply() {
        val playable = answer("""{"file":"https://video.example/master.m3u8","tracks":[]}""")
        val merged = megaPlaySubtitleTracks(playable, captions)
        assertEquals("https://captions.example/en.vtt", merged.single().getValue("file").jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), merged.single()["default"])
        assertEquals("English", merged.single().getValue("label").jsonPrimitive.content)
        assertEquals(playable, answer("""{"file":"https://video.example/master.m3u8","tracks":[]}"""))
    }
    @Test fun playableCaptionMetadataKeepsPriorityAndDifferentLanguagesSurviveWithoutDuplicateTracks() {
        val playable = answer("""{"tracks":[{"file":"https://captions.example/ja.vtt","label":"Japanese","kind":"subtitles"}]}""")
        val merged = megaPlaySubtitleTracks(playable, captions)
        assertEquals(listOf("Japanese", "English"), merged.map { it.getValue("label").jsonPrimitive.content })
        assertEquals(1, megaPlaySubtitleTracks(captions, captions).size)
    }
    @Test fun missingOrMalformedMetadataDoesNotInventCaptionsOrBorrowAnotherInvocationsState() {
        assertTrue(megaPlaySubtitleTracks(null, null).isEmpty())
        assertEquals(1, megaPlaySubtitleTracks(null, captions).size)
        assertTrue(megaPlaySubtitleTracks(answer("""{"tracks":"invalid"}"""), null).isEmpty())
        assertTrue(megaPlaySubtitleTracks(answer("""{"tracks":[null,4,"invalid"]}"""), null).isEmpty())
        assertTrue(megaPlaySubtitleTracks(answer("""{"tracks":[{"kind":"thumbnails","file":"preview.vtt"},{"kind":"captions","file":4}]}"""), null).isEmpty())
        assertEquals(1, megaPlaySubtitleTracks(answer("""{"tracks":[{"file":"https://captions.example/legacy.vtt"}]}"""), null).size)
        assertTrue(megaPlaySubtitleTracks(answer("""{"file":"https://video.example/another.m3u8"}"""), null).isEmpty())
    }
}
