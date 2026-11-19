package co.godecaf.light.ui

import co.godecaf.light.api.Kind
import co.godecaf.light.api.LightApi
import co.godecaf.light.api.ListView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** 2026-11-19: list rows show the name only; the kind word lives on in the conversation. */
class KindWordTest {
    @Test fun noWordsSaysTheKind() {
        assertEquals("", kindWord(Kind.Text))
        assertEquals("Photo", kindWord(Kind.Photo))
        assertEquals("Video", kindWord(Kind.Video))
        assertEquals("Voice note", kindWord(Kind.Audio))
        assertEquals("File", kindWord(Kind.File))
    }

    @Test fun theListStillReadsTheKindAndDefaultsToText() = runTest {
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
    }
}
