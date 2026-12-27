package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.MergeBlock
import skobkin.bankrobber.finance.transactions.MergeField
import skobkin.bankrobber.finance.transactions.MergePlan
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.amd
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.drams
import skobkin.bankrobber.finance.transactions.groceries
import skobkin.bankrobber.finance.transactions.money
import skobkin.bankrobber.finance.transactions.moreRubles
import skobkin.bankrobber.finance.transactions.noon
import skobkin.bankrobber.finance.transactions.rub
import skobkin.bankrobber.finance.transactions.rubles
import skobkin.bankrobber.finance.transactions.side
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.StaleTransactionException
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome

class MergeViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val repository = FakeTransactionRepository().also { it.catalog = ::catalog }
    private val events = FakeEventLookups()
    private val saved = SavedStateHandle()

    private val paid = transaction(
        primary = side(rubles, "20000", rub),
        review = Review.NEEDS_REVIEW,
    )
    private val received = transaction(
        TransactionType.INCOME,
        primary = side(moreRubles, "20000", rub),
        review = Review.NEEDS_REVIEW,
    )

    private fun model(survivor: Transaction = paid, absorbed: Transaction = received, state: SavedStateHandle = saved) =
        MergeViewModel(FakeFinanceRepository(catalog()), repository, events, state, survivor.id, absorbed.id)

    private val MergeViewModel.found get() = preview as MergePreview.Found
    private val MergeViewModel.plan get() = found.plan as MergePlan.Preview

    private fun record(transaction: Transaction) = repository.stored.single { it.transaction.id == transaction.id }

    private fun replace(transaction: Transaction) {
        val index = repository.stored.indexOfFirst { it.transaction.id == transaction.id }
        val revision = repository.stored[index].revision + 1
        repository.stored[index] = repository.stored[index].copy(transaction = transaction, revision = revision)
        repository.changed()
    }

    @Test
    fun startedFromTheExpenseItBecomesTheTransfer() {
        repository.add(paid, received)
        val model = model()

        assertEquals(paid.id, model.found.paying.linked.transaction.id)
        model.merge(approve = true)

        assertEquals(Outcome.SAVED, model.outcome)
        val result = repository.stored.single().transaction
        assertEquals(paid.id, result.id)
        assertEquals(TransactionType.TRANSFER, result.type)
        assertEquals(rubles, result.primary.accountId)
        assertEquals(moreRubles, result.destination.accountId)
        assertEquals(Review.APPROVED, result.review)
    }

    @Test
    fun startedFromTheIncomeThePayingSideStaysTheExpense() {
        repository.add(paid, received)
        val model = model(received, paid)

        assertEquals(paid.id, model.found.paying.linked.transaction.id)
        assertEquals(received.id, model.found.receiving.linked.transaction.id)
        model.merge(approve = false)

        val result = repository.stored.single().transaction
        assertEquals(received.id, result.id)
        assertEquals(rubles, result.primary.accountId)
        assertEquals(moreRubles, result.destination.accountId)
        assertEquals(Review.NEEDS_REVIEW, result.review)
    }

    private fun conflicting(): Pair<Transaction, Transaction> {
        val from = paid.copy(
            settlement = Settlement.SETTLED,
            original = money("7", amd),
            merchant = "Sent",
            description = "Out",
        )
        val to = received.copy(
            occurrence = Occurrence(noon.at + 60_000, noon.offsetSeconds, noon.zone),
            settlement = Settlement.PENDING,
            original = money("8", amd),
            merchant = "Got",
            description = "In",
        )
        return from to to
    }

    @Test
    fun everyConflictNeedsAChoiceAndPickFirstIsThePayingSide() {
        val (from, to) = conflicting()
        repository.add(from, to)
        // Started from the receiving side, so that the paying one is not the survivor.
        val model = model(to, from)
        assertEquals(MergeField.entries, model.plan.conflicts)
        assertTrue(model.picks.isEmpty())

        for (field in MergeField.entries) {
            assertFalse(model.answered)
            model.merge(approve = false)
            model.pick(field, Pick.FIRST)
        }
        assertTrue(repository.merges.isEmpty())
        assertTrue(model.answered)
        model.merge(approve = false)

        val result = repository.stored.single().transaction
        assertEquals(to.id, result.id)
        assertEquals(from.occurrence, result.occurrence)
        assertEquals(Settlement.SETTLED, result.settlement)
        assertEquals(money("7", amd), result.original)
        assertEquals("Sent", result.merchant)
        assertEquals("Out", result.description)
    }

    @Test
    fun theSecondValueOfAConflictCanBeTaken() {
        val (from, to) = conflicting()
        repository.add(from, to)
        val model = model(from, to)

        MergeField.entries.forEach { model.pick(it, Pick.SECOND) }
        model.merge(approve = false)

        val result = repository.stored.single().transaction
        assertEquals(to.occurrence, result.occurrence)
        assertEquals(Settlement.PENDING, result.settlement)
        assertEquals(money("8", amd), result.original)
        assertEquals("Got", result.merchant)
        assertEquals("In", result.description)
    }

    @Test
    fun classificationsNeedTheirOwnConfirmation() {
        val classified = paid.copy(category = groceries)
        repository.add(classified, received)
        val model = model()

        assertTrue(model.plan.classifications)
        assertFalse(model.answered)
        model.merge(approve = false)
        assertTrue(repository.merges.isEmpty())

        model.confirmDrop()
        model.merge(approve = false)
        assertNull(repository.stored.single().transaction.category)
    }

    @Test
    fun differentAmountsInOneCurrencyCanOnlyGoToReview() {
        val less = received.copy(primary = side(moreRubles, "19990", rub))
        repository.add(paid, less)
        val model = model(absorbed = less)

        assertEquals(listOf(Issue.UnequalAmounts), model.gaps(catalog()))
        model.merge(approve = true)
        assertTrue(repository.merges.isEmpty())

        model.merge(approve = false)
        assertEquals(Review.NEEDS_REVIEW, repository.stored.single().transaction.review)
    }

    @Test
    fun amountsInTwoCurrenciesStayAsTheyAre() {
        val foreignSide = received.copy(primary = side(drams, "95000", amd))
        repository.add(paid, foreignSide)
        val model = model(absorbed = foreignSide)

        assertEquals(emptyList<Issue>(), model.gaps(catalog()))
        model.merge(approve = true)

        val result = repository.stored.single().transaction
        assertEquals(money("20000", rub), result.primary.money)
        assertEquals(money("95000", amd), result.destination.money)
        assertTrue(result.original.isEmpty)
    }

    @Test
    fun aBlockedMergeSaysEveryReason() {
        val same = received.copy(primary = side(rubles, "20000", rub), review = Review.IGNORED)
        repository.add(paid, same)
        val model = model(absorbed = same)

        assertEquals(
            listOf(MergeBlock.IGNORED, MergeBlock.SAME_ACCOUNT),
            (model.found.plan as MergePlan.Blocked).reasons,
        )
        assertFalse(model.answered)
        assertNull(model.gaps(catalog()))
        model.merge(approve = false)
        assertTrue(repository.merges.isEmpty())
    }

    /** The expense is named From, whichever of the two the merge was started from. */
    private fun blockedSides(out: Transaction, into: Transaction, vararg reasons: MergeBlock) {
        for ((started, chosen) in listOf(out to into, into to out)) {
            val model = model(started, chosen, SavedStateHandle())
            assertEquals(reasons.toList(), (model.found.plan as MergePlan.Blocked).reasons)
            assertEquals(out.id, model.found.paying.linked.transaction.id)
            assertEquals(into.id, model.found.receiving.linked.transaction.id)
        }
    }

    @Test
    fun blockedForAnIgnoredEntryTheExpenseIsStillTheFirstSide() {
        val ignored = received.copy(review = Review.IGNORED)
        repository.add(paid, ignored)

        blockedSides(paid, ignored, MergeBlock.IGNORED)
    }

    @Test
    fun blockedForOneAccountTheExpenseIsStillTheFirstSide() {
        val same = received.copy(primary = side(rubles, "20000", rub))
        repository.add(paid, same)

        blockedSides(paid, same, MergeBlock.SAME_ACCOUNT)
    }

    @Test
    fun blockedForARelationBetweenThemTheExpenseIsStillTheFirstSide() {
        repository.add(paid, received)
        val relation = Relation.of(paid.id, received.id, RelationKind.RELATED)
        repository.relations[paid.id] = setOf(relation)
        repository.relations[received.id] = setOf(relation)

        blockedSides(paid, received, MergeBlock.RELATED_TO_EACH_OTHER)
    }

    @Test
    fun blockedForContradictingRelationsTheExpenseIsStillTheFirstSide() {
        val third = transaction()
        repository.add(paid, received, third)
        repository.relations[paid.id] = setOf(Relation(paid.id, third.id, RelationKind.FEE))
        repository.relations[received.id] = setOf(Relation(received.id, third.id, RelationKind.REFUND))

        blockedSides(paid, received, MergeBlock.CONTRADICTING_RELATIONS)
    }

    @Test
    fun blockedForLongNotesTheExpenseIsStillTheFirstSide() {
        val out = paid.copy(notes = "a".repeat(TransactionLimits.NOTES))
        val into = received.copy(notes = "b")
        repository.add(out, into)

        blockedSides(out, into, MergeBlock.NOTES_TOO_LONG)
    }

    @Test
    fun withoutOneExpenseAndOneIncomeTheStartedOneIsTheFirstSide() {
        val other = received.copy(primary = side(moreRubles, "1", rub))
        repository.add(received, other)

        val model = model(received, other)

        assertEquals(received.id, model.found.paying.linked.transaction.id)
    }

    @Test
    fun itIsNotLeftWhileTheMergeRuns() {
        repository.add(paid, received)
        val model = model()
        repository.gate = CompletableDeferred()

        model.merge(approve = false)
        model.close()

        assertNull(model.outcome)
        repository.gate?.complete(Unit)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun aDamagedStartedEntryIsNotReportedAsNothingMerged() {
        repository.add(paid)
        repository.unreadable += paid.id

        val model = model()

        assertEquals(MergePreview.Unreadable(started = true), model.preview)
    }

    @Test
    fun answersThatCannotBeDecodedAreForgotten() {
        repository.add(paid, received)

        val model = model(state = SavedStateHandle(mapOf(KEY to "{\"other\":1}")))

        assertTrue(model.picks.isEmpty())
        assertNull(model.error)
        model.merge(approve = false)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun aRelationBetweenTheTwoBlocks() {
        repository.add(paid, received)
        val relation = Relation.of(paid.id, received.id, RelationKind.RELATED)
        repository.relations[paid.id] = setOf(relation)
        repository.relations[received.id] = setOf(relation)

        val model = model()

        assertEquals(listOf(MergeBlock.RELATED_TO_EACH_OTHER), (model.found.plan as MergePlan.Blocked).reasons)
        assertEquals(1, model.found.survivor.relations.size)
    }

    /** Each of them on its own, on either side, between the preview and the confirmation. */
    private fun refusedAfter(change: () -> Unit) {
        val (from, to) = conflicting()
        repository.add(from, to)
        val model = model(from, to)
        MergeField.entries.forEach { model.pick(it, Pick.FIRST) }
        // Not signalled: the store finds it out when asked to merge.
        change()

        model.merge(approve = false)

        assertEquals(R.string.merge_changed, model.error)
        assertTrue(model.picks.isEmpty())
        assertFalse(model.answered)
        assertEquals(2, repository.stored.size)
        assertNull(model.outcome)
        assertEquals(1, repository.merges.size)
    }

    @Test
    fun aMergeOfAnEditedEntryIsRefusedAndAskedAnew() = refusedAfter {
        val index = 1
        repository.stored[index] = repository.stored[index].copy(revision = 2)
    }

    @Test
    fun aMergeWithNewEvidenceIsRefusedAndAskedAnew() = refusedAfter {
        repository.events[repository.stored[0].transaction.id] = setOf("new")
    }

    @Test
    fun aMergeWithANewRelationIsRefusedAndAskedAnew() = refusedAfter {
        val id = repository.stored[1].transaction.id
        repository.relations[id] = setOf(Relation(id, TransactionId.random(), RelationKind.FEE))
    }

    @Test
    fun aRelationThatCannotBeReadBlocksThePreview() {
        repository.add(paid, received)
        for (damaged in listOf(paid, received)) {
            repository.unreadableRelations.clear()
            repository.unreadableRelations[damaged.id] = 1

            val model = model(state = SavedStateHandle())

            assertEquals(listOf(MergeBlock.UNREADABLE_RELATIONS), (model.found.plan as MergePlan.Blocked).reasons)
            model.merge(approve = false)
        }
        assertTrue(repository.merges.isEmpty())
    }

    @Test
    fun damageFoundAtTheMergeIsSaidAndShownAsABlockedPreview() {
        val (from, to) = conflicting()
        repository.add(from, to)
        val model = model(from, to)
        MergeField.entries.forEach { model.pick(it, Pick.FIRST) }
        // Not signalled: the store finds it out when asked to merge.
        repository.unreadableRelations[to.id] = 1

        model.merge(approve = false)

        assertEquals(R.string.merge_relation_unreadable, model.error)
        assertEquals(listOf(MergeBlock.UNREADABLE_RELATIONS), (model.found.plan as MergePlan.Blocked).reasons)
        assertTrue(model.picks.isEmpty())
        assertNull(model.outcome)
        assertEquals(2, repository.stored.size)
    }

    @Test
    fun aStaleRevisionIsAnsweredLikeAStaleMerge() {
        repository.add(paid, received)
        val model = model()
        repository.mergeFailure = StaleTransactionException()

        model.merge(approve = false)

        assertEquals(R.string.merge_changed, model.error)
        assertNull(model.outcome)
    }

    @Test
    fun aChangeSeenWhileTheScreenIsOpenDropsTheChoices() {
        val (from, to) = conflicting()
        repository.add(from, to)
        val model = model(from, to)
        model.pick(MergeField.MERCHANT, Pick.FIRST)

        replace(to.copy(merchant = "Other"))

        assertEquals(R.string.merge_changed, model.error)
        assertTrue(model.picks.isEmpty())
        assertEquals("Other", model.plan.receiving.transaction.merchant)
    }

    @Test
    fun aChangeElsewhereKeepsTheChoices() {
        val (from, to) = conflicting()
        repository.add(from, to)
        val model = model(from, to)
        model.pick(MergeField.MERCHANT, Pick.FIRST)

        repository.add(transaction())

        assertNull(model.error)
        assertEquals(mapOf(MergeField.MERCHANT to Pick.FIRST), model.picks)
    }

    @Test
    fun theChosenEntryBeingGoneIsSaid() {
        repository.add(paid, received)
        val model = model()
        repository.stored.removeAll { it.transaction.id == received.id }

        model.merge(approve = false)

        assertEquals(MergePreview.Gone(started = false), model.preview)
        assertNull(model.outcome)
        model.close()
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun theEntryItWasStartedFromBeingGoneIsSaid() {
        repository.add(paid, received)
        val model = model()

        repository.stored.removeAll { it.transaction.id == paid.id }
        repository.changed()

        assertEquals(MergePreview.Gone(started = true), model.preview)
    }

    @Test
    fun aDoubleTapMergesOnce() {
        repository.add(paid, received)
        val model = model()
        repository.gate = CompletableDeferred()

        model.merge(approve = false)
        model.merge(approve = false)
        model.merge(approve = true)
        repository.gate?.complete(Unit)

        assertEquals(1, repository.merges.size)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun choicesSurviveARestartWhileNothingChanged() {
        val (from, to) = conflicting()
        val classified = from.copy(category = groceries)
        repository.add(classified, to)
        model(classified, to).apply {
            pick(MergeField.MERCHANT, Pick.SECOND)
            confirmDrop()
        }

        val restored = model(classified, to, SavedStateHandle(mapOf(KEY to saved.get<String>(KEY))))

        assertEquals(mapOf(MergeField.MERCHANT to Pick.SECOND), restored.picks)
        assertTrue(restored.dropConfirmed)
        assertNull(restored.error)
    }

    @Test
    fun choicesDoNotSurviveARestartAfterAChange() {
        val (from, to) = conflicting()
        repository.add(from, to)
        model(from, to).pick(MergeField.MERCHANT, Pick.SECOND)
        val state = SavedStateHandle(mapOf(KEY to saved.get<String>(KEY)))
        replace(to.copy(notes = "Added"))

        val restored = model(from, to, state)

        assertTrue(restored.picks.isEmpty())
        assertEquals(R.string.merge_changed, restored.error)
    }

    @Test
    fun aMergeThatHappenedBeforeTheProcessDiedIsFoundByReading() {
        repository.add(paid, received)
        model().merge(approve = false)

        val restored = model(state = SavedStateHandle(mapOf(KEY to saved.get<String>(KEY))))

        assertEquals(Outcome.SAVED, restored.outcome)
        assertEquals(1, repository.merges.size)
    }

    @Test
    fun aCommitThatCouldNotBeVerifiedIsFoundByReading() {
        repository.add(paid, received)
        val model = model()
        repository.failureAfterSave = IllegalStateException()

        model.merge(approve = false)

        assertEquals(Outcome.SAVED, model.outcome)
        assertNull(model.error)
        assertEquals(1, repository.merges.size)
    }

    @Test
    fun aFailedMergeSaysSoAndKeepsTheChoices() {
        val (from, to) = conflicting()
        repository.add(from, to)
        val model = model(from, to)
        MergeField.entries.forEach { model.pick(it, Pick.FIRST) }
        repository.mergeFailure = IllegalStateException()

        model.merge(approve = false)

        assertEquals(R.string.merge_failed, model.error)
        assertEquals(5, model.picks.size)
        assertNull(model.outcome)
    }

    private companion object {
        const val KEY = "mergeAnswers"
    }
}
