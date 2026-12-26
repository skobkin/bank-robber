package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.CardId

class RebaseTest {
    private val base = transaction(primary = side(tenge, "10", kzt), review = Review.NEEDS_REVIEW)
        .copy(labels = listOf(travel))

    private fun merged(mine: Transaction, theirs: Transaction): Transaction {
        val rebase = rebase(base, mine, theirs)
        assertEquals(emptyList<RebaseField>(), rebase.conflicts)
        return rebase.result(emptyMap())!!
    }

    /** Checks that [mine] and [theirs] conflict in [field] only and that each choice wins. */
    private fun conflict(field: RebaseField, mine: Transaction, theirs: Transaction, from: Transaction = base) {
        val rebase = rebase(from, mine, theirs)
        assertEquals(listOf(field), rebase.conflicts)
        assertNull(rebase.result(emptyMap()))
        assertEquals(mine, rebase.result(mapOf(field to Pick.FIRST))!!.copy(review = mine.review))
        assertEquals(theirs, rebase.result(mapOf(field to Pick.SECOND)))
    }

    @Test
    fun differentFieldsAreBothKept() {
        val mine = base.copy(description = "mine", primary = side(tenge, "11", kzt))
        val theirs = base.copy(notes = "theirs", settlement = Settlement.SETTLED, editedAt = 3_000)
        assertEquals(
            theirs.copy(description = "mine", primary = side(tenge, "11", kzt)),
            merged(mine, theirs),
        )
    }

    @Test
    fun theSameChangeOnBothSidesIsNoConflict() {
        val changed = base.copy(merchant = "Shop", primary = side(drams, "5", amd), occurrence = null)
        assertEquals(changed, merged(changed, changed))
    }

    @Test
    fun differentValuesOfOneFieldAreAConflictForEveryField() {
        val later = noon.copy(at = noon.at + 1)
        val changes = mapOf<RebaseField, Transaction.(Int) -> Transaction>(
            RebaseField.OCCURRENCE to { n -> copy(occurrence = later.copy(at = later.at + n)) },
            RebaseField.SETTLEMENT to { n -> copy(settlement = Settlement.entries[n]) },
            RebaseField.PRIMARY_CARD to { n -> copy(primary = primary.copy(cardId = listOf(card, anotherCard)[n - 1])) },
            RebaseField.PRIMARY_AMOUNT to { n -> copy(primary = side(tenge, "1$n", kzt)) },
            RebaseField.ORIGINAL to { n -> copy(original = money("$n", amd)) },
            RebaseField.MERCHANT to { n -> copy(merchant = "m$n") },
            RebaseField.DESCRIPTION to { n -> copy(description = "d$n") },
            RebaseField.NOTES to { n -> copy(notes = "n$n") },
            RebaseField.PAYEE to { n -> copy(payee = market.copy(externalId = "p$n")) },
            RebaseField.CATEGORY to { n -> copy(category = groceries.copy(externalId = "c$n")) },
            RebaseField.BUDGET_TAG to { n -> copy(budgetTag = daily.copy(externalId = "b$n")) },
        )
        for ((field, change) in changes) {
            conflict(field, base.change(1), base.change(2))
        }
    }

    @Test
    fun aDifferentAccountOfTheSameCurrencyIsAConflict() {
        val from = transaction(primary = side(null, "10", rub))
        conflict(
            RebaseField.PRIMARY_ACCOUNT,
            from.copy(primary = side(rubles, "10", rub)),
            from.copy(primary = side(moreRubles, "10", rub)),
            from,
        )
    }

    @Test
    fun theDestinationIsComparedByItsFieldsToo() {
        val from = transaction(TransactionType.TRANSFER, side(drams, "1", amd), side(rubles, "10", rub))
        conflict(
            RebaseField.DESTINATION_AMOUNT,
            from.copy(destination = side(rubles, "11", rub)),
            from.copy(destination = side(rubles, "12", rub)),
            from,
        )
        conflict(
            RebaseField.DESTINATION_ACCOUNT,
            from.copy(destination = side(moreRubles, "10", rub)),
            from.copy(destination = side(null, "10", rub)),
            from,
        )
        conflict(
            RebaseField.DESTINATION_CARD,
            from.copy(destination = side(rubles, "10", rub, card)),
            from.copy(destination = side(rubles, "10", rub, anotherCard)),
            from.copy(destination = side(rubles, "10", rub, oldCard)),
        )
    }

