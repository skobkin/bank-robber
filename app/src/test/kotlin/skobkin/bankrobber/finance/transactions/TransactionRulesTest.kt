package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId

class TransactionRulesTest {
    private val catalog = catalog()

    private val expense = transaction(primary = side(tenge, "10", kzt))
    private val transfer =
        transaction(TransactionType.TRANSFER, side(drams, "20000", amd), side(tenge, "24000", kzt))

    @Test
    fun aPartialDraftIsAccepted() {
        val empty = transaction(type = null, occurrence = null)
        assertEquals(empty, checked(empty))
        checked(transaction(primary = side(null, "5")))
        checked(transaction(primary = side(null, null, rub, card)))
    }

    @Test
    fun amountsMustBePositive() {
        for (amount in listOf("0", "-1")) {
            assertEquals(
                TransactionViolation.AmountNotPositive(AmountSlot.PRIMARY),
                refusal { checked(transaction(primary = side(null, amount))) },
            )
            assertEquals(
                TransactionViolation.AmountNotPositive(AmountSlot.DESTINATION),
                refusal { checked(transaction(TransactionType.TRANSFER, destination = side(null, amount))) },
            )
            assertEquals(
                TransactionViolation.AmountNotPositive(AmountSlot.ORIGINAL),
                refusal { checked(transaction(original = money(amount, amd))) },
            )
        }
    }

    @Test
    fun anAccountNeedsACurrencyAndTheAccountsDiffer() {
        assertEquals(
            TransactionViolation.AccountWithoutCurrency(SideRole.PRIMARY),
            refusal { checked(transaction(primary = side(tenge))) },
        )
        assertEquals(
            TransactionViolation.SameAccount,
            refusal { checked(transfer.copy(destination = side(drams, "1", amd))) },
        )
    }

    @Test
    fun amountsAreInTheCurrencyOfTheirAccountEvenInADraft() {
        assertEquals(
            TransactionViolation.AccountCurrencyMismatch(SideRole.PRIMARY),
            refusal { checked(transaction(primary = side(drams, "5", rub)), catalog) },
        )
        assertEquals(
            TransactionViolation.AccountCurrencyMismatch(SideRole.DESTINATION),
            refusal { checked(transfer.copy(destination = side(tenge, null, rub)), catalog) },
        )
    }

    @Test
    fun everyCurrencyOfADraftIsInTheCatalog() {
        val gone = CurrencyId.random()
        val cases = mapOf(
            AmountSlot.PRIMARY to transaction(primary = side(null, "1", gone)),
            AmountSlot.DESTINATION to transfer.copy(destination = side(null, "1", gone)),
            AmountSlot.ORIGINAL to expense.copy(original = money("1", gone)),
        )
        for ((slot, draft) in cases) {
            assertEquals(TransactionViolation.CurrencyMissing(slot), refusal { checked(draft, catalog) })
        }
    }

    @Test
    fun theCatalogCheckLeavesMissingAccountsAndCardsToTheSelectionsAndKeepsTheOtherRules() {
        val draft = transaction(primary = side(AccountId.random(), "1", rub, CardId.random()))
        assertEquals(draft.copy(merchant = "Shop"), checked(draft.copy(merchant = " Shop "), catalog))
        assertEquals(
            TransactionViolation.AmountNotPositive(AmountSlot.PRIMARY),
            refusal { checked(transaction(primary = side(drams, "0", amd)), catalog) },
        )
    }

    @Test
    fun onlyATransferHasADestinationAndItHasNoClassifications() {
        for (type in listOf(TransactionType.EXPENSE, TransactionType.INCOME, null)) {
            assertEquals(
                TransactionViolation.DestinationWithoutTransfer,
                refusal { checked(transaction(type, destination = side(null, "1"))) },
            )
        }
        val classified = listOf(
            transfer.copy(category = groceries),
            transfer.copy(payee = market),
            transfer.copy(budgetTag = daily),
            transfer.copy(labels = listOf(travel)),
        )
        for (one in classified) {
            assertEquals(TransactionViolation.ClassificationOnTransfer, refusal { checked(one) })
        }
    }

    @Test
    fun textsAreNormalized() {
        val result = checked(expense.copy(merchant = "  Shop ", description = " \u200B ", notes = "  a\n "))
        assertEquals("Shop", result.merchant)
        assertEquals(null, result.description)
        assertEquals("  a\n ", result.notes)
        assertEquals(null, checked(expense.copy(notes = "\n")).notes)
    }

