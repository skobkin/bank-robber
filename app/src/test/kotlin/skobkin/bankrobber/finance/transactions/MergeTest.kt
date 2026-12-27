package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.CardDetails

class MergeTest {
    private fun id(n: Int) = TransactionId("50000000-0000-0000-0000-00000000000$n")

    private val expense = transaction(primary = side(drams, "20000", amd), id = id(1))
    private val income = transaction(TransactionType.INCOME, side(rubles, "2103.10", rub, card), id = id(2))

    private fun linked(
        transaction: Transaction,
        events: Set<String> = emptySet(),
        relations: Set<Relation> = emptySet(),
    ) = Linked(transaction, events, relations)

    private fun preview(survivor: Transaction, absorbed: Transaction) =
        planMerge(linked(survivor), linked(absorbed)) as MergePlan.Preview

    private fun merge(survivor: Linked, absorbed: Linked, picks: Map<MergeField, Pick> = emptyMap()) =
        merged(survivor, absorbed, MergeChoices(picks, dropClassifications = false), now = 9_000)

    private fun blocked(survivor: Linked, absorbed: Linked) = (planMerge(survivor, absorbed) as MergePlan.Blocked).reasons

    @Test
    fun theDirectionComesFromTheTypeFromEitherStart() {
        for ((survivor, absorbed) in listOf(expense to income, income to expense)) {
            val plan = preview(survivor, absorbed)
            assertEquals(expense, plan.paying.transaction)
            assertEquals(income, plan.receiving.transaction)

            val result = merge(linked(survivor), linked(absorbed)).transaction
            assertEquals(survivor.id, result.id)
            assertEquals(TransactionType.TRANSFER, result.type)
            assertEquals(expense.primary, result.primary)
            assertEquals(income.primary, result.destination)
            assertEquals(setOf(absorbed.id), result.mergedFrom)
            assertEquals(Review.NEEDS_REVIEW, result.review)
            assertEquals(9_000, result.editedAt)
            assertEquals(survivor.createdAt, result.createdAt)
        }
    }

    @Test
    fun amountsOfBothCurrenciesStayAsTheyAre() {
        val result = merge(linked(expense), linked(income)).transaction
        assertEquals(money("20000", amd), result.primary.money)
        assertEquals(money("2103.10", rub), result.destination.money)
        assertEquals(emptyList<Issue>(), issues(result, catalog()))
    }

    @Test
    fun valuesKnownOnOneSideAreNoConflict() {
        val paying = expense.copy(occurrence = null, merchant = "ATM", notes = "out")
        val receiving = income.copy(description = "cash", original = money("5", kzt), settlement = paying.settlement)
        assertEquals(emptyList<MergeField>(), preview(paying, receiving).conflicts)
        val result = merge(linked(receiving), linked(paying)).transaction
        assertEquals(noon, result.occurrence)
        assertEquals("ATM", result.merchant)
        assertEquals("cash", result.description)
        assertEquals("out", result.notes)
        assertEquals(money("5", kzt), result.original)
    }

    @Test
    fun differingValuesAreChosen() {
        val paying = expense.copy(
            settlement = Settlement.SETTLED, original = money("1", kzt), merchant = "a", description = "a",
        )
        val receiving = income.copy(
            occurrence = noon.copy(at = noon.at + 86_400_000), settlement = Settlement.UNKNOWN,
            original = money("2", kzt), merchant = "b", description = "b",
        )
        for ((survivor, absorbed) in listOf(paying to receiving, receiving to paying)) {
            assertEquals(MergeField.entries.toList(), preview(survivor, absorbed).conflicts)
            for (pick in Pick.entries) {
                val expected = if (pick == Pick.FIRST) paying else receiving
                val result = merge(linked(survivor), linked(absorbed), MergeField.entries.associateWith { pick })
                    .transaction
                assertEquals(expected.occurrence, result.occurrence)
                assertEquals(expected.settlement, result.settlement)
                assertEquals(expected.original, result.original)
                assertEquals(expected.merchant, result.merchant)
                assertEquals(expected.description, result.description)
            }
            assertEquals(
                TransactionViolation.MergeChoiceMissing,
                refusal { merge(linked(survivor), linked(absorbed), mapOf(MergeField.MERCHANT to Pick.FIRST)) },
            )
        }
    }

    @Test
    fun notesAreJoinedWithThePayingSideFirst() {
        val paying = expense.copy(notes = "out")
        val receiving = income.copy(notes = "in")
        assertEquals("out\n\nin", merge(linked(receiving), linked(paying)).transaction.notes)
        assertEquals("out", merge(linked(receiving.copy(notes = "out")), linked(paying)).transaction.notes)
        assertEquals(
            listOf(MergeBlock.NOTES_TOO_LONG),
            blocked(
                linked(paying.copy(notes = "a".repeat(9_999))),
                linked(receiving),
            ),
        )
    }

    @Test
    fun droppingClassificationsNeedsConsent() {
        val paying = expense.copy(category = groceries, labels = listOf(travel))
        assertTrue(preview(paying, income).classifications)
        assertTrue(preview(expense, income.copy(category = rewards)).classifications)
        assertTrue(!preview(expense, income).classifications)
        assertEquals(
            TransactionViolation.MergeChoiceMissing,
            refusal { merge(linked(paying), linked(income)) },
        )
        val result = merged(linked(paying), linked(income), MergeChoices(emptyMap(), dropClassifications = true), 1)
        assertEquals(null, result.transaction.category)
        assertEquals(emptyList<LookupRef>(), result.transaction.labels)
    }

