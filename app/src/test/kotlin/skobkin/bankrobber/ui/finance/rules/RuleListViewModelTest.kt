package skobkin.bankrobber.ui.finance.rules

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.UnreadableRule
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.restored

class RuleListViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(Bank.catalog)
    private val rules = FakeRuleRepository().also { it.catalog = { finance.catalog } }
    private val saved = SavedStateHandle()
    private val rule = Bank.rule("Pay {booked}")

    private fun model(handle: SavedStateHandle = saved) =
        RuleListViewModel(finance, rules, NoLookupSource, handle, null, Dispatchers.Unconfined)

    private val RuleListViewModel.names
        get() = list.value!!.groups.flatMap { group -> group.rules.map { it.stored.rule.name } }

    @Test
    fun theListFollowsTheRulesAndTheCatalog() {
        val model = model()
        assertEquals(emptyList<String>(), model.names)

        rules.add(rule)
        assertEquals(listOf("Rule 1"), model.names)

        finance.replace(Bank.catalog.setInstitutionArchived(Bank.id, true))
        assertEquals(
            listOf(RuleListProblem.ArchivedInstitution),
            model.list.value!!.groups.single().rules.single().problems,
        )
    }

    @Test
    fun aRuleIsSwitchedAtTheRevisionShown() {
        rules.add(rule, revision = 3)
        val model = model()

        model.setEnabled(rules.stored.single(), false)

        assertEquals(listOf("enable false 3"), rules.calls)
        assertTrue(!rules.stored.single().rule.enabled)
    }

    @Test
    fun aSecondTapBeforeTheListShowsTheFirstIsNoFailure() {
        rules.add(rule)
        val model = model()
        val shown = rules.stored.single()

        model.setEnabled(shown, false)
        model.setEnabled(shown, false)

        assertNull(model.error)
        assertEquals(listOf("enable false 1"), rules.calls)
    }

    @Test
    fun aCopyStartsSwitchedOffWithItsOwnIdAndASuffix() {
        rules.add(rule)
        val model = model()

        model.duplicate(rules.stored.single(), "%1\$s (copy)")

        val copy = rules.stored.last().rule
        assertTrue(!copy.enabled)
        assertTrue(copy.id != rule.id)
        assertEquals("Rule 1 (copy)", copy.name)
        assertEquals(rule.copy(id = copy.id, name = copy.name, enabled = false, editedAt = copy.editedAt), copy)
    }

    @Test
    fun aLongNameIsShortenedSoThatTheCopyKeepsItsSuffix() {
        val suffix = " (copy)"
        val room = Limits.NAME - suffix.length
        rules.add(rule.copy(name = "x".repeat(Limits.NAME)))
        rules.add(rule.copy(id = Bank.ruleId(2), name = "y".repeat(room - 1) + "\uD83D\uDE00"))
        val model = model()

        for (stored in rules.stored.toList()) model.duplicate(stored, "%1\$s$suffix")

        assertEquals(
            listOf("x".repeat(room) + suffix, "y".repeat(room - 1) + suffix),
            rules.stored.drop(2).map { it.rule.name },
        )
    }

    @Test
    fun aSecondTapWhileAChangeRunsIsIgnored() {
        rules.add(rule)
        val model = model()
        val stored = rules.stored.single()
        rules.gate = CompletableDeferred()

        model.duplicate(stored, "%1\$s (copy)")
        model.duplicate(stored, "%1\$s (copy)")
        model.setEnabled(stored, false)
        rules.gate!!.complete(Unit)

        assertEquals(listOf("save null"), rules.calls)
    }

    @Test
    fun unreadableCatalogRecordsDoNotStopChangesToRules() {
        finance.stored = FinanceState.Ready(Bank.catalog, unreadable = 1)
        rules.add(rule)
        rules.add(rule.copy(id = Bank.ruleId(2), institutionId = InstitutionId.random()))
        val model = model()
        val ready = model.state.value as FinanceState.Ready

        assertTrue(model.canChangeRules)
        // A copy is saved, which needs the institution.
        assertTrue(model.canDuplicate(ready.catalog, rule))
        assertTrue(!model.canDuplicate(ready.catalog, rules.stored.last().rule))
    }

    @Test
    fun aRuleIsDeletedOnlyAfterTheConfirmationWhichSurvivesRecreation() {
        rules.add(rule)
        model().askDelete(rule.id)
        assertEquals(1, rules.stored.size)

        val restored = model(saved.restored())
        assertEquals(rule.id, restored.deleteAsked)
        restored.delete()

        assertEquals(emptyList<Any>(), rules.stored)
        assertNull(restored.deleteAsked)
    }

    @Test
    fun anUnreadableRuleIsDeletedByItsRow() {
        rules.unreadable[UnreadableRule(7, Bank.id)] = rule.id
        rules.publish()
        val model = model()

        model.askDeleteRow(7)
        model.deleteUnreadable()

        assertEquals(listOf("delete row 7"), rules.calls)
        assertEquals(emptyList<Any>(), model.list.value!!.unreadable)
    }

    @Test
    fun aFailedChangeSaysWhatHappenedAndNoMore() {
        rules.add(rule)
        val model = model()
        val stored = rules.stored.single()

        rules.failure = NotWritableException(IllegalStateException())
        model.setEnabled(stored, false)
        assertEquals(R.string.finance_failed_not_writable, model.error)

        rules.failure = IllegalStateException("Paid 100 at Example Shop")
        model.duplicate(stored, "Copy %1\$s")
        assertEquals(R.string.rules_failed_duplicate, model.error)

        rules.failure = null
        model.setEnabled(stored.copy(revision = 9), false)
        assertEquals(R.string.rules_failed_changed, model.error)
    }

    @Test
    fun aCopyBeyondTheLimitOfAnAppIsRefused() {
        rules.add(*(1..100).map { Bank.rule("Pay {booked}", number = it) }.toTypedArray())
        val model = model()

        model.duplicate(rules.stored.first(), "Copy %1\$s")

        assertEquals(R.string.rules_failed_limit, model.error)
        assertEquals(100, rules.stored.size)
    }

    @Test
    fun withoutStorageThereIsNoList() {
        finance.stored = FinanceState.Loading

        assertNull(model().list.value)
    }
}
