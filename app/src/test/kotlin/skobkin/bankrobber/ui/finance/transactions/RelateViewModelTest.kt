package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome

class RelateViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val repository = FakeTransactionRepository()
    private val shown = transaction()
    private val other = transaction()

    private fun model(choice: RelationChoice) =
        RelateViewModel(FakeFinanceRepository(), repository, shown.id, choice)

    private fun stored(kind: RelationKind) = Relation.of(shown.id, other.id, kind)

    @Test
    fun thePickedEntryIsRelatedInTheChosenDirection() {
        repository.add(shown, other)
        val model = model(RelationChoice.HAS_FEE)

        model.pick(other.id.value)

        assertEquals(setOf(Relation(other.id, shown.id, RelationKind.FEE)), repository.relations[shown.id])
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun anotherRelationOfThePairIsOnlyReplacedOnRequest() {
        repository.add(shown, other)
        repository.relations[shown.id] = setOf(stored(RelationKind.FEE))
        repository.relations[other.id] = setOf(stored(RelationKind.FEE))
        val model = model(RelationChoice.REFUND_OF)

        model.pick(other.id.value)

        assertEquals(stored(RelationKind.FEE), model.clash!!.existing)
        // What was picked is named in the question.
        assertEquals(model.clash!!.wanted.let { if (it.from == model.shown) it.to else it.from }, model.clash!!.other?.id)
        assertNull(model.outcome)
        model.keep()
        assertNull(model.clash)
        assertEquals(setOf(stored(RelationKind.FEE)), repository.relations[shown.id])

        model.pick(other.id.value)
        model.replace()

        assertEquals(setOf(stored(RelationKind.REFUND)), repository.relations[shown.id])
        assertEquals("replace FEE REFUND", repository.calls.last())
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun aRelationThatChangedMeanwhileIsNotReplaced() {
        repository.add(shown, other)
        repository.relations[shown.id] = setOf(stored(RelationKind.FEE))
        val model = model(RelationChoice.REFUND_OF)
        model.pick(other.id.value)
        repository.relations[shown.id] = setOf(stored(RelationKind.REVERSAL))

        model.replace()

        assertEquals(R.string.transaction_relation_changed, model.error)
        assertEquals(setOf(stored(RelationKind.REVERSAL)), repository.relations[shown.id])
        assertNull(model.outcome)
    }

    @Test
    fun anOtherEntryThatIsGoneIsSaidAndTheListStays() {
        repository.add(shown)
        val model = model(RelationChoice.FEE_FOR)

        model.pick(other.id.value)

        assertEquals(R.string.transaction_other_gone, model.error)
        assertNull(model.outcome)
    }

    @Test
    fun theShownEntryThatIsGoneLeavesTheList() {
        repository.add(other)
        val model = model(RelationChoice.FEE_FOR)

        model.pick(other.id.value)

        assertEquals(Outcome.CLOSED, model.outcome)
        assertNull(model.error)
    }

    @Test
    fun theEntryItselfIsNotPicked() {
        repository.add(shown)
        val model = model(RelationChoice.FEE_FOR)

        model.pick(shown.id.value)

        assertEquals(emptyList<String>(), repository.calls)
    }
}
