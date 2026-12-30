package skobkin.bankrobber

import android.app.Activity
import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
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
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionQuery
import java.io.OutputStream
import java.math.BigDecimal

/** Real notifications, posted by the shell package, through the bound listener into storage. */
@RunWith(AndroidJUnit4::class)
class ListenerEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as BankRobberApp
    private val container get() = app.container
    private val listener = "${app.packageName}/skobkin.bankrobber.capture.NotificationCollectorService"
    private val tags = mutableSetOf<String>()

    init {
        // Never clear a collecting install. A check in setUp() would not prevent that: tearDown()
        // clears the storage too, and it also runs after a failed setUp().
        check(app.packageName.endsWith(".devicetest")) { "Not the device test build" }
    }

    @Before
    fun setUp() = runBlocking {
        // `cmd notification` can post only since Android 10.
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        container.events.deleteAll()
        shell("cmd notification allow_listener $listener")
        withTimeout(TIMEOUT) { container.listener.connected.first { it } }
        select(SHELL)
    }

    @After
    fun tearDown() = runBlocking {
        shell("cmd notification disallow_listener $listener")
        container.events.deleteAll()
        container.finance.reset()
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
        // `cmd notification` can snooze only since Android 11.
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        // A snoozed key stays suppressed after the test, so every run needs a new one.
        post("snoozed-${System.nanoTime()}", "text")
        val key = awaitPosted(1).single().event.key

        shell("cmd notification snooze --for 60000 $key")

        val removed = awaitRecorded(EventType.REMOVED, 1).single().event
        assertEquals(key, removed.key)
        assertEquals("SNOOZED", removed.removalReason?.name)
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

    @Test
    fun recordsWhileTheKeyOfAFinanceStoreWithRulesIsLost() = runBlocking {
        storeRule()
        FinanceStore.keys().delete()
        container.finance.retry()

        assertEquals(RulesState.Unavailable(StorageProblem.KEY_LOST), container.rules.state.value)
        assertRecords()
    }

    @Test
    fun recordsWhileAFinanceStoreWithRulesIsCorrupt() = runBlocking {
        storeRule()
        (container.finance as SqliteFinanceRepository).close()
        FinanceStore.databaseFile(app).writeBytes(ByteArray(8192) { (it % 251).toByte() })
        container.finance.retry()

        assertEquals(RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE), container.rules.state.value)
        assertRecords()
    }

    @Test
    fun recordsWhileAFinanceStoreWithRulesIsLocked() = runBlocking {
        storeRule()
        (container.finance as SqliteFinanceRepository).close()
        val other = SQLiteDatabase.openDatabase(
            FinanceStore.databaseFile(app).path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        other.use {
            // Exclusive: nobody else can even read. The transaction belongs to this thread.
            it.beginTransaction()
            try {
                container.finance.retry()
                assertTrue(container.rules.state.value is RulesState.Unavailable)
                assertRecords()
            } finally {
                it.endTransaction()
            }
        }
    }

    /** S28: nothing of the app is on the screen. */
    @Test
    fun aNotificationBecomesATransactionToReviewWithTheUiClosed() = runBlocking {
        var activities = 0
        val watch = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                activities++
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(watch)
        try {
            storePaymentRule()
            container.processing.change { ProcessingSettings(default = ProcessingMode.PREPARE) }

            post("payment-${System.nanoTime()}", "Paid\u00A012.50\u00A0EUR")
            withTimeout(TIMEOUT) { container.transactions.changes.first { transactions().isNotEmpty() } }

            val transaction = transactions().single()
            assertEquals(Review.NEEDS_REVIEW, transaction.review)
            assertEquals(0, transaction.primary.money.amount!!.compareTo(BigDecimal("12.50")))
            assertEquals(0, activities)
        } finally {
            app.unregisterActivityLifecycleCallbacks(watch)
        }
    }

    private suspend fun transactions() = container.transactions.page(TransactionQuery(), null, 10)
        .entries.map { (it as TransactionEntry.Readable).stored.transaction }

    private suspend fun storePaymentRule() {
        container.finance.reset()
        val institution = InstitutionId.random()
        val account = AccountId.random()
        val currency = CurrencyId.random()
        container.finance.update {
            it.copy(
                institutions = mapOf(institution to Institution(institution, "Demo Bank", packages = setOf(SHELL))),
                accounts = mapOf(account to Account(account, institution, "Demo card", currency)),
                currencies = mapOf(currency to Currency(currency, "EUR", "Euro", precision = 2)),
            )
        }
        val rule = Rule(
            id = RuleId.random(),
            name = "Demo payment",
            institutionId = institution,
            packageName = SHELL,
            purpose = Purpose.OPERATION,
            all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("Paid"))),
            reads = listOf(Read(setOf(SourceField.TEXT), listOf(Bank.template("Paid {booked}")))),
            values = Values(TransactionType.EXPENSE, account = account),
        )
        container.rules.save(rule, null)
    }

    private suspend fun storeRule() {
        container.finance.reset()
        val institution = InstitutionId.random()
        container.finance.update { it.addInstitution(institution, "Example Bank", null) }
        val condition = Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("visible"))
        val rule = Rule(
            id = RuleId.random(),
            name = "Example rule",
            institutionId = institution,
            packageName = SHELL,
            purpose = Purpose.OPERATION,
            all = listOf(condition),
        )
        container.rules.save(rule, null)
    }

    /** The collector knows nothing of the finance store. */
    private suspend fun assertRecords() {
        post("recorded", "visible")
        assertEquals("visible", awaitPosted(1).single().event.text.text)
    }

    private suspend fun select(packageName: String) {
        assertTrue(container.settings.update { AppSettings(true, setOf(packageName)) })
    }

    private suspend fun awaitPosted(count: Int) = awaitRecorded(EventType.POSTED, count)

    /** Only counts what this test posted: earlier tests leave notifications, and Android groups them. */
    private suspend fun awaitRecorded(type: EventType, count: Int): List<StoredEvent> {
        val own = { events: List<StoredEvent> -> events.filter { it.event.type == type && it.event.tag in tags } }
        await { events -> own(events).takeIf { it.size >= count } }
        // If a callback were recorded twice, the second copy would follow the first.
        delay(1_000)
        return await(own).also { assertEquals(count, it.size) }
    }

    private suspend fun <T : Any> await(pick: (List<StoredEvent>) -> T?): T {
        val snapshot = withTimeout(TIMEOUT) {
            container.events.history.first { !it.loading && pick(it.events) != null }
        }
        return checkNotNull(pick(snapshot.events))
    }

    // Arguments are split on spaces without any quoting, so [text] must not contain plain spaces.
    private fun post(tag: String, text: String) {
        tags += tag
        shell("cmd notification post -t Title $tag $text")
    }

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