    @Test
    fun aStraySpaceInATextIsNoChange() {
        val from = base.copy(merchant = "Shop")
        val rebase = rebase(from, from.copy(merchant = "Shop "), from.copy(merchant = "Market"))
        assertEquals(emptyList<RebaseField>(), rebase.conflicts)
        assertEquals("Market", rebase.result(emptyMap())!!.merchant)
    }

    @Test
    fun everyConflictNeedsAChoice() {
        val rebase = rebase(base, base.copy(merchant = "a", notes = "a"), base.copy(merchant = "b", notes = "b"))
        assertEquals(listOf(RebaseField.MERCHANT, RebaseField.NOTES), rebase.conflicts)
        assertNull(rebase.result(mapOf(RebaseField.MERCHANT to Pick.FIRST)))
        val result = rebase.result(mapOf(RebaseField.MERCHANT to Pick.FIRST, RebaseField.NOTES to Pick.SECOND))!!
        assertEquals("a" to "b", result.merchant to result.notes)
    }

    @Test
    fun labelsMergeAsAdditionsAndRemovals() {
        val from = base.copy(labels = listOf(travel, foreign))
        val extra = ref(LookupKind.LABEL, "l04", "Mine")
        val other = ref(LookupKind.LABEL, "l05", "Theirs")
        val rebase = rebase(
            from,
            from.copy(labels = listOf(foreign, extra, other.copy(name = "Theirs"))),
            from.copy(labels = listOf(travel, other)),
        )
        assertEquals(emptyList<RebaseField>(), rebase.conflicts)
        assertEquals(listOf(other, extra), rebase.result(emptyMap())!!.labels)
    }

    @Test
    fun aRenamedItemIsTheSameOne() {
        val from = base.copy(payee = market)
        val rebase = rebase(
            from,
            from.copy(payee = market.copy(name = "Example Foods")),
            from.copy(payee = market.copy(externalId = "p02")),
        )
        assertEquals("p02", rebase.result(emptyMap())!!.payee!!.externalId)
    }

    @Test
    fun aTypeChangeOnOneSideTakesItsSidesAndClassificationsAlong() {
        val mine = base.copy(type = TransactionType.TRANSFER, destination = side(drams, "1", amd), labels = emptyList())
        val theirs = base.copy(description = "theirs")
        assertEquals(mine.copy(description = "theirs"), merged(mine, theirs))
        assertEquals(theirs.copy(type = TransactionType.TRANSFER, destination = mine.destination, labels = emptyList()),
            merged(theirs, mine))
    }

    @Test
    fun aTypeChangeAgainstAnyOtherSideChangeIsOneChoice() {
        val mine = base.copy(type = TransactionType.TRANSFER, destination = side(drams, "1", amd), labels = emptyList())
        for (theirs in listOf(
            base.copy(primary = side(tenge, "11", kzt)),
            base.copy(payee = market),
            base.copy(labels = listOf(travel, foreign)),
            base.copy(type = TransactionType.INCOME),
        )) {
            conflict(RebaseField.OPERATION, mine, theirs)
        }
    }

    @Test
    fun anAmountThatWouldLandOnAnAccountOfAnotherCurrencyIsOneChoice() {
        // Mine moved the entry to another account, theirs corrected the amount in the old currency.
        val mine = base.copy(primary = side(drams, null, amd), original = money("10", kzt))
        val theirs = base.copy(primary = side(tenge, "11", kzt))
        val rebase = rebase(base, mine, theirs)
        assertEquals(listOf(RebaseField.OPERATION), rebase.conflicts)
        val first = rebase.result(mapOf(RebaseField.OPERATION to Pick.FIRST))!!
        assertEquals(mine.primary, first.primary)
        assertEquals(mine.original, first.original)
        assertEquals(theirs.primary, rebase.result(mapOf(RebaseField.OPERATION to Pick.SECOND))!!.primary)
        assertEquals(theirs.original, rebase.result(mapOf(RebaseField.OPERATION to Pick.SECOND))!!.original)
    }

