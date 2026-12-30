package skobkin.bankrobber.ui.finance.rules

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.activity.compose.setContent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.BankRobberApp
import skobkin.bankrobber.MainActivity
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.finance.transactions.ProvideLookups
import java.io.File
import java.security.MessageDigest
import java.util.UUID

private const val APP = "com.example.bank"
private const val EVENTS = 1_000
private const val WAIT_MILLIS = 600_000L
private const val BLOCKED_MILLIS = 1_000L

/**
 * The comparison of a draft with a thousand notifications, by the real storage and screen. Without taps.
 * The times go to the log under [TAG]; asserted is only that the main thread is never blocked for long.
 */
@RunWith(AndroidJUnit4::class)
class ComparisonVolumeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as BankRobberApp
    private val container get() = app.container

    private val institution = InstitutionId.random()
    private val account = AccountId.random()
    private var textLength = 0

    init {
        check(app.packageName.endsWith(".devicetest")) { "Not the device test build" }
    }

    @Before
    fun emptyStorage() = runBlocking {
        container.finance.reset()
        container.events.deleteAll()
    }

    @After
    fun removeData() = emptyStorage()

    @Test
    fun tenRulesTwoOfWhichMatch() = compared(10, matching = 2)

    @Test
    fun aHundredRulesFiveOfWhichMatch() = compared(100, matching = 5)

    @Test
    fun tenRules() = compared(10)

    @Test
    fun fiftyRules() = compared(50)

    @Test
    fun aHundredRules() = compared(100)

    /**
     * [matching] of the [rules] recognize every notification and read it; all of them doing so is the most
     * work they can make.
     */
    private fun compared(rules: Int, matching: Int = rules) {
        val edited = seed(rules, matching)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            lateinit var model: RuleEditorViewModel
            scenario.onActivity { activity ->
                model = RuleEditorViewModel(
                    container.finance,
                    container.rules,
                    container.events,
                    container.lookups,
                    SavedStateHandle(),
                    RuleTarget.Existing(edited),
                )
                activity.setContent {
                    BankRobberTheme {
                        ProvideLookups(container.lookups) { ComparisonScreen(model, onOpen = {}, onBack = {}) }
                    }
                }
            }
            await { model.editing != null }
            // A description that no other rule gives: every notification is read differently.
            onMain { model.edit { it.copy(values = it.values.copy(description = "Card")) } }
            val files = databases()

            val idle = frames { SystemClock.sleep(3_000) }
            var loaded = 0L
            val started = SystemClock.elapsedRealtime()
            val frames = frames {
                onMain { model.comparison.start() }
                await { model.comparison.state.value !is ComparisonState.Waiting }
                loaded = SystemClock.elapsedRealtime() - started
                await { model.comparison.state.value is ComparisonState.Done }
            }
            val total = SystemClock.elapsedRealtime() - started

            val result = (model.comparison.state.value as ComparisonState.Done).result
            assertEquals(EVENTS, result.compared)
            assertEquals(EVENTS, result.differences.getValue(Change.CHANGED).size)

            // Once more with the history read already, and cancelled after a tenth.
            onMain { model.comparison.start() }
            await {
                val state = model.comparison.state.value
                state is ComparisonState.Running && state.done.value >= EVENTS / 10
            }
            val done = (model.comparison.state.value as ComparisonState.Running).done
            val cancelled = SystemClock.elapsedRealtime()
            onMain { model.comparison.cancel() }
            val cancelling = SystemClock.elapsedRealtime() - cancelled
            assertEquals(ComparisonState.Idle(Idle.CANCELLED), model.comparison.state.value)
            SystemClock.sleep(500)
            val reached = done.value
            SystemClock.sleep(1_000)
            assertEquals("The cancelled run goes on", reached, done.value)
            assertTrue(reached < EVENTS)

            // And again in full, with the history read already.
            val again = SystemClock.elapsedRealtime()
            onMain { model.comparison.start() }
            await { model.comparison.state.value is ComparisonState.Done }
            val evaluating = SystemClock.elapsedRealtime() - again

            assertEquals("The databases changed", files, databases())
            // The main thread was not blocked while the comparison ran.
            assertTrue(frames.count > 1)
            assertTrue("A frame took ${frames.longest} ms", frames.longest < BLOCKED_MILLIS)
            Log.i(
                TAG,
                "rules=$rules matching=$matching events=$EVENTS textChars=$textLength historyMs=$loaded totalMs=$total " +
                    "againMs=$evaluating cancelMs=$cancelling stoppedAt=$reached frames=${frames.count} " +
                    "longestFrameMs=${frames.longest} idleLongestFrameMs=${idle.longest}",
            )
        } finally {
            scenario.close()
        }
    }

    private class Frames(var count: Int = 0, var longest: Long = 0)

    /** The frames the main thread got while [block] ran on this one, and the longest wait for one. */
    private fun frames(block: () -> Unit): Frames {
        val frames = Frames()
        var running = true
        var last = 0L
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val now = SystemClock.elapsedRealtime()
                if (last != 0L) {
                    frames.count++
                    frames.longest = maxOf(frames.longest, now - last)
                }
                last = now
                if (running) Choreographer.getInstance().postFrameCallback(this)
            }
        }
        onMain { Choreographer.getInstance().postFrameCallback(callback) }
        block()
        onMain { running = false }
        return frames
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        instrumentation.runOnMainSync(action)
    }

    private fun await(condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + WAIT_MILLIS
        while (true) {
            var met = false
            onMain { met = condition() }
            if (met) return
            check(SystemClock.elapsedRealtime() < end) { "Not reached in time" }
            SystemClock.sleep(20)
        }
    }

    private fun databases(): List<String> = listOf(
        File(app.noBackupFilesDir, "events.db"),
        FinanceStore.databaseFile(app),
    ).map { file ->
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }

    /** An institution, [rules] rules of its app and the notifications they read. Returns one of the rules. */
    private fun seed(rules: Int, matching: Int): RuleId = runBlocking {
        container.finance.update {
            val next = it.addInstitution(institution, "Example Bank", null)
                .linkPackage(institution, APP)
                .useTemplate(checkNotNull(IsoCurrencies.find("RUB")), CurrencyId.random())
            val rouble = checkNotNull(next.currencyByCode("RUB")).id
            next.addAccount(account, institution, AccountDetails("Black", rouble))
        }
        val rouble = checkNotNull((container.finance.state.value as FinanceState.Ready).catalog.currencyByCode("RUB")).id
        val saved = (1..rules).map { number ->
            val rule = Rule(
                id = RuleId.random(),
                name = "Card purchase $number",
                institutionId = institution,
                packageName = APP,
                purpose = Purpose.OPERATION,
                all = listOf(
                    Condition(
                        setOf(SourceField.TEXT),
                        ConditionTest.CONTAINS,
                        listOf(if (number <= matching) "Purchase" else "Refund $number"),
                    ),
                ),
                reads = listOf(
                    Read(
                        setOf(SourceField.TEXT, SourceField.BIG_TEXT),
                        listOf(Option(Pattern(template = "Purchase {booked} at {merchant}. Balance {any}"))),
                    ),
                ),
                values = Values(type = TransactionType.EXPENSE, account = account),
                currencyTokens = mapOf("\u20bd" to rouble),
            )
            container.rules.save(rule, null).rule.id
        }
        repeat(EVENTS) { container.events.append(event(it)) }
        saved.first()
    }

    private fun event(number: Int): CapturedEvent {
        val text = "Purchase ${number + 1},50 \u20bd at Coffee House $number. Balance 3 000 \u20bd"
        // As long as a notification of a bank with some advertising below.
        val big = text + "\nThank you for paying with Example Bank.".repeat(5)
        textLength = text.length + big.length
        val id = UUID.randomUUID().toString()
        return CapturedEvent(
            id = id,
            type = EventType.POSTED,
            capturedAt = 1_790_000_000_000 + number,
            timezoneId = "UTC",
            utcOffsetSeconds = 0,
            packageName = APP,
            appLabel = "Example Bank",
            key = id,
            notificationId = 1,
            tag = null,
            groupKey = null,
            group = null,
            isGroupSummary = false,
            channelId = null,
            flags = 0,
            category = null,
            postTime = 0,
            notificationWhen = 0,
            removalReason = null,
            template = null,
            text = NotificationText(title = "Example Bank", text = text, bigText = big),
            extras = emptyList(),
        )
    }

    private companion object {
        const val TAG = "ComparisonVolume"
    }
}