    @Test
    fun wrongTypesIgnoredOnesAndOneAccountAreBlocked() {
        for (other in listOf(
            expense.copy(id = id(3)),
            income.copy(type = null),
            income.copy(type = TransactionType.TRANSFER),
        )) {
            assertEquals(listOf(MergeBlock.WRONG_TYPES), blocked(linked(expense), linked(other)))
        }
        assertEquals(listOf(MergeBlock.SAME_TRANSACTION), blocked(linked(expense), linked(income.copy(id = expense.id))))
        assertEquals(
            listOf(MergeBlock.IGNORED),
            blocked(linked(expense), linked(income.copy(review = Review.IGNORED))),
        )
        assertEquals(
            listOf(MergeBlock.SAME_ACCOUNT),
            blocked(linked(expense), linked(income.copy(primary = side(drams, "1", amd)))),
        )
        assertEquals(
            TransactionViolation.MergeBlocked(listOf(MergeBlock.IGNORED)),
            refusal { merge(linked(expense.copy(review = Review.IGNORED)), linked(income)) },
        )
    }

    @Test
    fun evidenceAndRelationsAreUnited() {
        val fee = id(3)
        val other = id(4)
        val result = merge(
            linked(
                expense, setOf("one", "both"),
                setOf(Relation(fee, expense.id, RelationKind.FEE), Relation.of(expense.id, other, RelationKind.RELATED)),
            ),
            linked(income, setOf("two", "both"), setOf(Relation(fee, income.id, RelationKind.FEE))),
        )
        assertEquals(setOf("one", "two", "both"), result.events)
        assertEquals(
            setOf(Relation(fee, expense.id, RelationKind.FEE), Relation.of(expense.id, other, RelationKind.RELATED)),
            result.relations,
        )
    }

    @Test
    fun aSymmetricRelationIsPutInOrderAgain() {
        val third = id(1)
        val survivor = expense.copy(id = id(3))
        val absorbed = income.copy(id = id(0))
        val result = merge(
            linked(survivor),
            linked(absorbed, relations = setOf(Relation.of(absorbed.id, third, RelationKind.RELATED))),
        )
        assertEquals(setOf(Relation(third, survivor.id, RelationKind.RELATED)), result.relations)
    }

    @Test
    fun aRelationThatCannotBeReadBlocksOnEitherSide() {
        val damaged = linked(expense).copy(unreadableRelations = 1)
        val received = linked(income).copy(unreadableRelations = 2)

        for ((survivor, absorbed) in listOf(
            damaged to linked(income),
            linked(income) to damaged,
            linked(expense) to received,
            received to linked(expense),
        )) {
            assertEquals(listOf(MergeBlock.UNREADABLE_RELATIONS), blocked(survivor, absorbed))
        }
        assertEquals(
            TransactionViolation.MergeBlocked(listOf(MergeBlock.UNREADABLE_RELATIONS)),
            assertThrows(TransactionRefused::class.java) { merge(damaged, linked(income)) }.violation,
        )
    }

    @Test
    fun relationsThatContradictOrJoinThemBlock() {
        val third = id(3)
        assertEquals(
            listOf(MergeBlock.RELATED_TO_EACH_OTHER),
            blocked(
                linked(expense, relations = setOf(Relation(income.id, expense.id, RelationKind.FEE))),
                linked(income, relations = setOf(Relation(income.id, expense.id, RelationKind.FEE))),
            ),
        )
        for (other in listOf(
            Relation(third, income.id, RelationKind.REFUND),
            Relation(income.id, third, RelationKind.FEE),
        )) {
            assertEquals(
                listOf(MergeBlock.CONTRADICTING_RELATIONS),
                blocked(
                    linked(expense, relations = setOf(Relation(third, expense.id, RelationKind.FEE))),
                    linked(income, relations = setOf(other)),
                ),
            )
        }
    }

    @Test
    fun theWholeHistoryIsKeptWithoutTheSurvivor() {
        val survivor = expense.copy(mergedFrom = setOf(id(3), id(4)))
        val absorbed = income.copy(mergedFrom = setOf(id(4), id(5), expense.id))
        assertEquals(
            setOf(id(2), id(3), id(4), id(5)),
            merge(linked(survivor), linked(absorbed)).transaction.mergedFrom,
        )
    }

    @Test
    fun archivedAccountsAndUnlinkedCardsOfBothSourcesStay() {
        val both = transaction(primary = side(moreRubles, "5", rub, card), id = id(1))
        val changed = catalog()
            .editCard(card, CardDetails("Card", accountIds = emptySet()))
            .setAccountArchived(rubles, true)
            .setAccountArchived(moreRubles, true)
        for ((survivor, absorbed) in listOf(both to income, income to both)) {
            val result = merge(linked(survivor), linked(absorbed)).transaction
            val known = Associations.of(survivor, absorbed)
            assertEquals(emptyList<SelectionProblem>(), checkSelections(result, known, changed))
        }
    }

    @Test
    fun repeatedWithdrawalsStayApart() {
        val first = transaction(primary = side(drams, "20000", amd))
        val second = transaction(primary = side(drams, "20000", amd))
        assertTrue(first.id != second.id)
        assertEquals(
            MergePlan.Blocked(listOf(MergeBlock.WRONG_TYPES)),
            planMerge(linked(first), linked(second)),
        )
    }

    @Test
    fun theTextFormOfALinkedTransactionHidesItsContents() {
        val shown = linked(expense.copy(merchant = "EXAMPLE MKT"), setOf("one")).toString()
        assertTrue(!shown.contains("20000") && !shown.contains("EXAMPLE"))
    }
}
