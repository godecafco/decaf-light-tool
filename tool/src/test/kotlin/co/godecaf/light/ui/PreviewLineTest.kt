package co.godecaf.light.ui

import co.godecaf.light.api.Kind
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.ListView
import co.godecaf.light.api.ThreadRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** 2026-11-17: a conversation whose newest message is only a photo, video, voice note or file
 * used to show a blank second line in the list. */
class PreviewLineTest {
    private fun row(preview: String, kind: Kind, me: Boolean = false) =
        ThreadRow("iMessage;-;+15550001111", "Maya", false, 1_763_300_000, me, preview, false, kind)

    @Test fun wordsAreTheLine() {
        assertEquals("on my way", previewLine(row("on my way", Kind.Text)))
        assertEquals("You: on my way", previewLine(row("on my way", Kind.Text, me = true)))
    }

    @Test fun noWordsSaysTheKindTheWayTheThreadDoes() {
        assertEquals("Photo", previewLine(row("", Kind.Photo)))
        assertEquals("Video", previewLine(row("", Kind.Video)))
        assertEquals("Voice note", previewLine(row("", Kind.Audio)))
        assertEquals("You: File", previewLine(row("", Kind.File, me = true)))
    }

    @Test fun theListReadsTheKindAndDefaultsToText() = runTest {
        val line = FakeLine()
        line.on(
            "/light/threads",
            json = """{"v":1,"line":{"room_epoch":0},"limit":false,"more":false,"threads":[""" +
                """{"g":"a","name":"A","group":false,"at":2,"me":false,"preview":"","kind":"audio","unread":true},""" +
                """{"g":"b","name":"B","group":false,"at":1,"me":false,"preview":"hi","unread":false},""" +
                """{"g":"c","name":"C","group":false,"at":0,"me":false,"preview":"","kind":"sticker","unread":false}]}""",
        )
        val rows = LightApi(line).threads(ListView.Important).threads
        assertEquals(listOf(Kind.Audio, Kind.Text, Kind.Text), rows.map { it.kind })
        assertEquals("Voice note", previewLine(rows[0]))
    }
}
