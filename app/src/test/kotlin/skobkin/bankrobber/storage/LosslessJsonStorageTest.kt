package skobkin.bankrobber.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.NotificationText

class LosslessJsonStorageTest {
    /** The same UTF-8 round trip a stored payload goes through. */
    private fun roundTrip(value: NotificationText): NotificationText {
        val bytes = LosslessJson.encode(NotificationText.serializer(), value).toByteArray(Charsets.UTF_8)
        return LosslessJson.decode(NotificationText.serializer(), bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun keepsAwkwardText() {
        val value = NotificationText(
            title = "half \uD83D",
            titleBig = "\uDE00 other half, pair \uD83D\uDE00",
            text = "a\u00a0b\r\nc\n\u2028\u0000\t\"\\  ",
            textLines = listOf(null, "", " x "),
        )
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun tellsEmptyFromAbsent() {
        val decoded = roundTrip(NotificationText(title = "", textLines = emptyList()))
        assertEquals("", decoded.title)
        assertEquals(null, decoded.text)
        assertTrue(decoded.textLines!!.isEmpty())
        assertEquals(null, decoded.messages)
    }
}
