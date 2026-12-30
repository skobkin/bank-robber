package skobkin.bankrobber.ui.finance.rules

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.TransactionEntry

/** The whole way of acceptance point 3. */
@RunWith(AndroidJUnit4::class)
class RuleCheckTest : RuleCheckUiTest() {
    private fun linked(event: String) = runBlocking { container.transactions.ofEvent(event) }
        .map { (it as TransactionEntry.Readable).stored.transaction }

    private fun openNotification() {
        tap("History")
        tap(hasText("Example Bank", substring = true) and hasClickAction())
    }

    private fun checked(text: String = PURCHASE, save: Boolean = true): String {
        seedBank()
        val event = record(text)
        if (save) save(cardPurchase())
        openNotification()
        tap("Check with rules")
        return event
    }

    private fun back() = tapIcon("Back")

    /** A button or row of the check, which is off while the screen reads again after a return. */
    private fun use(matcher: SemanticsMatcher) = tap(matcher and hasClickAction() and isEnabled())

    private fun use(text: String) = use(hasText(text))

    @Test
    fun fromNoRulesARuleIsCreatedTriedSavedAndUsed() {
        val event = checked(save = false)
        awaitText("No rule recognizes this notification.")

        use("New rule for this app")
        type("Name", "Card purchase")
        tap("Add a condition")
        type("Words", "Purchase")
        tap("Add a pattern")
        type("Wording", "Purchase {booked} at {merchant}. Balance {any}")
        tap("Expense")
        tap("Add a sign")
        type("Sign as it is written", "\u20bd")
        tap("Means: Choose")
        tapInDialog("RUB \u2013 Russian Ruble")
        tap("Save")
        awaitThat { stored.size == 1 }

        // The rule names no account, so it is chosen here.
        use("Create transaction with these values")
        tap("Paid from account: not chosen")
        tap(hasText("Black", substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))
        tap("Save for review")

        awaitThat { linked(event).size == 1 }
        assertEquals("Coffee House", linked(event).single().merchant)
        assertEquals(Review.NEEDS_REVIEW, linked(event).single().review)
        await(hasText("Add another"))
        await(hasText("Already linked to this notification"))
    }

    @Test
    fun cancellingStoresNothingAndTheWayCanBeTakenAgain() {
        val event = checked()
        use("Create transaction with these values")
        type("Merchant text", "Mine")
        back()
        tapInDialog("Discard")

        assertEquals(0, linked(event).size)
        use("Create transaction with these values")
        await(field("Merchant text") and hasText("Coffee House"))
    }

    @Test
    fun aSecondTransactionIsAddedOnlyOnRequest() {
        val event = checked()
        use("Create transaction with these values")
        tap("Approve")
        awaitThat { linked(event).size == 1 }

        use("Add another")
        tap("Save draft")

        awaitThat { linked(event).size == 2 }
    }

    @Test
    fun theEditsSurviveRecreation() {
        checked()
        use("Create transaction with these values")
        type("Merchant text", "Mine")

        rule.activityRule.scenario.recreate()

        await(field("Merchant text") and hasText("Mine"))
    }

    @Test
    fun enteringByHandAfterAnAbandonedProposalStartsEmpty() {
        checked()
        use("Create transaction with these values")
        awaitText("New transaction")
        back()

        use("Enter by hand")

        await(hasText("Account: not chosen"))
        awaitGone(hasText("Coffee House", substring = true))
    }

    private fun switchOffTheRule() = runBlocking {
        val state = container.rules.state.value as RulesState.Ready
        val saved = state.rules.single()
        container.rules.setEnabled(saved.rule.id, saved.revision, false)
    }

    @Test
    fun aRuleSwitchedOffBehindTheScreenNeedsANewLookAtTheTap() {
        checked()
        await(hasText("Create transaction with these values"))
        switchOffTheRule()

        use("Create transaction with these values")

        awaitText("No rule recognizes this notification.")
    }

    @Test
    fun leavingAndReturningShowsTheNewResult() {
        checked()
        use("Create transaction with these values")
        awaitText("New transaction")
        switchOffTheRule()

        back()

        awaitText("No rule recognizes this notification.")
    }

    @Test
    fun aValueIsCorrectedAndTheTransactionIsOpenedAgain() {
        val event = checked()
        use("Create transaction with these values")
        type("Merchant text", "Coffee Corner")
        tap("Save for review")
        awaitThat { linked(event).size == 1 }

        use(hasText("250.50", substring = true))
        tap("Edit")
        await(field("Merchant text") and hasText("Coffee Corner"))
        type("Merchant text", "Coffee Place")
        tap("Approve")

        awaitThat { linked(event).single().review == Review.APPROVED }
        assertEquals("Coffee Place", linked(event).single().merchant)
    }

    @Test
    fun anOpenPointIsNamedBeforeSavingAndBlocksApprovalUntilItIsTicked() {
        seedBank()
        val event = record("Purchase 250 \u20bd at Coffee House. Balance 3 000 \u20bd. Card mystery")
        val rule = cardPurchase()
        val card = Read(setOf(SourceField.TEXT), listOf(Option(Pattern(template = "Card {card}"))))
        save(rule.copy(reads = rule.reads + card))
        openNotification()
        tap("Check with rules")
        use("Create transaction with these values")
        awaitText("Please check")
        val point = hasText("Card: The name in the notification matches no account or card.") and hasClickAction()

        tap("Approve")
        await(hasText("Needed for approval"))
        tapInDialog("Keep editing")
        tap("Save for review")
        await(hasText("Save without these points?"))
        tapInDialog("Cancel")
        assertEquals(0, linked(event).size)

        tap(point)
        await(point and isOn())
        tap(point)
        await(point and isOff())
        tap(point)
        tap("Approve")

        awaitThat { linked(event).size == 1 }
        assertEquals(Review.APPROVED, linked(event).single().review)
    }

    @Test
    fun aCommentDraftSurvivesTheCheckAndSavedCommentsStayWithTheirNotifications() {
        seedBank()
        save(cardPurchase())
        record(PURCHASE)
        record(PURCHASE.replace("Coffee House", "Tea House"))
        fun open(name: String) = tap(hasText(name, substring = true) and hasClickAction())
        fun saveComment() {
            tap("Save comment")
            awaitText("Saved")
        }
        tap("History")
        open("Coffee House")
        type("Comment", "About coffee")
        saveComment()
        back()
        open("Tea House")
        type("Comment", "About tea")

        tap("Check with rules")
        await(hasText("Create transaction with these values"))
        back()

        await(field("Comment") and hasText("About tea"))
        saveComment()
        back()
        open("Coffee House")
        await(field("Comment") and hasText("About coffee"))
    }
}
