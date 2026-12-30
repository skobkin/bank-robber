package skobkin.bankrobber.ui.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.UnreadableRule

class RuleUseTest {
    private val transfer = Bank.rule(
        "Move {booked}",
        number = 1,
        values = Values(type = TransactionType.TRANSFER, toAccount = Bank.gold, card = Bank.mir),
    ).copy(defaults = listOf(Bank.default(Bank.black, onlyIfDestination = Bank.dram)))
    private val purchase = Bank.rule("Pay {booked}", number = 2)
        .copy(assumedCurrency = Bank.usd, reads = listOf(Bank.read(Bank.template("Pay {booked}", Bank.amd))))
    private val state = RulesState.Ready(listOf(transfer, purchase).map { StoredRule(it, 1) })

    private fun count(entry: RuleTargetEntry) = ruleUse(state, Bank.catalog, entry)!!.count

    @Test
    fun everyRuleThatNamesAnEntryIsCountedOnce() {
        assertEquals(2, count(RuleTargetEntry.OfAccount(Bank.black)))
        assertEquals(1, count(RuleTargetEntry.OfAccount(Bank.gold)))
        assertEquals(1, count(RuleTargetEntry.OfAccount(Bank.dram)))
        assertEquals(0, count(RuleTargetEntry.OfAccount(Bank.blackCard)))
        assertEquals(1, count(RuleTargetEntry.OfCard(Bank.mir)))
        assertEquals(2, count(RuleTargetEntry.OfCurrency(Bank.rub)))
        assertEquals(1, count(RuleTargetEntry.OfCurrency(Bank.usd)))
        assertEquals(1, count(RuleTargetEntry.OfCurrency(Bank.amd)))
        assertEquals(2, count(RuleTargetEntry.OfInstitution(Bank.id)))
    }

    @Test
    fun unreadableRulesAreSaidNotToBeCountedExceptForTheirOwnInstitution() {
        val damaged = state.copy(unreadable = listOf(UnreadableRule(9, Bank.id)))

        assertEquals(RuleUse(2, uncounted = true), ruleUse(damaged, Bank.catalog, RuleTargetEntry.OfAccount(Bank.black)))
        // Its own are counted apart: they stop every app once the institution is gone.
        assertEquals(
            RuleUse(2, uncounted = false, unreadableOfIt = 1),
            ruleUse(damaged, Bank.catalog, RuleTargetEntry.OfInstitution(Bank.id)),
        )
        assertEquals(RuleUse(0, uncounted = false), ruleUse(damaged, Bank.catalog, RuleTargetEntry.OfInstitution(Bank.other)))
        // Of an institution that is not known, or not there any more.
        for (id in listOf(null, InstitutionId.random())) {
            val unknown = state.copy(unreadable = listOf(UnreadableRule(9, id)))
            val use = ruleUse(unknown, Bank.catalog, RuleTargetEntry.OfInstitution(Bank.other))
            assertEquals(RuleUse(0, uncounted = true), use)
        }
    }

    @Test
    fun withoutTheRulesNothingIsSaidToBeUnused() {
        val entry = RuleTargetEntry.OfCard(Bank.mir)

        assertNull(ruleUse(RulesState.Loading, Bank.catalog, entry))
        assertNull(ruleUse(RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE), Bank.catalog, entry))
    }
}
