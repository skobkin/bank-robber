package skobkin.bankrobber.ui.finance.rules

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.rules.PatternError
import skobkin.bankrobber.finance.rules.PatternFault
import skobkin.bankrobber.finance.rules.PatternProblem
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.fixtureRules
import skobkin.bankrobber.finance.rules.purchase
import skobkin.bankrobber.finance.rules.saveErrors
import skobkin.bankrobber.finance.rules.transfer
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType

class RuleDraftTest {
    private val rule = Bank.rule("Pay {booked}")
    private val draft = RuleDraft.of(rule)

    private fun errors(draft: RuleDraft) = (draft.toRule() as DraftResult.Refused).errors

    private fun ofRule(place: RulePlace, problem: RuleProblem) = DraftError.OfRule(RuleError(place, problem))

    /** As the editor keeps it in saved state. */
    private fun RuleDraft.restored() =
        Json.decodeFromString(RuleDraft.serializer(), Json.encodeToString(RuleDraft.serializer(), this))

    @Test
    fun loadingAndSavingARuleWithoutTouchingItGivesTheSameRule() {
        val all = fixtureRules + purchase + transfer
        assertTrue(all.size > 10)
        for (rule in all.map { it.copy(editedAt = 17) }) {
            assertEquals("the sample rule is sound", emptyList<RuleError>(), saveErrors(rule))
            assertEquals(DraftResult.Ready(rule), RuleDraft.of(rule).restored().toRule())
        }
    }

    @Test
    fun anEmptyDraftSaysWhatIsMissingAtItsFields() {
        val empty = RuleDraft(rule.id)
        assertEquals(listOf(DraftError.NoInstitution), errors(empty))

        assertEquals(
            listOf(
                ofRule(RulePlace.Name, RuleProblem.Blank),
                ofRule(RulePlace.PackageName, RuleProblem.InvalidPackage),
                ofRule(RulePlace.Conditions, RuleProblem.Missing),
            ),
            errors(empty.copy(institutionId = Bank.id)),
        )
    }

    @Test
    fun patternErrorsAreReportedAtTheirPlace() {
        val bad = draft.copy(reads = listOf(Bank.read("Pay {boked}")))

        assertEquals(
            listOf(
                DraftError.OfPattern(
                    PatternFault(RulePlace.ReadAt(0, 0), PatternError(PatternProblem.UNKNOWN_PLACEHOLDER, 4)),
                ),
            ),
            errors(bad),
        )
    }

    @Test
    fun unfinishedRowsAreReportedAtTheRowOfTheDraft() {
        val unfinished = draft.copy(
            signs = listOf(
                DraftSign("x", null),
                DraftSign("\u20bd", Bank.rub),
                DraftSign("\u20bd ", Bank.usd),
                DraftSign(" ", Bank.usd),
            ),
            defaults = listOf(DraftDefault(), DraftDefault(SideRole.DESTINATION, Bank.black, Bank.gold)),
            values = Values(),
        )

        assertEquals(
            listOf(
                ofRule(RulePlace.DefaultAt(0), RuleProblem.Missing),
                ofRule(RulePlace.CurrencySignAt(0), RuleProblem.Missing),
                ofRule(RulePlace.CurrencySignAt(2), RuleProblem.Repeated),
                ofRule(RulePlace.CurrencySignAt(3), RuleProblem.Blank),
                ofRule(RulePlace.DefaultAt(1), RuleProblem.DestinationConditionNotPrimary),
            ),
            errors(unfinished),
        )
    }

    @Test
    fun whatThePurposeHasNoUseForIsKeptInTheDraftAndLeftOutOfTheRule() {
        val full = draft.copy(
            sameAmountOnBothSides = true,
            numbers = NumberFormat.DOT_DECIMAL,
            values = Values(type = TransactionType.EXPENSE, account = Bank.black, toAccount = Bank.gold),
            defaults = listOf(DraftDefault(SideRole.DESTINATION, Bank.gold)),
        )

        val expense = (full.toRule() as DraftResult.Ready).rule
        assertNull(expense.values.toAccount)
        assertEquals(false, expense.sameAmountOnBothSides)
        assertEquals(emptyList<Any>(), expense.defaults)

        val exclusion = (full.copy(purpose = Purpose.EXCLUSION).toRule() as DraftResult.Ready).rule
        assertEquals(Values(), exclusion.values)
        assertEquals(emptyList<Any>(), exclusion.reads)
        assertEquals(emptyMap<Any, Any>(), exclusion.currencyTokens)
        assertEquals(NumberFormat.ASK, exclusion.numbers)

        val addition = full.copy(
            purpose = Purpose.ADDITION,
            reads = listOf(Bank.read(Bank.template("{merchant}", onlyBookedIn = Bank.rub))),
            values = full.values.copy(description = " Shop "),
        )
        val added = (addition.toRule() as DraftResult.Ready).rule
        assertEquals(Values(description = "Shop"), added.values)
        assertNull(added.reads.single().options.single().onlyBookedIn)
    }

