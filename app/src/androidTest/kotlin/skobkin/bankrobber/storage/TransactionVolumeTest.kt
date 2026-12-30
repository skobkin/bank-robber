package skobkin.bankrobber.storage

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.finance.transactions.ListFilter
import skobkin.bankrobber.ui.finance.transactions.ListSearch
import skobkin.bankrobber.ui.finance.transactions.MergePickViewModel
import skobkin.bankrobber.ui.finance.transactions.TransactionListViewModel
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.Executors

private const val ENTRIES = 5_000
private const val BATCH = 500
private const val PAGE_SIZE = 50
private const val HOUR = 3_600_000L
private const val FIRST_TIME = 1_750_000_000_000L
private const val NEEDLE = "Oldest Example Kiosk"
private const val TAG = "VolumeTest"

/**
 * Thousands of entries with many equal times. Times are only reported, in the log under [TAG], as
 * they depend on the device.
 */
@RunWith(AndroidJUnit4::class)
class TransactionVolumeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-volume-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val keys = KeystoreKeySource(name)

    // One thread, so that a transaction of the database can be held open around many saves.
    private val thread = Executors.newSingleThreadExecutor()
    private val io = thread.asCoroutineDispatcher()
    private val store = FinanceStore(context, file, keys, io)
    private val finance = SqliteFinanceRepository(store, events = null)
    private var clock = 1_000_000L
    private val transactions = SqliteTransactionRepository(store, { clock })
    private val models = mutableListOf<ViewModel>()

    private val institution = InstitutionId.random()
    private val rub = CurrencyId.random()
    private val accounts = List(3) { AccountId.random() }

    /** Every entry as it was stored last. */
    private val stored = mutableMapOf<TransactionId, Transaction>()
    private var links = 0

    @After
    fun cleanUp() {
        runBlocking {
            withContext(Dispatchers.Main) { models.forEach { it.viewModelScope.cancel() } }
            store.close()
        }
        thread.shutdown()
        SQLiteDatabase.deleteDatabase(file)
        keys.delete()
    }

    @Test
    fun thousandsOfEntriesPageSearchAndReload() = runBlocking {
        withTimeout(900_000) {
            finance.update { catalog ->
                var next = catalog
                    .addInstitution(institution, "Example Bank", null)
                    .useTemplate(checkNotNull(IsoCurrencies.find("RUB")), rub)
                accounts.forEachIndexed { index, id ->
                    next = next.addAccount(id, institution, AccountDetails("Account $index", rub))
                }
                next
            }
            val oldest = timed("insert $ENTRIES entries") { fill() }

            checkPages()
            checkAccountFilter()
            checkSearch(oldest)
            measure()
            measureListReload(oldest)
            measureSearchReload(oldest)
            measurePicker()
        }
    }

    /** Returns the oldest entry, the only one with [NEEDLE]. */
    private suspend fun fill(): TransactionId {
        val ids = List(ENTRIES) { TransactionId.random() }
        for (batch in ids.indices.chunked(BATCH)) {
            val db = withContext(io) { store.database().also { it.beginTransaction() } }
            try {
                batch.forEach { add(ids, it) }
                withContext(io) { db.setTransactionSuccessful() }
            } finally {
                withContext(io) { db.endTransaction() }
            }
        }
        assertEquals(ENTRIES, stored.size)
        assertTrue(links >= 300)
        return ids.first()
    }

    private suspend fun add(ids: List<TransactionId>, index: Int) {
        val type = when {
            index % 5 == 4 -> TransactionType.TRANSFER
            index % 2 == 0 -> TransactionType.EXPENSE
            else -> TransactionType.INCOME
        }
        val undated = index % 97 == 96
        val money = PartialMoney(BigDecimal(1 + index % 900), rub)
        val account = accounts[index % accounts.size]
        // Twenty entries share a creation time, ten a time of the transaction.
        clock = 1_000_000L + index / 20
        val transaction = Transaction(
            id = ids[index],
            type = type,
            occurrence = if (undated) null else Occurrence(FIRST_TIME + index / 10 * 6 * HOUR, 0, null),
            createdAt = 0,
            editedAt = 0,
            review = Review.DRAFT,
            primary = Side(account, null, money),
            destination = if (type == TransactionType.TRANSFER) {
                Side(accounts[(index + 1) % accounts.size], null, money)
            } else {
                Side.EMPTY
            },
            merchant = if (index == 0) NEEDLE else "Example Shop ${index % 40}",
        )
        val saveAs = when (index % 4) {
            0 -> SaveAs.DRAFT
            1 -> SaveAs.NEEDS_REVIEW
            2 -> if (undated) SaveAs.NEEDS_REVIEW else SaveAs.APPROVED
            else -> SaveAs.IGNORED
        }
        val events = if (index % 20 == 0) setOf(UUID.randomUUID().toString()) else emptySet()
        val relations = if (index % 50 == 7) {
            setOf(Relation.of(ids[index], ids[index - 1], RelationKind.RELATED))
        } else {
            emptySet()
        }
        links += events.size + relations.size
        val evidence = events.map { NewEvidence(it, emptySet()) }.toSet()
        val result = transactions.save(TransactionEdit(transaction, null, saveAs, evidence, relations))
        stored[ids[index]] = result.transaction
    }

    /** The IDs of the stored entries that [matches], in the order of the list. */
    private fun expected(matches: (Transaction) -> Boolean = { true }): List<TransactionId> =
        stored.values.filter(matches)
            .sortedWith(
                compareByDescending<Transaction> { it.sortKey.day }
                    .thenByDescending { it.sortKey.at }
                    .thenByDescending { it.id.value },
            )
            .map { it.id }

    private suspend fun all(query: TransactionQuery): List<TransactionId> {
        val found = mutableListOf<TransactionId>()
        var after: Cursor? = null
        do {
            val page = transactions.page(query, after, PAGE_SIZE)
            assertEquals(0, page.skipped)
            page.entries.forEach { found += (it as TransactionEntry.Readable).stored.transaction.id }
            after = page.next
        } while (after != null)
        return found
    }

    private suspend fun checkPages() {
        for (review in listOf(null) + Review.entries) {
            val wanted = expected { review == null || it.review == review }
            assertTrue(wanted.size > PAGE_SIZE)
            assertEquals("$review", wanted, all(TransactionQuery(review = review)))
        }
        val counts = transactions.counts()
        for (review in Review.entries) {
            assertEquals(stored.values.count { it.review == review }, counts[review])
        }
    }

    private suspend fun checkAccountFilter() {
        for (account in accounts) {
            val wanted = expected { it.primary.accountId == account || it.destination.accountId == account }
            assertTrue(wanted.any { stored.getValue(it).destination.accountId == account })
            assertEquals(wanted, all(TransactionQuery(account = account)))
        }
    }

    private suspend fun checkSearch(oldest: TransactionId) {
        assertEquals(listOf(oldest), all(TransactionQuery(text = NEEDLE.lowercase())))
    }

    private suspend fun measure() {
        repeat(3) {
            val first = timed("first page") { transactions.page(TransactionQuery(), null, PAGE_SIZE) }
            timed("following page") { transactions.page(TransactionQuery(), first.next, PAGE_SIZE) }
            timed("counts()") { transactions.counts() }
            timed("full search") { all(TransactionQuery(text = NEEDLE)) }
        }
    }

    /** How long the list takes to show a change, with as much loaded as the user had scrolled through. */
    private suspend fun measureListReload(oldest: TransactionId) {
        val model = model { TransactionListViewModel(finance, transactions, SavedStateHandle(), ListFilter.ALL) }
        val newest = expected().first { it != oldest }
        // Scrolling before the first load is complete would queue a page behind it.
        await { model.shown?.takeIf { !it.loading } }
        for (wanted in listOf(PAGE_SIZE, 500, 2_000, ENTRIES)) {
            timed("scroll on to $wanted entries") {
                // In one go: a page that arrived in between would be followed by one too many.
                while (onMain { model.loadUpTo(wanted) }) delay(5)
            }
            val loaded = onMain { checkNotNull(model.shown).entries.size }
            val settlement = next(newest)
            timed("list reload with $loaded loaded") {
                await {
                    model.shown?.takeIf { list -> !list.loading && list.entries.settlementOf(newest) == settlement }
                }
            }
            // All that was loaded is read again, so that the place in the list stays.
            assertEquals(loaded, onMain { checkNotNull(model.shown).entries.size })
        }
    }

    /** Asks for the next page while there are fewer than [wanted], and says whether there are. */
    private fun TransactionListViewModel.loadUpTo(wanted: Int): Boolean {
        val missing = (shown?.takeIf { !it.loading }?.entries?.size ?: 0) < wanted
        if (missing) loadMore()
        return missing
    }

    private suspend fun measureSearchReload(oldest: TransactionId) {
        val model = model { TransactionListViewModel(finance, transactions, SavedStateHandle(), ListFilter.ALL) }
        await { model.shown?.takeIf { !it.loading } }
        timed("search as typed, with its pause") {
            onMain { model.search(ListSearch(text = NEEDLE)) }
            await { model.shown?.takeIf { !it.loading && it.entries.size == 1 } }
        }
        val settlement = next(oldest)
        timed("search read again after a change") {
            await { model.shown?.takeIf { !it.loading && it.entries.settlementOf(oldest) == settlement } }
        }
    }

    private suspend fun measurePicker() {
        val dated = expected { it.type == TransactionType.EXPENSE && it.occurrence != null && it.review != Review.IGNORED }
        val base = stored.getValue(dated[dated.size / 2])
        val start = SystemClock.elapsedRealtime()
        val model = model { MergePickViewModel(finance, transactions, base.id) }
        val near = await { model.candidates }
        report("merge picker, nearest days (${near.entries.size} entries)", start)
        val complete = await { model.candidates?.takeIf { !it.loading } }
        report("merge picker, everything (${complete.entries.size} entries)", start)
        val wanted = expected { it.type == TransactionType.INCOME && it.review != Review.IGNORED }
        assertEquals(wanted.toSet(), complete.entries.map { it.id }.toSet())
        assertTrue(near.entries.isNotEmpty())
        assertEquals(near.entries.map { it.id }, complete.entries.take(near.entries.size).map { it.id })
    }

    /** Changes the settlement of [id], which the list shows once it has read again. */
    private suspend fun next(id: TransactionId): Settlement {
        val found = transactions.find(id) as TransactionLookup.Found
        val next = if (found.stored.transaction.settlement == Settlement.PENDING) {
            Settlement.SETTLED
        } else {
            Settlement.PENDING
        }
        stored[id] = transactions.settle(id, found.stored.revision, next).transaction
        return next
    }

    private fun List<TransactionEntry>.settlementOf(id: TransactionId): Settlement? = asSequence()
        .filterIsInstance<TransactionEntry.Readable>()
        .map { it.stored.transaction }
        .firstOrNull { it.id == id }
        ?.settlement

    private suspend fun <T : ViewModel> model(create: () -> T): T = onMain { create().also { models += it } }

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun <T : Any> await(read: () -> T?): T {
        while (true) {
            onMain(read)?.let { return it }
            delay(5)
        }
    }

    private inline fun <T> timed(what: String, block: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        return block().also { report(what, start) }
    }

    private fun report(what: String, start: Long) {
        Log.i(TAG, "$what: ${SystemClock.elapsedRealtime() - start} ms")
    }
}
