package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.transactions.LookupFixtures
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.amd
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.choices
import skobkin.bankrobber.finance.transactions.drams
import skobkin.bankrobber.finance.transactions.side
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import java.time.ZoneId

private const val MERCHANT = "EXAMPLE MKT 05"

class EditorClassificationTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(catalog())
    private val repository = FakeTransactionRepository().also { it.catalog = { finance.catalog } }
    private var saved = SavedStateHandle()

    private fun model(target: EditorTarget): TransactionEditorViewModel = TransactionEditorViewModel(
        finance, repository, FakeEventLookups(), saved, target, '.', { 0 }, { ZoneId.of("Asia/Yerevan") },
    ).also { it.load() }

    private fun existing(entry: Transaction): TransactionEditorViewModel {
        repository.add(entry)
        return model(EditorTarget.Existing(entry.id))
    }

    private val TransactionEditorViewModel.values get() = checkNotNull(editing).form.values
    private val TransactionEditorViewModel.ask get() = checkNotNull(editing).ask
    private val stored get() = repository.stored.single().transaction

    private fun ref(id: String) = LookupFixtures.ref(id)

    private fun TransactionEditorViewModel.choose(ref: LookupRef) {
        openReference(ref.kind)
        pickReference(ref)
    }

    /** The selection of the fixture file. */
    private fun selected() = transaction(primary = side(drams, "7620", amd)).copy(
        merchant = MERCHANT,
        category = ref("c01"),
        payee = ref("p01"),
        budgetTag = ref("b01"),
        labels = listOf(ref("l01"), ref("l02")),
    )

    private fun Transaction.references(): String = listOfNotNull(category, payee, budgetTag)
        .plus(labels).joinToString("\n") { Json.encodeToString(LookupRef.serializer(), it) }

    @Test
    fun aSelectionStoresTheNamesOfThatMomentAndLeavesTheMerchantAlone() {
        val model = existing(transaction(primary = side(drams, "7620", amd)).copy(merchant = MERCHANT))

        for (id in listOf("c01", "p01", "b01", "l01", "l02")) model.choose(ref(id))
        model.save(SaveAs.APPROVED)

        assertEquals(selected().references(), stored.references())
        assertEquals(MERCHANT, stored.merchant)
        assertNull(model.editing?.ask)
    }

    @Test
    fun editingTheMerchantLeavesThePayeeAlone() {
        val model = existing(selected())

        model.text(TransactionText.MERCHANT, "Other")

        assertEquals(ref("p01"), model.values.payee)
    }

    @Test
    fun anEntryIsApprovedWithoutAnyClassification() {
        val model = existing(transaction(primary = side(drams, "7620", amd)))

        model.save(SaveAs.APPROVED)

        assertEquals(Review.APPROVED, stored.review)
    }

    @Test
    fun editingTheDescriptionKeepsAllReferencesByteForByte() {
        val model = existing(selected())
        val before = stored.references()

        model.text(TransactionText.DESCRIPTION, "Weekly")
        model.save(SaveAs.KEEP)

        assertEquals("Weekly", stored.description)
        assertEquals(before, stored.references())
    }

    @Test
    fun choosingTheChosenItemAgainDoesNotTakeOverItsNewName() {
        val model = existing(selected())
        val renamed = LookupFixtures.renamed("p01", "Example Foods")
        val renamedLabel = LookupFixtures.renamed("l01", "Trips")

        model.choose(renamed.ref(renamed.items.single { it.externalId == "p01" }))
        model.choose(renamedLabel.ref(renamedLabel.items.single { it.externalId == "l01" }))

        assertEquals(ref("p01"), model.values.payee)
        assertEquals(listOf(ref("l01"), ref("l02")), model.values.labels)
        assertFalse(model.isDirty())
    }

    @Test
    fun onlyAnExplicitChoiceReplacesAReferenceByOneOfAnotherSource() {
        val model = existing(selected())
        val other = LookupFixtures.otherSource.ref(LookupFixtures.otherSource.items.single())

        assertEquals(ref("c01"), model.values.category)

        model.choose(other)

        assertEquals(other, model.values.category)
    }

    @Test
    fun removingTakesOnlyWhatWasAskedFor() {
        val model = existing(selected())

        model.removeReference(ref("c01"))
        model.removeReference(ref("l01"))

        assertNull(model.values.category)
        assertEquals(ref("p01"), model.values.payee)
        assertEquals(ref("b01"), model.values.budgetTag)
        assertEquals(listOf(ref("l02")), model.values.labels)
    }

    private fun TransactionEditorViewModel.askStale() {
        text(TransactionText.DESCRIPTION, "Mine")
        val now = repository.stored.single()
        repository.stored[0] = StoredTransaction(now.transaction.copy(category = ref("c01")), now.revision + 1)
        save(SaveAs.KEEP)
    }

    @Test
    fun classificationsThatArriveWithTheNewerVersionAreShown() {
        val model = existing(transaction(primary = side(drams, "7620", amd)))
        model.askStale()

        model.keepMine()

        assertEquals(ref("c01"), model.values.category)
        assertTrue(checkNotNull(model.editing).classified)
    }

    @Test
    fun nothingIsRemovedWhileAQuestionIsOpen() {
        val model = existing(selected())
        model.text(TransactionText.DESCRIPTION, "Mine")
        val now = repository.stored.single()
        repository.stored[0] = StoredTransaction(now.transaction.copy(notes = "Theirs"), now.revision + 1)
        model.save(SaveAs.KEEP)

        model.removeReference(ref("c01"))

        assertEquals(Ask.Stale, model.ask)
        assertEquals(ref("c01"), model.values.category)
    }

    @Test
    fun removingAReferenceThatIsNotThereChangesNothing() {
        val model = existing(selected())

        for (id in listOf("c03", "p02")) model.removeReference(ref(id))

        assertEquals(ref("c01"), model.values.category)
        assertEquals(ref("p01"), model.values.payee)
        assertFalse(model.isDirty())
    }

    @Test
    fun aCategoryOfTheOtherDirectionIsNotTaken() {
        val model = existing(transaction(primary = side(drams, "7620", amd)))

        model.choose(ref("c02"))

        assertNull(model.values.category)
    }

    @Test
    fun aSwitchToIncomeClearsTheExpenseCategoryOnlyAfterTheQuestion() {
        val model = existing(selected())

        model.setType(TransactionType.INCOME)

        assertTrue(model.ask is Ask.Clear)
        assertEquals(ref("c01"), model.values.category)

        model.confirmClear()

        assertNull(model.values.category)
        assertEquals(ref("p01"), model.values.payee)
        assertEquals(listOf(ref("l01"), ref("l02")), model.values.labels)
        val offered = choices(LookupKind.CATEGORY, model.values.type, LookupState.Available(LookupFixtures.baseline))
        assertEquals(listOf("c02"), offered.map { it.externalId })
    }

    @Test
    fun aChoiceThatArrivesAfterThePickerClosedIsIgnored() {
        val model = existing(transaction(primary = side(drams, "7620", amd)))
        model.openReference(LookupKind.PAYEE)
        model.dismiss()

        model.pickReference(ref("p01"))

        assertNull(model.values.payee)
    }

    @Test
    fun aPickerOfAnotherKindTakesNoChoice() {
        val model = existing(transaction(primary = side(drams, "7620", amd)))
        model.openReference(LookupKind.CATEGORY)

        model.pickReference(ref("p01"))

        assertNull(model.values.payee)
        assertEquals(Ask.PickReference(LookupKind.CATEGORY), model.ask)
    }

    @Test
    fun labelsStopAtTheLimitAndNoneIsCut() {
        val labels = (1..TransactionLimits.LABELS).map { ref("l01").copy(externalId = "x$it") }
        val model = existing(transaction(primary = side(drams, "7620", amd)).copy(labels = labels))

        model.choose(ref("l02"))

        assertEquals(labels, model.values.labels)
    }

    @Test
    fun anOpenPickerAndTheSelectionSurviveTheProcess() {
        val entry = transaction(primary = side(drams, "7620", amd))
        val model = existing(entry)
        model.choose(ref("p01"))
        model.openReference(LookupKind.LABEL)

        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val restarted = model(EditorTarget.Existing(entry.id))

        assertEquals(Ask.PickReference(LookupKind.LABEL), restarted.ask)
        assertEquals(ref("p01"), restarted.values.payee)
    }

    @Test
    fun theSectionIsOpenForAClassifiedEntryOnly() {
        assertTrue(checkNotNull(existing(selected()).editing).classified)

        saved = SavedStateHandle()
        repository.stored.clear()
        val model = existing(transaction())

        assertFalse(checkNotNull(model.editing).classified)
        model.showClassifications(true)
        assertTrue(checkNotNull(model.editing).classified)
    }
}
