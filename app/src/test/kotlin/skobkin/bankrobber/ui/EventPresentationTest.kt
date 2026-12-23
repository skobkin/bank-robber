package skobkin.bankrobber.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StyledMessage
import skobkin.bankrobber.ui.detail.DetailValue
import skobkin.bankrobber.ui.detail.detailFields
import skobkin.bankrobber.ui.history.displayTitle
import skobkin.bankrobber.ui.history.preview

class EventPresentationTest {
    @Test
    fun previewIsFirstNonBlankTextUnmodified() {
        assertEquals("  b ", NotificationText(text = " ", bigText = "  b ", subText = "c").preview())
        assertEquals("line", NotificationText(text = "", textLines = listOf(null, "line")).preview())
        assertEquals(
            "newest",
            NotificationText(messages = listOf(StyledMessage("old", 1, null), StyledMessage("newest", 2, null))).preview(),
        )
        assertEquals("tick", NotificationText(tickerText = "tick").preview())
        assertNull(NotificationText(title = "only title").preview())
    }

    @Test
    fun titleFallsBackToBigTitle() {
        assertEquals("big", NotificationText(title = "", titleBig = "big").displayTitle())
        assertNull(NotificationText().displayTitle())
    }

    @Test
    fun detailDistinguishesNullEmptyAndKeepsWhitespace() {
        val text = NotificationText(title = "", text = " a\u00a0\n", textLines = emptyList())
        val fields = detailFields(stored(1, text = text).event).associate { it.name to it.value }
        assertEquals(DetailValue.Text(""), fields["title"])
        assertEquals(DetailValue.Text(" a\u00a0\n"), fields["text"])
        assertEquals(DetailValue.Null, fields["bigText"])
        assertEquals(DetailValue.EmptyList, fields["textLines"])
        assertEquals(DetailValue.Null, fields["messages"])
        assertEquals(DetailValue.Text("1000 (1970-01-01T00:00:01.000+00:00)"), fields["capturedAt"])
    }

    @Test
    fun detailDoesNotShowAYearBeforeOneAsAnOrdinaryOne() {
        val event = stored(1).event.copy(notificationWhen = -62_198_755_200_000)
        val shown = detailFields(event).single { it.name == "notificationWhen" }.value
        assertEquals(DetailValue.Text("-62198755200000 (-0001-01-01T00:00:00.000+00:00)"), shown)
    }
}
