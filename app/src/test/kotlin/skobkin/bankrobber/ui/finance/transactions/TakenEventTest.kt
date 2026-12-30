package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.NewEvidence
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import java.time.ZoneId
import java.util.UUID

private val SOURCE = UUID(0, 7).toString()

/** The question of the editor when the notification of a new transaction has one already. */
class TakenEventTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(catalog())
    private val repository = FakeTransactionRepository().also { it.catalog = { finance.catalog } }
    private val proposals = Proposals()
    private var saved = SavedStateHandle()

    private fun model() = TransactionEditorViewModel(
        finance, repository, FakeEventLookups(), saved, EditorTarget.New(SOURCE), '.', { 0 }, { ZoneId.of("UTC") },
        proposals,
    ).also { it.load() }

    private fun restarted(): TransactionEditorViewModel {
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        return model()
    }

    /** A transaction that rests on the notification already. */
    private fun linked(): TransactionId {
        val entry = transaction()
        repository.add(entry)
        repository.events[entry.id] = setOf(SOURCE)
        return entry.id
    }

    private fun typed() = model().also { it.text(TransactionText.NOTES, "Mine") }

    private val TransactionEditorViewModel.ask get() = checkNotNull(editing).ask
    private val TransactionEditorViewModel.notes get() = checkNotNull(editing).form.values.notes

    private val confirmed get() = repository.saves.map { edit -> edit.evidence.map { it.confirmedLinks } }

    @Test
    fun `a taken notification is asked about and the input stays`() {
        val other = linked()
        val model = typed()

        model.save(SaveAs.DRAFT)

        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
        assertEquals(setOf(other.value), model.taken?.links)
        assertEquals("Mine", model.notes)
        assertNull(model.outcome)
        assertEquals(1, repository.stored.size)
        assertEquals(setOf(NewEvidence(SOURCE, emptySet())), repository.saves.single().evidence)
    }

    @Test
    fun `cancelling keeps the input and saving asks again`() {
        linked()
        val model = typed()
        model.save(SaveAs.DRAFT)

        model.dismiss()

        assertNull(model.ask)
        assertEquals("Mine", model.notes)
        model.save(SaveAs.DRAFT)
        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
        assertEquals(1, repository.stored.size)
    }

    @Test
    fun `save as another confirms what the question showed`() {
        val other = linked()
        val model = typed()
        model.save(SaveAs.DRAFT)

        model.saveAsAnother()

        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(listOf(listOf(emptySet()), listOf(setOf(other.value))), confirmed)
        assertEquals(2, repository.stored.size)
    }

    @Test
    fun `a link that came while the question was open is asked about`() {
        val first = linked()
        val model = typed()
        model.save(SaveAs.DRAFT)
        val second = linked()

        model.saveAsAnother()

        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
        assertEquals(setOf(first.value, second.value), model.taken?.links)
        assertEquals(2, repository.stored.size)
        model.saveAsAnother()
        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(3, repository.stored.size)
    }

    @Test
    fun `what was on the screen before is not asked about`() {
        val other = linked()
        proposals.show(SOURCE, setOf(other.value))
        val model = typed()

        model.save(SaveAs.DRAFT)

        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(listOf(listOf(setOf(other.value))), confirmed)
    }

    @Test
    fun `what was shown of another notification is not taken over`() {
        val other = linked()
        proposals.show("another", setOf(other.value))
        val model = typed()

        model.save(SaveAs.DRAFT)

        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
    }

    @Test
    fun `neither saved state nor a new process has the links`() {
        val other = linked()
        proposals.show(SOURCE, setOf(other.value))
        typed()
        assertTrue(saved.keys().none { other.value in "${saved.get<Any>(it)}" })

        val model = restarted()
        model.save(SaveAs.DRAFT)

        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
        assertTrue(saved.keys().none { other.value in "${saved.get<Any>(it)}" })
    }

    @Test
    fun `an open question does not outlive the process but the input does`() {
        linked()
        typed().save(SaveAs.DRAFT)

        val model = restarted()

        assertNull(model.ask)
        assertEquals("Mine", model.notes)
        model.save(SaveAs.DRAFT)
        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
        assertEquals(1, repository.stored.size)
    }

    @Test
    fun `several transactions are all listed, unreadable ones as such`() {
        val sound = linked()
        val damaged = linked()
        repository.unreadable += damaged
        val model = typed()

        model.save(SaveAs.DRAFT)

        val entries = checkNotNull(model.taken).entries
        assertEquals(2, entries.size)
        assertEquals(
            damaged.value,
            entries.filterIsInstance<TransactionEntry.Unreadable>().single().id,
        )
        assertEquals(
            sound,
            entries.filterIsInstance<TransactionEntry.Readable>().single().stored.transaction.id,
        )
        model.saveAsAnother()
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun `a failed list still names every link`() {
        val other = linked()
        val model = typed()
        repository.listFailure = IllegalStateException()

        model.save(SaveAs.DRAFT)

        assertEquals(listOf(other.value), model.taken?.entries?.map { (it as TransactionEntry.Unreadable).id })
    }

    @Test
    fun `opening the saved one asks first what becomes of the input`() {
        val other = linked()
        val model = typed()
        model.save(SaveAs.DRAFT)

        model.openSaved(other.value)

        assertEquals(other.value, model.taken?.opening)
        assertNull(model.outcome)
        model.discardAndOpen()
        assertEquals(Outcome.CLOSED, model.outcome)
        assertEquals(other.value, model.openInstead)
        assertEquals(1, repository.stored.size)
    }

    @Test
    fun `keeping the input instead of opening the saved one`() {
        val other = linked()
        val model = typed()
        model.save(SaveAs.DRAFT)
        model.openSaved(other.value)

        model.dismiss()

        assertNull(model.ask)
        assertNull(model.openInstead)
        assertNull(model.outcome)
        assertEquals("Mine", model.notes)
        model.save(SaveAs.DRAFT)
        assertNull(model.taken?.opening)
    }

    @Test
    fun `with nothing typed the saved one opens at once`() {
        val other = linked()
        val model = model()
        model.save(SaveAs.DRAFT)

        model.openSaved(other.value)

        assertEquals(Outcome.CLOSED, model.outcome)
        assertEquals(other.value, model.openInstead)
    }

    @Test
    fun `a double tap saves once and asks once`() {
        linked()
        val model = typed()
        repository.gate = CompletableDeferred()
        model.save(SaveAs.DRAFT)
        model.save(SaveAs.DRAFT)
        repository.gate?.complete(Unit)
        model.save(SaveAs.DRAFT)
        assertEquals(1, repository.saves.size)

        repository.gate = CompletableDeferred()
        model.saveAsAnother()
        model.saveAsAnother()
        model.save(SaveAs.DRAFT)
        repository.gate?.complete(Unit)

        assertEquals(2, repository.saves.size)
        assertEquals(2, repository.stored.size)
    }
}