    @Test
    fun aMovedAmountWithoutAnAccountIsNotLeftBehindEither() {
        val from = transaction(primary = side(null, "10", kzt))
        // The account was taken off again after the amount had moved.
        val mine = from.copy(primary = side(null, null, amd), original = money("10", kzt))
        conflict(RebaseField.OPERATION, mine, from.copy(primary = side(null, "11", kzt)), from)
    }

    @Test
    fun aRebaseSaysWhetherTheOperationChoiceDecidesTheOriginalToo() {
        val moved = base.copy(primary = side(drams, null, amd), original = money("10", kzt))
        assertTrue(rebase(base, moved, base.copy(primary = side(tenge, "11", kzt))).operationIncludesOriginal)

        // An operation conflict without a move leaves the original to be merged on its own.
        val typed = rebase(base, base.copy(type = TransactionType.INCOME), base.copy(primary = side(tenge, "11", kzt)))
        assertEquals(listOf(RebaseField.OPERATION), typed.conflicts)
        assertFalse(typed.operationIncludesOriginal)

        // A move without any conflict has no operation choice.
        assertFalse(rebase(base, moved, base).operationIncludesOriginal)
    }

    @Test
    fun theSameOriginalOnBothSidesNeverMakesAConflict() {
        val from = transaction(TransactionType.TRANSFER, side(tenge, "10", kzt), side(rubles, "60", rub))
        val theirs = from.copy(original = money("6", rub))
        val mine = theirs.copy(type = TransactionType.EXPENSE, destination = Side.EMPTY)
        val rebase = rebase(from, mine, theirs)
        assertEquals(emptyList<RebaseField>(), rebase.conflicts)
        assertEquals(mine, rebase.result(emptyMap()))
    }

    @Test
    fun anOriginalAddedElsewhereSurvivesATypeChange() {
        val mine = base.copy(type = TransactionType.INCOME)
        val theirs = base.copy(original = money("5", amd))
        assertEquals(theirs.copy(type = TransactionType.INCOME), merged(mine, theirs))
        assertEquals(theirs.copy(type = TransactionType.INCOME), merged(theirs, mine))
    }

    @Test
    fun oneAccountOnBothSidesIsOneChoice() {
        val from = transaction(TransactionType.TRANSFER, side(null, "1", rub), side(null, "1", rub))
        val rebase = rebase(
            from,
            from.copy(primary = side(rubles, "1", rub)),
            from.copy(destination = side(rubles, "1", rub)),
        )
        assertEquals(listOf(RebaseField.OPERATION), rebase.conflicts)
    }

    @Test
    fun tooManyCombinedLabelsAreOneChoice() {
        val mine = base.copy(labels = (1..30).map { ref(LookupKind.LABEL, "a$it") })
        val theirs = base.copy(labels = (1..30).map { ref(LookupKind.LABEL, "b$it") })
        val rebase = rebase(base, mine, theirs)
        assertEquals(listOf(RebaseField.OPERATION), rebase.conflicts)
        assertEquals(theirs, rebase.result(mapOf(RebaseField.OPERATION to Pick.SECOND)))
    }

    @Test
    fun reviewHistoryAndCreationComeFromTheNewerVersion() {
        val mine = base.copy(description = "mine")
        for (review in listOf(Review.APPROVED, Review.IGNORED)) {
            val theirs = base.copy(review = review, mergedFrom = setOf(TransactionId.random()), createdAt = 5)
            assertEquals(theirs.copy(description = "mine"), merged(mine, theirs))
        }
    }

    @Test
    fun anApprovalIsNotCarriedOverToOtherFacts() {
        val theirs = base.copy(review = Review.APPROVED)
        val result = merged(base.copy(primary = side(tenge, "11", kzt)), theirs)
        assertEquals(
            TransactionViolation.ApprovalNeedsChoice,
            refusal { reviewAfter(theirs, result, SaveAs.KEEP, catalog()) },
        )
    }

    private val anotherCard = CardId("40000000-0000-0000-0000-000000000002")
    private val oldCard = CardId("40000000-0000-0000-0000-000000000003")
}
