package skobkin.bankrobber

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.settings.AppSettings
import java.io.OutputStream

/** Real notifications, posted by the shell package, through the bound listener into storage. */
@RunWith(AndroidJUnit4::class)
class ListenerEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as BankRobberApp
    private val container get() = app.container
    private val listener = "${app.packageName}/skobkin.bankrobber.capture.NotificationCollectorService"

    @Before
    fun setUp() = runBlocking {
        // `cmd notification` can post only since Android 10.
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        // Never clear a collecting install.
        assertTrue(app.packageName.endsWith(".devicetest"))
        container.events.deleteAll()
        shell("cmd notification allow_listener $listener")
        withTimeout(TIMEOUT) { container.listener.connected.first { it } }
        select(SHELL)
    }

    @After
    fun tearDown() = runBlocking {
        shell("cmd notification disallow_listener $listener")
        container.events.deleteAll()
    }

    @Test
    fun recordsEveryCallbackOfSelectedApp() = runBlocking {
        post("same", "Paid\u00A0-12.50\u20AC")
        awaitPosted(1)
        post("same", "Paid\u00A0-12.50\u20AC")

        val posted = awaitPosted(2)

        assertEquals(2, posted.map { it.event.id }.distinct().size)
        assertEquals(1, posted.map { it.event.key }.distinct().size)
        posted.forEach {
            assertEquals(SHELL, it.event.packageName)
            assertEquals("Paid\u00A0-12.50\u20AC", it.event.text.text)
            assertEquals("Title", it.event.text.title)
        }
    }

    @Test
    fun recordsRemovalWithReason() = runBlocking {
        // A snoozed key stays suppressed after the test, so every run needs a new one.
        post("snoozed-${System.nanoTime()}", "text")
        val key = awaitPosted(1).single().event.key

        shell("cmd notification snooze --for 60000 $key")

        val removed = await { events -> events.filter { it.event.type == EventType.REMOVED }.takeIf { it.isNotEmpty() } }
        assertEquals(key, removed.single().event.key)
        assertEquals("SNOOZED", removed.single().event.removalReason?.name)
    }

    @Test
    fun ignoresUnselectedAppsAndDisabledCollection() = runBlocking {
        select("some.other.app")
        post("unselected", "hidden")
        delay(1_000)
        container.settings.update { AppSettings(collectionEnabled = false, selectedPackages = setOf(SHELL)) }
        post("disabled", "hidden")
        delay(1_000)
        select(SHELL)
        post("selected", "visible")

        assertEquals("visible", awaitPosted(1).single().event.text.text)
    }

    private suspend fun select(packageName: String) {
        assertTrue(container.settings.update { AppSettings(true, setOf(packageName)) })
    }

    private suspend fun awaitPosted(count: Int) =
        await { events -> events.filter { it.event.type == EventType.POSTED }.takeIf { it.size >= count } }
            .also { assertEquals(count, it.size) }

    private suspend fun <T : Any> await(pick: (List<StoredEvent>) -> T?): T {
        val snapshot = withTimeout(TIMEOUT) {
            container.events.history.first { !it.loading && pick(it.events) != null }
        }
        return checkNotNull(pick(snapshot.events))
    }

    // Arguments are split on spaces without any quoting, so [text] must not contain plain spaces.
    private fun post(tag: String, text: String) = shell("cmd notification post -t Title $tag $text")

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.copyTo(NullOutput) }
    }

    private object NullOutput : OutputStream() {
        override fun write(b: Int) = Unit
    }

    private companion object {
        const val SHELL = "com.android.shell"
        const val TIMEOUT = 15_000L
    }
}
