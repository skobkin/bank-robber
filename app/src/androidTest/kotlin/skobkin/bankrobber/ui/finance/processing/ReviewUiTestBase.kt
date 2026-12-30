package skobkin.bankrobber.ui.finance.processing

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Before
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionQuery
import skobkin.bankrobber.ui.finance.transactions.TransactionUiTestBase

/** The synthetic bank and wallet with their rules, processed by the app's own processor. */
@OptIn(ExperimentalTestApi::class)
abstract class ReviewUiTestBase : TransactionUiTestBase() {
    @Before
    fun syntheticBank() {
        seed { SyntheticReplay.catalog }
        runBlocking {
            container.processing.open()
        }
    }

    /** Saves [rules] and switches processing on, as the owner does it on the settings screen. */
    protected fun processingOn(rules: List<Rule> = SyntheticReplay.profile) {
        saveRules(rules)
        runBlocking {
            container.processing.change { ProcessingSettings(default = ProcessingMode.PREPARE) }
        }
        awaitThat { (container.processing.state.value as? ProcessingState.Ready)?.switching == false }
        rest()
    }

    /**
     * Until the processor has dealt with everything that was there, and rests: a promotion recorded now is
     * the last it comes to. Only then does it prove something that nothing else happened, and only then does
     * it leave alone what is appended without a signal.
     */
    protected fun rest() {
        val marker = capture(notification(16))
        awaitThat { state(marker) != null && state(marker) != DecisionState.WAITING }
        awaitThat { !container.processor.state.value.running }
    }

    protected fun saveRules(rules: List<Rule>) = runBlocking {
        container.rules.open()
        for (rule in rules) container.rules.save(rule, null)
    }

    /** A recorded notification of the replay, with [body] instead of its text. */
    protected fun notification(
        line: Int,
        later: Long = 0,
        key: String? = null,
        body: String? = null,
    ): CapturedEvent {
        val original = SyntheticReplay.line(line)
        val text = original.text
        return original.copy(
            id = UUID.randomUUID().toString(),
            capturedAt = original.capturedAt + later,
            postTime = original.postTime + later,
            key = key ?: original.key,
            text = if (body == null) text else text.copy(text = body, bigText = text.bigText?.let { body }),
        )
    }

    /** Appends without waking the processor, which [wake] does. */
    protected fun append(event: CapturedEvent): String {
        runBlocking { container.events.append(event) }
        return event.id
    }

    protected fun wake() = container.processor.signal()

    protected fun capture(event: CapturedEvent): String = append(event).also { wake() }

    protected fun decision(eventId: String): DecisionLookup = runBlocking { container.processing.decision(eventId) }

    protected fun state(eventId: String) = (decision(eventId) as? DecisionLookup.Found)?.state

    protected fun awaitState(eventId: String, state: DecisionState) = awaitThat { state(eventId) == state }

    protected fun entries() = runBlocking { container.transactions.page(TransactionQuery(), null, 20) }
        .entries.map { (it as TransactionEntry.Readable).stored }

    protected fun links(eventId: String) = runBlocking { container.transactions.ofEvent(eventId) }.size

    /** A row that opens something. */
    protected fun open(part: String) =
        tap(hasText(part, substring = true) and hasClickAction() and !hasAnyAncestor(isDialog()))

    /** The dashboard and the list say [count]; starts and ends on the dashboard. */
    protected fun assertToReview(count: Int) {
        if (count == 0) {
            awaitText("Transactions")
            awaitGone(hasText("to review", substring = true))
        } else {
            awaitText("\u00b7 $count to review")
        }
        openTransactions()
        await(hasText("Needs review ($count)") and isSelectable())
        tapIcon("Back")
    }

    protected fun screenshot(name: String) {
        rule.waitForIdle()
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /sdcard/Download/review-$name.png")
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    protected companion object {
        const val UPDATE = "May update an earlier notification"
        const val COUNTERPART = "May be a transfer that is already recorded"
        const val MISSING = "Still missing:"
        const val ADDITIONAL = "Possible additional amount"
        const val WAITING = "Waiting for your decision"
        const val PREPARED = "Prepared from a notification"
        const val CREATE = "Create transaction with these values"
    }
}