    @Test
    fun textsAndLabelsHaveLimits() {
        checked(expense.copy(merchant = "m".repeat(200), description = "d".repeat(500), notes = "n".repeat(10_000)))
        assertEquals(
            TransactionViolation.TooLong(TransactionText.MERCHANT, 200),
            refusal { checked(expense.copy(merchant = "m".repeat(201))) },
        )
        assertEquals(
            TransactionViolation.TooLong(TransactionText.DESCRIPTION, 500),
            refusal { checked(expense.copy(description = "d".repeat(501))) },
        )
        assertEquals(
            TransactionViolation.TooLong(TransactionText.NOTES, 10_000),
            refusal { checked(expense.copy(notes = "n".repeat(10_001))) },
        )
        val labels = (1..51).map { ref(LookupKind.LABEL, "l$it") }
        checked(expense.copy(labels = labels.take(50)))
        assertEquals(TransactionViolation.TooManyLabels(50), refusal { checked(expense.copy(labels = labels)) })
    }

    @Test
    fun anOccurrenceNeedsAPossibleOffsetAndZoneName() {
        fun at(occurrence: Occurrence) = expense.copy(occurrence = occurrence)
        for (offset in listOf(-64_800, 64_800)) checked(at(Occurrence(Long.MIN_VALUE, offset, "z".repeat(100))))
        checked(at(Occurrence(Long.MAX_VALUE, 0, null)))
        val bad = listOf(
            Occurrence(0, 64_801, null),
            Occurrence(0, -64_801, null),
            Occurrence(0, Int.MAX_VALUE, null),
            Occurrence(0, 0, "z".repeat(101)),
        )
        for (one in bad) assertEquals(TransactionViolation.InvalidOccurrence, refusal { checked(at(one)) })
    }

    @Test
    fun referencesMustFitTheirPlaceAndNotRepeat() {
        val bad = listOf(
            expense.copy(category = market),
            expense.copy(payee = groceries),
            expense.copy(budgetTag = travel),
            expense.copy(labels = listOf(daily)),
            expense.copy(labels = listOf(travel, travel.copy(name = "Other"))),
            expense.copy(payee = market.copy(externalId = "")),
            expense.copy(payee = market.copy(source = "")),
            expense.copy(payee = market.copy(name = "n".repeat(201))),
        )
        for (one in bad) assertEquals(TransactionViolation.InvalidReference, refusal { checked(one) })
    }

    @Test
    fun aTransactionIsNotMergedFromItself() {
        assertEquals(
            TransactionViolation.MergedFromItself,
            refusal { checked(expense.copy(mergedFrom = setOf(expense.id))) },
        )
    }

    @Test
    fun everyGapIsReportedSeparately() {
        val role = SideRole.PRIMARY
        assertEquals(
            listOf(
                Issue.MissingType, Issue.MissingTime, Issue.MissingAccount(role),
                Issue.MissingAmount(role), Issue.MissingCurrency(role),
            ),
            issues(transaction(type = null, occurrence = null), catalog),
        )
        assertEquals(
            listOf(
                Issue.MissingAccount(SideRole.DESTINATION),
                Issue.MissingAmount(SideRole.DESTINATION),
                Issue.MissingCurrency(SideRole.DESTINATION),
            ),
            issues(transfer.copy(destination = Side.EMPTY), catalog),
        )
        assertEquals(emptyList<Issue>(), issues(expense, catalog))
        assertEquals(emptyList<Issue>(), issues(transfer, catalog))
    }

    @Test
    fun anOriginalAmountNeedsBothParts() {
        for (original in listOf(money("7620", null), money(null, amd))) {
            assertEquals(listOf(Issue.OriginalIncomplete), issues(expense.copy(original = original), catalog))
        }
    }

    @Test
    fun amountsOfOneCurrencyMustBeEqualInATransfer() {
        val same = transaction(TransactionType.TRANSFER, side(rubles, "10", rub), side(moreRubles, "10.00", rub))
        assertEquals(emptyList<Issue>(), issues(same, catalog))
        assertEquals(
            listOf(Issue.UnequalAmounts),
            issues(same.copy(destination = side(moreRubles, "9.99", rub)), catalog),
        )
    }

