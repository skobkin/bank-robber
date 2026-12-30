package skobkin.bankrobber.ui.finance.rules

import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.finance.transactions.EditorTarget
import skobkin.bankrobber.ui.finance.transactions.ProvideLookups
import skobkin.bankrobber.ui.finance.transactions.TransactionEditorScreen
import skobkin.bankrobber.ui.finance.transactions.TransactionEditorViewModel
import skobkin.bankrobber.ui.finance.transactions.openPoints
import skobkin.bankrobber.ui.finance.transactions.proposalOf

/** Renders and reads only: no taps, typing or scrolling. */
@RunWith(AndroidJUnit4::class)
class RuleCheckRenderTest : RuleCheckUiTest() {
    private fun show(event: String): RuleCheckViewModel {
        lateinit var model: RuleCheckViewModel
        rule.runOnUiThread {
            model = RuleCheckViewModel(
                event,
                container.finance,
                container.rules,
                container.events,
                container.transactions,
                container.lookups,
                container.proposals,
            )
            rule.activity.setContent {
                BankRobberTheme {
                    ProvideLookups(container.lookups) { RuleCheckScreen(model, {}, {}, {}, {}) }
                }
            }
        }
        awaitThat { model.check is CheckState.Ready && !model.reading }
        return model
    }

    @Test
    fun aRecognizedOperationShowsItsValuesAndActions() {
        seedBank()
        save(cardPurchase())

        show(record(PURCHASE))

        await(hasText("Everything needed was read.", substring = true))
        await(hasText("Shop or person: Coffee House"))
        await(hasText("Create transaction with these values"))
        await(hasText("New rule for this app"))
        await(hasText("Enter by hand"))
    }

    @Test
    fun anIgnoredNotificationSaysWhyAndOffersNoValues() {
        seedBank()
        save(cardPurchase())
        save(exclusion())

        show(record("Purchase declined"))

        await(hasText("This notification is ignored."))
        await(hasText("Declined payments", substring = true))
        await(hasText("Enter by hand"))
        awaitGone(hasText("Create transaction with these values"))
    }

    @Test
    fun theNotificationIsShownWithItsLineBreaks() {
        seedBank()
        save(cardPurchase())

        show(record("$PURCHASE\nSecond line"))

        await(hasText("$PURCHASE\nSecond line", substring = true))
    }

    @Test
    fun aDeletedNotificationIsSaidToBeGone() {
        seedBank()
        save(cardPurchase())
        rule.runOnUiThread {
            val model = RuleCheckViewModel(
                "no-such-event",
                container.finance,
                container.rules,
                container.events,
                container.transactions,
                container.lookups,
                container.proposals,
            )
            rule.activity.setContent {
                BankRobberTheme { ProvideLookups(container.lookups) { RuleCheckScreen(model, {}, {}, {}, {}) } }
            }
        }

        await(hasText("The notification was deleted, so it cannot be checked."))
    }

    @Test
    fun theEditorListsWhatIsLeftToCheck() {
        seedBank()
        save(unclear())
        val event = record(UNCLEAR)
        val check = show(event)
        rule.runOnUiThread { check.create() }
        // The screen takes the token at once to navigate, so the editor is given a proposal of its own.
        awaitThat { !check.reading }
        val ready = check.check as CheckState.Ready
        lateinit var model: TransactionEditorViewModel
        rule.runOnUiThread {
            val proposal = checkNotNull(proposalOf(event, ready.checked.evaluation))
            model = TransactionEditorViewModel(
                container.finance,
                container.transactions,
                container.events,
                SavedStateHandle(),
                EditorTarget.New(event, container.proposals.offer(proposal)),
                '.',
                proposals = container.proposals,
            )
            rule.activity.setContent {
                BankRobberTheme {
                    ProvideLookups(container.lookups) { TransactionEditorScreen(model, true, {}, {}) }
                }
            }
        }

        await(hasText("Please check") and isHeading())
        val point = hasText("Amount: The number can mean two amounts.")
        await(point and isOff())
        rule.runOnUiThread { model.tick(checkNotNull(model.editing).openPoints().first(), true) }
        await(point and isOn())
        await(hasText("This number can mean two amounts. Which one is it?"))
        await(hasText("1.250"))
        await(hasText("1250"))
    }
}
