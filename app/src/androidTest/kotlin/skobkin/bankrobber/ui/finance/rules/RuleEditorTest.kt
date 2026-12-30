package skobkin.bankrobber.ui.finance.rules

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuleEditorTest : RuleEditorUiTest() {
    private val shop = "Coffee ${UUID.randomUUID().toString().take(8)}"
    private val purchase = "Purchase 1 250,50 \u20bd at $shop. Balance 3 000 \u20bd"

    private fun newRule() {
        seedBank()
        record(purchase)
        openInstitution("Example Bank")
        tap("New rule")
        awaitText("Where it comes from")
    }

    private fun openSaved() {
        seedBank()
        record(purchase)
        save(cardPurchase())
        tap("Rules")
        tap("Edit")
        awaitText("Edit rule")
    }

    @Test
    fun aRuleIsWrittenFromASampleTriedSavedAndOpenedAgain() {
        newRule()
        tap("App: Choose")
        tapInDialog("Example Bank ($APP)")
        tap("Choose a notification")
        tap(hasText(purchase, substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))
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

        await(hasText("Amount: \u201c1 250,50 \u20bd\u201d"))
        tap("Save")
        awaitThat { stored.size == 1 }

        assertEquals("Card purchase", stored.single().name)
        tap("Show rules")
        tap("Edit")
        awaitText("Edit rule")
        await(field("Name") and hasText("Card purchase"))
    }

    @Test
    fun leavingWithChangesAsksAndKeepsNothing() {
        openSaved()
        type("Name", "Changed")

        systemBack()
        tapInDialog("Discard")

        awaitText("Card purchase")
        assertEquals("Card purchase", stored.single().name)
    }

    @Test
    fun inputSurvivesRecreationWhileTheResultIsOpen() {
        openSaved()
        // Without a sample the result has no parts to wait for.
        chooseSample()
        type("Name", "Changed")
        tap("Show result")
        awaitText("This rule alone")

        rule.activityRule.scenario.recreate()

        awaitText("This rule alone")
        // Back in the dialog's own window: the activity's dispatcher would not reach it.
        tap(hasContentDescription("Back") and hasAnyAncestor(isDialog()))
        await(field("Name") and hasText("Changed"))
    }

    @Test
    fun aResultFollowsWhatIsTyped() {
        openSaved()
        tap("Choose a notification")
        tap(hasText(purchase, substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))
        await(hasText("Amount: \u201c1 250,50 \u20bd\u201d"))

        type("Wording", "Refund {booked}")

        awaitGone(hasText("Amount: \u201c1 250,50 \u20bd\u201d"))
    }

    private fun chooseSample() {
        tap("Choose a notification")
        tap(hasText(purchase, substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))
        await(hasText("Amount: \u201c1 250,50 \u20bd\u201d"))
    }

    @Test
    fun aLineOfTheSampleBecomesAWordingWhosePlaceholdersArePutByButtons() {
        newRule()
        tap("App: Choose")
        tapInDialog("Example Bank ($APP)")
        tap("Choose a notification")
        tap(hasText(purchase, substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))

        tap(hasText(purchase) and hasClickAction())
        tap("Use this line")

        await(field("Wording") and hasText(purchase))
        tap("Amount {booked}")
        await(field("Wording") and hasText("$purchase{booked}"))
    }

    @Test
    fun anOpenPanelFollowsItsWordingWhenItMoves() {
        openSaved()
        // Opened while there is one wording only, so that the panel to open can be told apart.
        tap(hasText("Only for this wording", substring = true))
        tap("Add another wording")
        tap(hasContentDescription("Move down: wording 1 of pattern 1"))

        await(field("Wording 2") and hasText("Purchase {booked}", substring = true))
        await(hasText("Only if the amount is in", substring = true))
        tap(hasContentDescription("Remove wording 2 of pattern 1"))
        awaitGone(hasText("Only if the amount is in", substring = true))
    }

    @Test
    fun theCursorDoesNotGoToTheWordingThatTakesItsPlace() {
        openSaved()
        tap("Add another wording")
        val typing = hasSetTextAction() and isFocused()

        tap(field("Wording 1"))
        await(field("Wording 1") and isFocused())
        tapIcon("Move down: wording 1 of pattern 1")
        await(field("Wording 2") and hasText("Purchase {booked}", substring = true))
        rule.onNode(typing).assertDoesNotExist()

        tap(field("Wording 1"))
        await(field("Wording 1") and isFocused())
        tapIcon("Remove wording 1 of pattern 1")
        await(field("Wording") and hasText("Purchase {booked}", substring = true))
        rule.onNode(typing).assertDoesNotExist()
    }

    @Test
    fun aPartOpenedByAMistakeStaysOpenWhileItIsCorrected() {
        openSaved()
        val header = hasText("Lines to skip", substring = true) and hasClickAction()
        val line = field("Start of line 1")
        tap(header)
        tap("Add a line to skip")
        await(line)
        tap(header)
        awaitGone(line)

        tap("Save")
        await(line and anyError and isFocused())
        rule.onNode(line).performTextInput("Bonus")
        // The mistake goes with the next result.
        awaitGone(line and anyError)

        rule.onNode(line).assert(isFocused())
        rule.onNode(line).performTextInput(" points")
        await(line and hasText("Bonus points") and isFocused())
    }

    @Test
    fun theAppIsLinkedOnlyAfterTheQuestion() {
        seedBank()
        seed { it.unlinkPackage(institution, APP) }
        save(cardPurchase())
        tap("Rules")
        tap("Edit")
        awaitText("Edit rule")

        tap("Link the app")
        tapInDialog("Link the app")

        awaitThat { APP in catalog.institutions.getValue(institution).packages }
    }

    @Test
    fun theMarksStayWhileTheWordingIsTyped() {
        openSaved()
        chooseSample()

        type("Wording", "Purchase {booked} at {merchant}. Balance ")

        // Without waiting for the next result.
        rule.onNode(hasText("Shop or person: \u201c$shop\u201d")).assertExists()
    }

    @Test
    fun theSampleChooserSurvivesRecreation() {
        openSaved()
        tap("Choose a notification")

        rule.activityRule.scenario.recreate()

        await(hasText(purchase, substring = true) and hasAnyAncestor(isDialog()))
    }
}