    @Test
    fun aCategoryOfTheOtherDirectionIsReported() {
        assertEquals(listOf(Issue.CategoryDirectionMismatch), issues(expense.copy(category = rewards), catalog))
        assertEquals(emptyList<Issue>(), issues(expense.copy(category = groceries), catalog))
    }

    @Test
    fun missingCatalogEntriesAreReportedButNotArchivedOnes() {
        val gone = AccountId.random()
        val unknown = transaction(
            primary = side(gone, "1", CurrencyId.random(), CardId.random()),
            original = money("1", CurrencyId.random()),
        )
        assertEquals(
            listOf(
                Issue.UnknownAccount(SideRole.PRIMARY),
                Issue.UnknownCard(SideRole.PRIMARY),
                Issue.UnknownCurrency(AmountSlot.PRIMARY),
                Issue.UnknownCurrency(AmountSlot.ORIGINAL),
            ),
            issues(unknown, catalog),
        )
        val archived = catalog.setAccountArchived(tenge, true).setInstitutionArchived(exampleBank, true)
        assertEquals(emptyList<Issue>(), issues(expense, archived))
        assertEquals(
            listOf(Issue.CurrencyMismatch(SideRole.PRIMARY)),
            issues(transaction(primary = side(tenge, "1", rub)), catalog),
        )
    }

    @Test
    fun knownAssociationsSurviveMovingToTheOtherSide() {
        val changed = catalog
            .setAccountArchived(rubles, true)
            .editCard(card, CardDetails("Card", accountIds = emptySet()))
            .setCardArchived(card, true)
        val income = transaction(TransactionType.INCOME, side(rubles, "1", rub, card))
        val moved = transaction(TransactionType.TRANSFER, destination = side(rubles, "1", rub, card))
        assertEquals(emptyList<SelectionProblem>(), checkSelections(moved, Associations.of(income), changed))
        assertEquals(emptyList<SelectionProblem>(), checkSelections(income, Associations.of(moved), changed))
    }

    @Test
    fun aNewSelectionMustBeActiveAndLinked() {
        val role = SideRole.PRIMARY
        val new = transaction(primary = side(rubles, "1", rub, card))
        assertEquals(emptyList<SelectionProblem>(), checkSelections(new, Associations.of(), catalog))
        assertEquals(
            listOf(SelectionProblem.AccountArchived(role)),
            checkSelections(new, Associations.of(), catalog.setAccountArchived(rubles, true)),
        )
        assertEquals(
            listOf(SelectionProblem.CardArchived(role)),
            checkSelections(new, Associations.of(), catalog.setCardArchived(card, true)),
        )
        val unlinked = transaction(primary = side(tenge, "1", kzt, card))
        assertEquals(
            listOf(SelectionProblem.CardNotLinked(role, tenge, card)),
            checkSelections(unlinked, Associations.of(), catalog),
        )
        // The card and the account are known, but not as a pair.
        val known = Associations.of(new, transaction(primary = side(tenge, "1", kzt)))
        assertEquals(listOf(SelectionProblem.CardNotLinked(role, tenge, card)), checkSelections(unlinked, known, catalog))
        assertEquals(
            listOf(SelectionProblem.AccountMissing(role), SelectionProblem.CardMissing(role)),
            checkSelections(
                transaction(primary = side(AccountId.random(), "1", rub, CardId.random())),
                Associations.of(),
                catalog,
            ),
        )
    }

    @Test
    fun aCardRelinkedToAnotherCurrencyKeepsTheEarlierAssignment() {
        val relinked = catalog.editCard(card, CardDetails("Card", accountIds = setOf(drams)))
        val stored = transaction(primary = side(rubles, "1", rub, card))
        assertEquals(emptyList<SelectionProblem>(), checkSelections(stored, Associations.of(stored), relinked))
        assertEquals(emptyList<Issue>(), issues(stored, relinked))
    }

    @Test
    fun changesOfFinancialFactsAreTheOnesOfTypeTimeAndSides() {
        val texts = expense.copy(merchant = "a", notes = "b", category = groceries, settlement = Settlement.SETTLED)
        assertTrue(sameFinancialFacts(expense, texts))
        val changed = listOf(
            expense.copy(type = TransactionType.INCOME),
            expense.copy(occurrence = null),
            expense.copy(primary = side(tenge, "11", kzt)),
            expense.copy(primary = side(tenge, "10", kzt, card)),
            expense.copy(original = money("1", amd)),
        )
        for (one in changed) assertTrue(!sameFinancialFacts(expense, one))
        assertTrue(!sameFinancialFacts(transfer, transfer.copy(destination = side(tenge, "1", kzt))))
    }

