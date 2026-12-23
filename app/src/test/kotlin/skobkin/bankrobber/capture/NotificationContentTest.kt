package skobkin.bankrobber.capture

import android.service.notification.NotificationListenerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.ExtraInfo
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StyledMessage

class NotificationContentTest {
    private val original = "  \u00A0-1\u00A0234,56 \u20BD \uD83D\uDC69\u200D\uD83D\uDCBB\r\nbalance:\t$ 5  "

    @Test
    fun textIsPreservedExactly() {
        val keys = listOf(
            "android.title", "android.title.big", "android.text", "android.bigText",
            "android.subText", "android.summaryText", "android.infoText", "android.conversationTitle",
        )
        val text = event(
            keys.associateWith<String?, Any?> { StringBuilder(original) } +
                ("android.textLines" to arrayOf<CharSequence?>(original, "", null, "b")),
            tickerText = original,
        ).text

        assertEquals(
            NotificationText(
                title = original, titleBig = original, text = original, bigText = original,
                subText = original, summaryText = original, infoText = original,
                textLines = listOf(original, "", null, "b"), tickerText = original,
                conversationTitle = original,
            ),
            text,
        )
    }

    @Test
    fun absentNullAndEmptyAreDistinguished() {
        assertEquals(NotificationText(), event().text)
        assertNull(event(mapOf("android.title" to null)).text.title)
        assertEquals("", event(mapOf("android.title" to "")).text.title)
        assertEquals(emptyList<String?>(), event(mapOf("android.textLines" to arrayOf<CharSequence>())).text.textLines)
        assertEquals("", event(tickerText = "").text.tickerText)
    }

    @Test
    fun unexpectedAndThrowingValuesLoseOnlyThemselves() {
        val event = event(
            mapOf(
                "android.title" to Throwing(RuntimeException()),
                "android.text" to 42,
                "android.bigText" to "kept",
                "android.textLines" to "not an array",
                "android.messages" to Throwing(),
                null to "null key",
            ),
        )

        assertEquals(NotificationText(bigText = "kept"), event.text)
        assertEquals(
            listOf(
                ExtraInfo("android.bigText", "java.lang.String"),
                ExtraInfo("android.messages", "unreadable"),
                ExtraInfo("android.text", "java.lang.Integer"),
                ExtraInfo("android.textLines", "java.lang.String"),
                ExtraInfo("android.title", "unreadable"),
            ),
            event.extras,
        )
    }

    @Test
    fun throwingTextDoesNotEscape() {
        val broken = object : CharSequence by "x" {
            override fun toString(): String = throw IllegalStateException()
        }
        val text = event(mapOf("android.textLines" to arrayOf(broken, "ok")), tickerText = broken).text

        assertEquals(listOf(null, "ok"), text.textLines)
        assertNull(text.tickerText)
    }

    @Test
    fun unreadableBundleStillGivesAnEvent() {
        val broken = object : Extras {
            override fun names(): Set<String?> = throw RuntimeException()
            override fun get(name: String): Any? = throw RuntimeException()
            override fun nested(value: Any?): Extras? = null
            override fun personName(value: Any?): CharSequence? = null
        }
        val event = assemble(broken)

        assertEquals(NotificationText(), event.text)
        assertEquals(listOf(ExtraInfo("", "unreadable")), event.extras)
        assertEquals(5L, event.capturedAt)
    }

    @Test
    fun missingAndEmptyBundlesAreNotMarkedUnreadable() {
        assertEquals(emptyList<ExtraInfo>(), assemble(null).extras)
        assertEquals(emptyList<ExtraInfo>(), assemble(MapExtras(emptyMap())).extras)
    }

    @Test
    fun aBundleThatFailsOnFirstAccessCostsNoField() {
        val message = FailsOnce(MapExtras(mapOf("text" to "hello")))
        val extras = FailsOnce(
            object : Extras by MapExtras(
                mapOf("android.template" to "style", "android.messages" to arrayOf("message")),
            ) {
                override fun nested(value: Any?): Extras = message
            },
        )

        val event = assemble(extras)

        assertEquals("style", event.template)
        assertEquals(listOf(StyledMessage("hello", null, null)), event.text.messages)
        assertEquals(ExtraInfo("", "unreadable"), event.extras.first())
        assertEquals(3, event.extras.size)
    }

    private fun assemble(extras: Extras?) = assembleEvent(
        raw(extras), EventType.POSTED, CaptureStamp(5, "UTC", 0), appLabel = null,
    )

    /** Behaves like a pre-API 33 bundle holding an unknown class: only the first access throws. */
    private class FailsOnce(private val delegate: Extras) : Extras by delegate {
        private var failed = false

        private fun failFirst() {
            if (!failed) {
                failed = true
                throw RuntimeException()
            }
        }

        override fun names(): Set<String?> {
            failFirst()
            return delegate.names()
        }

        override fun get(name: String): Any? {
            failFirst()
            return delegate[name]
        }
    }

    @Test
    fun messagesKeepOrderAndSenders() {
        val text = event(
            mapOf(
                "android.messages" to arrayOf<Any?>(
                    mapOf("text" to original, "time" to 2L, "sender_person" to FakePerson("Bank"), "sender" to "old"),
                    null,
                    "not a bundle",
                    mapOf("text" to "second", "time" to 1L, "sender" to "Legacy"),
                    mapOf("text" to Throwing(), "time" to "wrong"),
                ),
                "android.messages.historic" to arrayOf<Any?>(),
            ),
        ).text

        assertEquals(
            listOf(
                StyledMessage(original, 2, "Bank"),
                StyledMessage("second", 1, "Legacy"),
                StyledMessage(null, null, null),
            ),
            text.messages,
        )
        assertEquals(emptyList<StyledMessage>(), text.historicMessages)
    }

    @Test
    fun everyPlatformRemovalReasonHasItsName() {
        val constants = NotificationListenerService::class.java.fields
            .filter { it.name.startsWith("REASON_") }

        assertTrue(constants.size >= 24)
        constants.forEach {
            assertEquals(it.name.removePrefix("REASON_"), removalReason(it.getInt(null)).name)
        }
        assertEquals("UNKNOWN", removalReason(1000).name)
    }
}