    @Test
    fun theFoundMerchantIsLeftOutOfAnOperation() {
        fun condition(vararg fields: SourceField) = Condition(fields.toSet(), ConditionTest.PRESENT)
        val switched = draft.copy(
            all = listOf(condition(SourceField.TEXT, SourceField.FOUND_MERCHANT)),
            reads = listOf(Bank.read("Pay {booked}").copy(fields = Bank.BODY + SourceField.FOUND_MERCHANT)),
        )

        val saved = (switched.toRule() as DraftResult.Ready).rule

        assertEquals(setOf(SourceField.TEXT), saved.all.single().fields)
        assertEquals(Bank.BODY, saved.reads.single().fields)
        assertEquals(
            listOf(ofRule(RulePlace.ConditionAt(false, 0), RuleProblem.Missing)),
            errors(switched.copy(all = listOf(condition(SourceField.FOUND_MERCHANT)))),
        )
        val addition = switched.copy(purpose = Purpose.ADDITION, values = Values(), reads = emptyList())
        assertEquals(switched.all, (addition.toRule() as DraftResult.Ready).rule.all)
    }

    @Test
    fun aTestForPresenceLosesTheTextsOfTheTestBefore() {
        val present = Condition(setOf(SourceField.TEXT), ConditionTest.PRESENT, listOf("Pay"))
        val saved = (draft.copy(all = listOf(present)).toRule() as DraftResult.Ready).rule

        assertEquals(emptyList<String>(), saved.all.single().texts)
    }

    @Test
    fun aSpaceAtAnEndOfAConditionTextIsPointedOutAndNoError() {
        val spaced = draft.copy(
            all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("Pay", " MIR\u00a0"))),
            none = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.STARTS_WITH, listOf("No "))),
        )

        assertEquals(
            listOf(
                OuterSpace(RulePlace.ConditionAt(false, 0, 1), atStart = true, atEnd = true),
                OuterSpace(RulePlace.ConditionAt(true, 0, 0), atStart = false, atEnd = true),
            ),
            spaced.hints(),
        )
        assertEquals(spaced.all, (spaced.toRule() as DraftResult.Ready).rule.all)
    }

    @Test
    fun onlyTheOuterSpacesThatCountArePointedOut() {
        fun hints(test: ConditionTest) =
            draft.copy(all = listOf(Condition(setOf(SourceField.TEXT), test, listOf(" Pay ", " Got")))).hints()
        val first = RulePlace.ConditionAt(false, 0, 0)

        assertEquals(emptyList<OuterSpace>(), hints(ConditionTest.EQUALS))
        assertEquals(listOf(OuterSpace(first, atStart = false, atEnd = true)), hints(ConditionTest.STARTS_WITH))
        assertEquals(
            listOf(
                OuterSpace(first, atStart = true, atEnd = true),
                OuterSpace(RulePlace.ConditionAt(false, 0, 1), atStart = true, atEnd = false),
            ),
            hints(ConditionTest.CONTAINS),
        )
    }

    @Test
    fun thePreviewRuleNeedsNoNameAndIsOn() {
        val started = draft.copy(name = "", enabled = false, signs = listOf(DraftSign("x")))

        val preview = started.previewRule()!!

        assertTrue(preview.enabled)
        assertEquals(emptyList<RuleError>(), saveErrors(preview))
        assertNull(RuleDraft(rule.id).previewRule())
    }

    @Test
    fun aNewRuleTakesNumbersAndSignsFromTheOperationOfItsSourceSavedLast() {
        fun source(number: Int, editedAt: Long, numbers: NumberFormat, sign: String): Rule =
            Bank.rule("Pay {booked}", number = number)
                .copy(editedAt = editedAt, numbers = numbers, currencyTokens = mapOf(sign to Bank.rub))

        val older = source(1, 10, NumberFormat.COMMA_DECIMAL, "old")
        val last = source(2, 20, NumberFormat.DOT_DECIMAL, "last")
        val exclusion = source(3, 30, NumberFormat.ASK, "x").copy(purpose = Purpose.EXCLUSION)
        val otherApp = source(4, 40, NumberFormat.ASK, "y").copy(packageName = "com.example.wallet")
        val otherBank = source(5, 50, NumberFormat.ASK, "z").copy(institutionId = Bank.other)
        val rules = listOf(last, older, exclusion, otherApp, otherBank)
        val new = RuleDraft(Bank.ruleId(9), institutionId = Bank.id, packageName = Bank.APP)

        val started = new.startedFrom(rules)

        assertEquals(NumberFormat.DOT_DECIMAL, started.numbers)
        assertEquals(listOf(DraftSign("last", Bank.rub)), started.signs)
        val elsewhere = started.copy(packageName = "com.example.none").startedFrom(rules)
        assertEquals(new, elsewhere.copy(packageName = Bank.APP))
    }
}