    private fun review(stored: Review?, next: Transaction, saveAs: SaveAs) =
        reviewAfter(stored?.let { next.copy(review = it) }, next, saveAs, catalog)

    @Test
    fun savingSetsTheReviewState() {
        assertEquals(Review.DRAFT, review(null, expense, SaveAs.KEEP))
        for (state in Review.entries) assertEquals(state, review(state, expense, SaveAs.KEEP))
        for (state in listOf(null, Review.DRAFT, Review.NEEDS_REVIEW)) {
            assertEquals(Review.DRAFT, review(state, expense, SaveAs.DRAFT))
            assertEquals(Review.APPROVED, review(state, expense, SaveAs.APPROVED))
        }
        assertEquals(Review.APPROVED, review(Review.APPROVED, expense, SaveAs.APPROVED))
        for (state in Review.entries) {
            assertEquals(Review.NEEDS_REVIEW, review(state, expense, SaveAs.NEEDS_REVIEW))
            assertEquals(Review.IGNORED, review(state, expense, SaveAs.IGNORED))
        }
    }

    @Test
    fun approvedAndIgnoredDoNotReturnToDraft() {
        for (state in listOf(Review.APPROVED, Review.IGNORED)) {
            assertEquals(TransactionViolation.NotToDraft, refusal { review(state, expense, SaveAs.DRAFT) })
        }
        assertEquals(TransactionViolation.IgnoredOnlyToReview, refusal { review(Review.IGNORED, expense, SaveAs.APPROVED) })
    }

    @Test
    fun approvalNeedsNoGaps() {
        val gaps = transaction(primary = side(null, "2103.10", rub))
        assertEquals(
            TransactionViolation.NotApprovable(listOf(Issue.MissingAccount(SideRole.PRIMARY))),
            refusal { review(Review.NEEDS_REVIEW, gaps, SaveAs.APPROVED) },
        )
    }

    @Test
    fun anApprovedOneIsNotKeptApprovedWithOtherFacts() {
        val stored = expense.copy(review = Review.APPROVED)
        assertEquals(
            TransactionViolation.ApprovalNeedsChoice,
            refusal { reviewAfter(stored, stored.copy(primary = side(tenge, "11", kzt)), SaveAs.KEEP, catalog) },
        )
        val renamed = stored.copy(description = "x", settlement = Settlement.SETTLED)
        assertEquals(Review.APPROVED, reviewAfter(stored, renamed, SaveAs.KEEP, catalog))
    }

    @Test
    fun anApprovedOneIsNotKeptApprovedWithANewGap() {
        val stored = expense.copy(review = Review.APPROVED, category = groceries)
        assertEquals(
            TransactionViolation.NotApprovable(listOf(Issue.CategoryDirectionMismatch)),
            refusal { reviewAfter(stored, stored.copy(category = rewards), SaveAs.KEEP, catalog) },
        )
    }

    @Test
    fun aGapAnApprovedOneHadAlreadyDoesNotBlockItsTexts() {
        val stored = expense.copy(review = Review.APPROVED, category = rewards)
        val renamed = stored.copy(description = "x")
        assertEquals(Review.APPROVED, reviewAfter(stored, renamed, SaveAs.KEEP, catalog))
    }

    @Test
    fun aForeignPurchaseIsApprovedCorrectedAndSettled() {
        val entered = transaction(primary = side(tenge, "10072.38", kzt), original = money("7620", amd))
            .copy(settlement = Settlement.PENDING)
        val approved = entered.copy(review = reviewAfter(null, checked(entered), SaveAs.APPROVED, catalog))
        assertEquals(Review.APPROVED, approved.review)

        val corrected = approved.copy(primary = side(tenge, "10080.01", kzt), settlement = Settlement.SETTLED)
        assertEquals(Review.APPROVED, reviewAfter(approved, checked(corrected), SaveAs.APPROVED, catalog))
        assertEquals(approved.id, corrected.id)
        assertEquals(money("7620", amd), corrected.original)
    }
}
