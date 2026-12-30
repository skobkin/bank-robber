package skobkin.bankrobber.ui.finance.rules

import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComparisonScreenTest : RuleEditorUiTest() {
    private fun compared() {
        seedBank()
        record(PURCHASE)
        save(cardPurchase().copy(enabled = false))
        tap("Rules")
        tapIcon("Edit Card purchase")
        tap("Compare with history")
        awaitText("What would change")
    }

    @Test
    fun anEntryOpensItsNotificationAndTheSameComparisonIsThereOnTheWayBack() {
        compared()

        tap(hasText(PURCHASE, substring = true))
        awaitGone(hasText("What would change"))
        systemBack()

        awaitText("Newly recognized")
    }

    @Test
    fun anEditDiscardsTheComparisonAndSaysSo() {
        compared()
        systemBack()
        type("Name", "Card payments")

        tap("Compare with history")

        awaitText(
            "This rule, or your other rules, accounts or categories, changed or could not be read since, so the earlier comparison no longer holds.",
        )
        tap("Compare again")
        awaitText("What would change")
    }
}
