package skobkin.bankrobber.ui.finance.rules

import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values

/** The check of a notification, on the bank of [RuleEditorUiTest]. */
abstract class RuleCheckUiTest : RuleEditorUiTest() {
    protected fun exclusion(words: String = "declined") = cardPurchase().copy(
        name = "Declined payments",
        purpose = Purpose.EXCLUSION,
        all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf(words))),
        reads = emptyList(),
        values = Values(),
        currencyTokens = emptyMap(),
    )

    /** Reads an amount that can mean two numbers and names no account of the bank. */
    protected fun unclear(): Rule {
        val rule = cardPurchase()
        return rule.copy(values = rule.values.copy(account = null))
    }

    protected companion object {
        const val UNCLEAR = "Purchase 1,250 \u20bd at Coffee House. Balance 3 000 \u20bd"
    }
}
