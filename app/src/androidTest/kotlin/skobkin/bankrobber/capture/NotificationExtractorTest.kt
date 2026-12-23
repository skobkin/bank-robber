package skobkin.bankrobber.capture

import android.annotation.SuppressLint
import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StyledMessage

@RunWith(AndroidJUnit4::class)
class NotificationExtractorTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val extractor = NotificationExtractor(context)
    private val original = "  -1\u00A0234,56 \u20BD \uD83D\uDC69\u200D\uD83D\uDCBB\nbalance  "

    private fun builder() = Notification.Builder(context, "channel")
        .setSmallIcon(android.R.drawable.ic_dialog_info)

    @Suppress("DEPRECATION") // The only public constructor available on every supported release.
    private fun extract(notification: Notification): CapturedEvent {
        val sbn = StatusBarNotification(
            context.packageName, context.packageName, 7, "tag", Process.myUid(), Process.myPid(), 0,
            throughParcel(notification), Process.myUserHandle(), 1234,
        )
        return extractor.extract(sbn, EventType.POSTED, CaptureStamp(1, "UTC", 0))
    }

    // A listener only ever sees unparcelled copies, whose value types differ from built ones.
    private fun throughParcel(notification: Notification): Notification {
        val parcel = Parcel.obtain()
        return try {
            notification.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            Notification.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    /** Unparcelling looks classes up with the platform's loader, which does not know this one. */
    @SuppressLint("ParcelCreator")
    private class UnknownParcelable : Parcelable {
        override fun describeContents() = 0

        override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeInt(1)
    }

    @Test
    fun unknownParcelableInExtras() {
        val notification = builder().setContentTitle("Title").build()
        notification.extras.putParcelable("unknown", UnknownParcelable())

        val event = extract(notification)

        val types = event.extras.associate { it.name to it.type }
        if (Build.VERSION.SDK_INT >= 33) {
            // Values are read lazily: only the unknown one is lost.
            assertEquals("Title", event.text.title)
            assertEquals("unreadable", types["unknown"])
        } else {
            // What survives depends on the order in the parcel, but the failure must be visible.
            assertEquals("unreadable", types[""])
        }
    }

    @Test
    fun bigText() {
        val event = extract(
            builder().setContentTitle("Title").setContentText("Short").setTicker(original)
                .setStyle(
                    Notification.BigTextStyle().bigText(original)
                        .setBigContentTitle("Big").setSummaryText("Summary"),
                )
                .build(),
        )

        assertEquals("Title", event.text.title)
        assertEquals("Short", event.text.text)
        assertEquals(original, event.text.bigText)
        assertEquals("Big", event.text.titleBig)
        assertEquals("Summary", event.text.summaryText)
        assertEquals(original, event.text.tickerText)
        assertEquals("android.app.Notification\$BigTextStyle", event.template)
        assertEquals("channel", event.channelId)
        assertEquals("tag", event.tag)
        assertEquals(7, event.notificationId)
        assertEquals(1234L, event.postTime)
        assertTrue(event.extras.any { it.name == Notification.EXTRA_BIG_TEXT })
    }

    @Test
    fun inbox() {
        val event = extract(
            builder().setStyle(Notification.InboxStyle().addLine(original).addLine("second")).build(),
        )

        assertEquals(listOf(original, "second"), event.text.textLines)
    }

    @Test
    fun messagingStyle() {
        @Suppress("DEPRECATION") // The Person-based API does not exist before API 28.
        val style = if (Build.VERSION.SDK_INT >= 28) {
            val bank = Person.Builder().setName("Bank").build()
            Notification.MessagingStyle(Person.Builder().setName("Me").build())
                .addMessage(Notification.MessagingStyle.Message(original, 10, bank))
                .addMessage(Notification.MessagingStyle.Message("mine", 11, null as Person?))
        } else {
            Notification.MessagingStyle("Me")
                .addMessage(original, 10, "Bank")
                .addMessage("mine", 11, null as CharSequence?)
        }

        val event = extract(builder().setStyle(style).build())

        assertEquals(
            listOf(StyledMessage(original, 10, "Bank"), StyledMessage("mine", 11, null)),
            event.text.messages,
        )
    }

    @Test
    fun noTextAtAll() {
        val event = extract(builder().build())

        assertNull(event.text.title)
        assertNull(event.text.text)
        assertNull(event.text.textLines)
        assertNull(event.text.messages)
        assertNull(event.template)
    }

    @Test
    fun oddExtras() {
        val notification = builder().build()
        notification.extras.apply {
            putInt(Notification.EXTRA_TITLE, 5)
            putString(Notification.EXTRA_TEXT, "")
            putString(Notification.EXTRA_BIG_TEXT, null)
            putStringArray(Notification.EXTRA_TEXT_LINES, arrayOf("a", null))
            putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(Bundle()))
            putBundle("custom", Bundle())
        }

        val event = extract(notification)

        assertEquals(
            NotificationText(
                text = "",
                textLines = listOf("a", null),
                messages = listOf(StyledMessage(null, null, null)),
            ),
            event.text,
        )
        val types = event.extras.associate { it.name to it.type }
        assertEquals("java.lang.Integer", types[Notification.EXTRA_TITLE])
        assertEquals("null", types[Notification.EXTRA_BIG_TEXT])
        assertEquals("android.os.Bundle", types["custom"])
    }
}
