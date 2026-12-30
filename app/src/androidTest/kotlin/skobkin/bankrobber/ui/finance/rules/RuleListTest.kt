package skobkin.bankrobber.ui.finance.rules

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.finance.FinanceUiTest

@RunWith(AndroidJUnit4::class)
class RuleListTest : FinanceUiTest() {
    private val institution = InstitutionId.random()

    private val stored get() = (container.rules.state.value as RulesState.Ready).rules.map { it.rule }

    private fun open(): Unit = runBlocking {
        seed { it.addInstitution(institution, "Example Bank", null) }
        container.rules.save(
            Rule(
                id = RuleId.random(),
                name = "Card purchase",
                institutionId = institution,
                packageName = "com.example.bank",
                purpose = Purpose.EXCLUSION,
                all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("Declined"))),
            ),
            null,
        )
        tap("Rules")
        awaitText("Example Bank \u00b7 com.example.bank")
    }

    @Test
    fun aRuleIsShownWithItsProblemAndSwitched() {
        open()
        awaitText("The app is not linked to the institution, so the rule is not used.")
        val row = hasText("Card purchase") and isToggleable()

        await(row and isOn())
        tap(row)
        await(row and isOff())

        assertEquals(listOf(false), stored.map { it.enabled })
    }

    @Test
    fun aRuleIsDuplicatedSwitchedOffAndDeletedAfterAConfirmation() {
        open()

        tapIcon("Duplicate Card purchase")
        await(hasText("Card purchase (copy)") and isToggleable() and isOff())
        tapIcon("Delete Card purchase")
        tapInDialog("Delete")
        awaitGone(hasText("Card purchase") and isToggleable())

        assertEquals(listOf("Card purchase (copy)"), stored.map { it.name })
    }

    @Test
    fun theRulesOfAnInstitutionAreReachedFromIt() {
        seed { it.addInstitution(institution, "Example Bank", null) }

        openInstitution("Example Bank")
        tap("Show rules")

        awaitText("Rules of Example Bank")
        awaitText("No rules yet. A rule reads an operation from the notifications of one app.")
    }
}
