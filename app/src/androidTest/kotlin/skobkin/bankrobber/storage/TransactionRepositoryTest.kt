package skobkin.bankrobber.storage

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.RuleViolation
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.transactions.CategoryDirection
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.MergeBlock
import skobkin.bankrobber.finance.transactions.MergeChoices
import skobkin.bankrobber.finance.transactions.MergeField
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SelectionProblem
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.TransactionViolation
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.NotificationText
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class TransactionRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-transactions-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val eventFile = File(context.noBackupFilesDir, "$name-events.db")
    private val keys = KeystoreKeySource(name)
    private val eventKeys = KeystoreKeySource("$name-events")
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val opened = mutableListOf<Open>()

    private var clock = 1_000_000L
    private var fault = Fault.NONE

    private val institution = InstitutionId.random()
    private val amd = CurrencyId.random()
    private val rub = CurrencyId.random()
    private val kzt = CurrencyId.random()
    private val coin = CurrencyId.random()
    private val drams = AccountId.random()
    private val rubles = AccountId.random()
    private val moreRubles = AccountId.random()
    private val tenge = AccountId.random()
    private val coins = AccountId.random()
    private val card = CardId.random()

    /** What a commit does besides, or instead of, committing. */
    private enum class Fault { NONE, FAILS_AFTERWARDS, FAILS_INSTEAD }

    private class Open(
        val store: FinanceStore,
        val finance: SqliteFinanceRepository,
        val transactions: SqliteTransactionRepository,
    )

    @After
    fun cleanUp() {
        runBlocking { opened.forEach { it.store.close() } }
        scope.cancel()
        SQLiteDatabase.deleteDatabase(file)
        SQLiteDatabase.deleteDatabase(eventFile)
        keys.delete()
        eventKeys.delete()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(120_000) { block() } }

    private fun open(source: KeySource = keys): Open {
        val store = FinanceStore(context, file, source, Dispatchers.IO)
        val transactions = SqliteTransactionRepository(store, { clock }) { db, write ->
            if (fault != Fault.FAILS_INSTEAD) store.transaction(db, write)
            if (fault != Fault.NONE) throw SQLiteDiskIOException("commit")
        }
        return Open(store, SqliteFinanceRepository(store, events = null), transactions).also { opened += it }
    }

    private fun sample(catalog: FinanceCatalog) = catalog
        .addInstitution(institution, "Example Bank", null)
        .useTemplate(checkNotNull(IsoCurrencies.find("AMD")), amd)
        .useTemplate(checkNotNull(IsoCurrencies.find("RUB")), rub)
        .useTemplate(checkNotNull(IsoCurrencies.find("KZT")), kzt)
        .addCustomCurrency(coin, CurrencyDetails("ZZPRIVATECOINXYZ", "Private coin", null, 0))
        .addAccount(drams, institution, AccountDetails("Drams", amd))
        .addAccount(rubles, institution, AccountDetails("Rubles", rub))
        .addAccount(moreRubles, institution, AccountDetails("More rubles", rub))
        .addAccount(tenge, institution, AccountDetails("Tenge", kzt))
        .addAccount(coins, institution, AccountDetails("Coins", coin))
        .addCard(card, institution, CardDetails("Card", accountIds = setOf(rubles)))

    private suspend fun stocked(source: KeySource = keys) = open(source).also { it.finance.update(::sample) }

    private fun money(amount: String?, currency: CurrencyId?) = PartialMoney(amount?.let(::BigDecimal), currency)

    private fun side(account: AccountId?, amount: String?, currency: CurrencyId?, card: CardId? = null) =
        Side(account, card, money(amount, currency))

    private fun at(at: Long, offset: Int = 14_400) = Occurrence(at, offset, null)

    private fun expense(
        amount: String = "500",
        account: AccountId? = rubles,
        currency: CurrencyId? = rub,
        occurrence: Occurrence? = at(1_780_000_000_000),
        merchant: String? = null,
        card: CardId? = null,
        id: TransactionId = TransactionId.random(),
    ) = Transaction(
        id = id,
        type = TransactionType.EXPENSE,
        occurrence = occurrence,
        createdAt = 0,
        editedAt = 0,
        review = Review.DRAFT,
        primary = side(account, amount, currency, card),
        merchant = merchant,
    )

    private fun income(amount: String = "500", account: AccountId? = moreRubles, currency: CurrencyId? = rub) =
        expense(amount, account, currency).copy(type = TransactionType.INCOME)

    private fun transfer(paying: Side, receiving: Side, original: PartialMoney = PartialMoney.NONE) =
        expense().copy(type = TransactionType.TRANSFER, primary = paying, destination = receiving, original = original)

    private suspend fun Open.add(
        transaction: Transaction,
        saveAs: SaveAs = SaveAs.KEEP,
        events: Set<String> = emptySet(),
        relations: Set<Relation> = emptySet(),
    ): StoredTransaction {
        // Beside whatever rests on the event already.
        val evidence = events.map { event -> NewEvidence(event, transactions.ofEvent(event).map { it.id }.toSet()) }
        return transactions.save(TransactionEdit(transaction, null, saveAs, evidence.toSet(), relations))
    }

    private fun evidence(vararg events: String) = events.map { NewEvidence(it, emptySet()) }.toSet()

    /** A new transaction from the event, with what was seen beside it. */
    private suspend fun Open.guarded(
        event: String,
        seen: List<TransactionId> = emptyList(),
        saveAs: SaveAs = SaveAs.KEEP,
    ) = transactions.save(
        TransactionEdit(expense(), null, saveAs, setOf(NewEvidence(event, seen.map { it.value }.toSet()))),
    )

    private suspend fun Open.assertTaken(links: Set<String>, event: String, seen: List<TransactionId> = emptyList()) {
        val before = rows()
        val signal = transactions.changes.value
        val refused = failure<EventTakenException> { guarded(event, seen) }
        assertEquals(links, refused.links)
        assertEquals(event, refused.eventId)
        assertTrue(links.none { it in refused.message.orEmpty() } && event !in refused.message.orEmpty())
        assertEquals(before, rows())
        assertEquals(signal, transactions.changes.value)
    }

    private suspend fun Open.change(
        stored: StoredTransaction,
        saveAs: SaveAs = SaveAs.KEEP,
        change: Transaction.() -> Transaction,
    ) = transactions.save(TransactionEdit(stored.transaction.change(), stored.revision, saveAs))

    private suspend fun Open.found(id: TransactionId) = transactions.find(id) as TransactionLookup.Found

    private suspend fun Open.source(id: TransactionId) = found(id).let {
        MergeSource(id, it.stored.revision, it.events, it.relations)
    }

    private suspend fun Open.request(
        survivor: TransactionId,
        absorbed: TransactionId,
        approve: Boolean = false,
        choices: MergeChoices = MergeChoices(MergeField.entries.associateWith { Pick.FIRST }, true),
    ) = MergeRequest(source(survivor), source(absorbed), choices, approve)

    private suspend fun Open.entries(
        query: TransactionQuery = TransactionQuery(),
        limit: Int = 50,
    ): List<TransactionEntry> {
        return walk(query, limit).first
    }

    /** All pages: the entries, and how many rows were skipped. A cursor that stands still fails. */
    private suspend fun Open.walk(query: TransactionQuery, limit: Int): Pair<List<TransactionEntry>, Int> {
        val all = mutableListOf<TransactionEntry>()
        var after: Cursor? = null
        var skipped = 0
        repeat(1_000) {
            val page = transactions.page(query, after, limit)
            assertTrue(page.entries.size <= limit)
            all += page.entries
            skipped += page.skipped
            after = page.next ?: return all to skipped
        }
        throw AssertionError("the pages do not end")
    }

    /** A recorded event is known by a UUID; [name] stands for one. */
    private fun eventId(name: String) = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

    private val TransactionEntry.id: String
        get() = when (this) {
            is TransactionEntry.Readable -> stored.transaction.id.value
            is TransactionEntry.Unreadable -> id
        }

    private fun <T> database(block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    private fun sql(statement: String, vararg arguments: Any) =
        database { it.execSQL(statement, arguments) }

    /** Every row of every table, byte by byte. */
    private fun rows(): List<String> = database { db ->
        TABLES.flatMap { table ->
            db.rawQuery("SELECT ${columns(table)} FROM $table ORDER BY 1, 2", null).use {
                buildList {
                    while (it.moveToNext()) {
                        add(
                            (0 until it.columnCount).joinToString("|", "$table:") { column ->
                                if (it.getType(column) == android.database.Cursor.FIELD_TYPE_BLOB) {
                                    it.getBlob(column).contentToString()
                                } else {
                                    it.getString(column) ?: "NULL"
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    /** A payload that is too large for a cursor shows as its length. */
    private fun columns(table: String) = if (table != "transactions") {
        "*"
    } else {
        "id, revision, review, day, occurred_at, account_id, currency_id, card_id, to_account_id, " +
            "to_currency_id, to_card_id, original_currency_id, " +
            "CASE WHEN length(payload) > 1000000 THEN length(payload) ELSE payload END"
    }

    /** Puts [json] where the payload of a transaction was, sealed as the repository would. */
    private fun reseal(id: TransactionId, json: String) {
        val payload = RecordCipher(keys.find()!!).encrypt(json.toByteArray(), RecordPurpose.TRANSACTION, id.value)
        sql("UPDATE transactions SET payload = ? WHERE id = ?", payload, id.value)
    }

    private fun damage(id: TransactionId) = sql("UPDATE transactions SET payload = x'00' WHERE id = ?", id.value)

    /** The app cannot write such a kind, but storage can turn one into it. */
    private fun damage(relation: Relation) = database {
        it.execSQL("PRAGMA ignore_check_constraints = 1")
        val pair = arrayOf(relation.from.value, relation.to.value)
        it.execSQL("UPDATE transaction_relations SET kind = 'FEF' WHERE from_id = ? AND to_id = ?", pair)
    }

    private inline fun <reified E : Exception> failure(block: () -> Unit): E {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("$error", error is E)
        return error as E
    }

    private inline fun violation(block: () -> Unit) = failure<TransactionRefused>(block).violation

    // Opening, saving and the revision.

    @Test
    fun buildingAndCountingLinksOpenNothing() = test {
        val app = open()
        assertNull(app.transactions.linkCount(eventId("event")))
        assertNull(app.transactions.linkedEvents())
        assertTrue("nothing was opened", !file.exists())
        assertEquals(FinanceState.Loading, app.finance.state.value)

        app.transactions.counts()
        assertEquals(0, app.transactions.linkCount(eventId("event")))
        assertEquals(0, app.transactions.linkedEvents())
    }

    @Test
    fun countingLinksStopsWaitingWhenTheCallerGivesUp() = test {
        val app = stocked()
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = scope.launch {
            app.store.locked {
                held.complete(Unit)
                // Far longer than the callers wait, unless they are through first.
                withTimeoutOrNull(5_000) { release.await() }
            }
        }
        held.await()
        for (count in listOf<suspend () -> Int?>(
            { app.transactions.linkCount(eventId("event")) },
            { app.transactions.linkedEvents() },
        )) {
            val started = SystemClock.elapsedRealtime()
            // Giving up is not the answer "not known".
            val outcome = runCatching { withTimeout(300) { count() } }
            assertTrue("$outcome", outcome.exceptionOrNull() is TimeoutCancellationException)
            val waited = SystemClock.elapsedRealtime() - started
            assertTrue("waited $waited ms", waited < 2_000)
        }
        release.complete(Unit)
        holder.join()
        assertEquals(0, app.transactions.linkCount(eventId("event")))
        assertEquals(0, app.transactions.linkedEvents())
        app.add(expense())
    }

    @Test
    fun aSavedTransactionSurvivesReopeningWithTheTimesOfTheStore() = test {
        val app = stocked()
        val drafted = expense(merchant = "  Example Market ").copy(
            createdAt = 5,
            editedAt = 6,
            review = Review.APPROVED,
            description = "half \uD83D",
            mergedFrom = setOf(TransactionId.random()),
            category = LookupRef("source", LookupKind.CATEGORY, "owner", "c01", "Groceries", CategoryDirection.EXPENSE),
        )
        val stored = app.add(drafted)
        val expected = drafted.copy(
            createdAt = clock,
            editedAt = clock,
            review = Review.DRAFT,
            merchant = "Example Market",
            mergedFrom = emptySet(),
        )
        assertEquals(StoredTransaction(expected, 1), stored)
        app.store.close()
        assertEquals(stored, open().found(drafted.id).stored)
    }

    @Test
    fun anUpdateTakesCreationTimeProvenanceAndReviewFromTheStore() = test {
        val app = stocked()
        val stored = app.add(expense(), SaveAs.NEEDS_REVIEW)
        clock += 10
        val updated = app.change(stored) {
            copy(
                merchant = "Later",
                createdAt = 5,
                editedAt = 6,
                mergedFrom = setOf(TransactionId.random()),
                review = Review.APPROVED,
            )
        }
        val expected = stored.transaction.copy(merchant = "Later", editedAt = clock)
        assertEquals(StoredTransaction(expected, 2), updated)
        assertEquals(updated, app.found(expected.id).stored)
    }

    @Test
    fun aNewTransactionUnderAKnownIdIsStale() = test {
        val app = stocked()
        val stored = app.add(expense())
        val before = rows()
        failure<StaleTransactionException> { app.add(stored.transaction.copy(merchant = "Other")) }
        failure<StaleTransactionException> { app.add(stored.transaction) }
        assertEquals(before, rows())
    }

    @Test
    fun aSaveOnAnOldRevisionIsStaleAndChangesNothing() = test {
        val app = stocked()
        val first = app.add(expense())
        clock += 10
        val second = app.change(first) { copy(merchant = "First") }
        assertEquals(2, second.revision)
        assertEquals(first.transaction.createdAt, second.transaction.createdAt)
        assertEquals(clock, second.transaction.editedAt)
        val before = rows()
        failure<StaleTransactionException> { app.change(first) { copy(merchant = "Second") } }
        failure<StaleTransactionException> { app.transactions.review(first.transaction.id, 1, SaveAs.APPROVED) }
        failure<StaleTransactionException> {
            app.transactions.settle(first.transaction.id, 1, Settlement.SETTLED)
        }
        failure<StaleTransactionException> { app.transactions.delete(first.transaction.id, 1) }
        assertEquals(before, rows())
    }

    @Test
    fun aSaveThatChangesNothingKeepsRevisionAndEditTime() = test {
        val app = stocked()
        val other = app.add(expense())
        val id = TransactionId.random()
        val relations = setOf(Relation.of(id, other.transaction.id, RelationKind.FEE))
        val stored = app.add(expense(id = id), events = setOf(eventId("e1")), relations = relations)
        val before = rows()
        val signal = app.transactions.changes.value
        clock += 10
        val again = app.transactions.save(
            TransactionEdit(
                stored.transaction.copy(merchant = "  "),
                1,
                SaveAs.KEEP,
                evidence(eventId("e1")),
                relations,
            ),
        )
        assertEquals(stored, again)
        assertEquals(before, rows())
        assertEquals(signal, app.transactions.changes.value)

        val more = TransactionEdit(stored.transaction, 1, SaveAs.KEEP, evidence(eventId("e2")))
        val linked = app.transactions.save(more)
        assertEquals("a new link is a change", 2, linked.revision)
        assertEquals(setOf(eventId("e1"), eventId("e2")), app.found(id).events)
    }

    @Test
    fun saveAfterDeleteSaysThatItIsGone() = test {
        val app = stocked()
        val stored = app.add(expense())
        val id = stored.transaction.id
        val other = app.add(expense()).transaction.id
        app.transactions.delete(id, 1)
        assertEquals(TransactionLookup.Missing, app.transactions.find(id))
        val before = rows()
        failure<TransactionGoneException> { app.change(stored) { copy(merchant = "Late") } }
        failure<TransactionGoneException> { app.transactions.review(id, 1, SaveAs.APPROVED) }
        failure<TransactionGoneException> { app.transactions.delete(id, 1) }
        failure<TransactionGoneException> { app.transactions.link(id, eventId("e")) }
        failure<TransactionGoneException> { app.transactions.unlink(id, eventId("e")) }
        for (relation in listOf(Relation.of(id, other, RelationKind.FEE), Relation.of(other, id, RelationKind.FEE))) {
            val gone = listOf<suspend () -> Unit>(
                { app.transactions.relate(relation) },
                { app.transactions.unrelate(relation) },
            )
            for (call in gone) assertEquals(id, failure<TransactionGoneException> { call() }.id)
        }
        val request = MergeRequest(
            app.source(other),
            MergeSource(id, 1, emptySet(), emptySet()),
            MergeChoices(emptyMap(), false),
            false,
        )
        assertEquals(id, failure<TransactionGoneException> { app.transactions.merge(request) }.id)
        val new = TransactionId.random()
        val related = setOf(Relation.of(new, id, RelationKind.FEE))
        assertEquals(id, failure<TransactionGoneException> { app.add(expense(id = new), relations = related) }.id)
        assertEquals(before, rows())
    }

    @Test
    fun twoApprovalsAtOnceApproveOnce() = test {
        val app = stocked()
        val stored = app.add(expense(), SaveAs.NEEDS_REVIEW)
        val outcomes = coroutineScope {
            List(2) {
                async(Dispatchers.Default) {
                    runCatching { app.transactions.review(stored.transaction.id, 1, SaveAs.APPROVED) }
                }
            }.awaitAll()
        }
        assertEquals(1, outcomes.count { it.isSuccess })
        assertTrue(outcomes.single { it.isFailure }.exceptionOrNull() is StaleTransactionException)
        val after = app.found(stored.transaction.id).stored
        assertEquals(2L to Review.APPROVED, after.revision to after.transaction.review)
    }

    // The scenarios of the specification.

    @Test
    fun aForeignPurchaseIsCorrectedAndSettledWithoutLosingTheOriginalAmount() = test {
        val app = stocked()
        val purchase = expense("10072.38", tenge, kzt)
            .copy(original = money("7620", amd), settlement = Settlement.PENDING)
        val approved = app.add(purchase, SaveAs.APPROVED)
        assertEquals(Review.APPROVED, approved.transaction.review)

        assertEquals(
            TransactionViolation.ApprovalNeedsChoice,
            violation { app.change(approved) { copy(primary = side(tenge, "10080.01", kzt)) } },
        )
        val corrected = app.change(approved, SaveAs.APPROVED) { copy(primary = side(tenge, "10080.01", kzt)) }
        val settled = app.transactions.settle(purchase.id, corrected.revision, Settlement.SETTLED)

        val after = app.found(purchase.id).stored
        assertEquals(settled, after)
        assertEquals(money("7620", amd), after.transaction.original)
        assertEquals(money("10080.01", kzt), after.transaction.primary.money)
        assertEquals(Settlement.SETTLED to Review.APPROVED, after.transaction.settlement to after.transaction.review)
        assertEquals(1, app.entries().size)
    }

    @Test
    fun aCreditWithoutAnAccountIsReviewedAndThenApproved() = test {
        val app = stocked()
        val credit = income("2103.10", account = null)
        val saved = app.add(credit, SaveAs.NEEDS_REVIEW)
        val refused = violation { app.transactions.review(credit.id, saved.revision, SaveAs.APPROVED) }
        assertEquals(
            TransactionViolation.NotApprovable(listOf(Issue.MissingAccount(SideRole.PRIMARY))),
            refused,
        )
        val approved = app.change(saved, SaveAs.APPROVED) { copy(primary = side(rubles, "2103.1", rub)) }
        assertEquals(Review.APPROVED, approved.transaction.review)
    }

    @Test
    fun equalWithdrawalsStayIndependent() = test {
        val app = stocked()
        val pairs = List(2) {
            val withdrawal = app.add(expense("20000", drams, amd)).transaction.id
            val fee = app.add(expense("500", drams, amd)).transaction.id
            app.transactions.relate(Relation.of(fee, withdrawal, RelationKind.FEE))
            withdrawal to fee
        }
        assertEquals(4, app.entries().size)
        val (first, second) = pairs
        app.transactions.delete(first.first, 1)
        val kept = Relation.of(second.second, second.first, RelationKind.FEE)
        assertEquals(setOf(kept), app.found(second.first).relations)
        assertEquals(emptySet<Relation>(), app.found(first.second).relations)
        assertEquals(3, app.entries().size)
    }

    // What is refused.

    @Test
    fun aRefusedSaveWritesNothing() = test {
        val app = stocked()
        app.finance.update { it.setAccountArchived(tenge, true) }
        val before = rows()
        val archived = failure<SelectionRefused> { app.add(expense("1", tenge, kzt)) }
        assertEquals(listOf(SelectionProblem.AccountArchived(SideRole.PRIMARY)), archived.problems)
        val unlinked = failure<SelectionRefused> { app.add(expense("1", drams, amd, card = card)) }
        assertEquals(listOf(SelectionProblem.CardNotLinked(SideRole.PRIMARY, drams, card)), unlinked.problems)
        assertEquals(
            TransactionViolation.AccountCurrencyMismatch(SideRole.PRIMARY),
            violation { app.add(expense("1", rubles, amd)) },
        )
        assertEquals(
            TransactionViolation.CurrencyMissing(skobkin.bankrobber.finance.transactions.AmountSlot.PRIMARY),
            violation { app.add(expense("1", null, CurrencyId.random())) },
        )
        violation { app.add(expense("-1")) }
        violation { app.add(expense(account = null), SaveAs.APPROVED) }
        assertEquals(before, rows())
    }

    @Test
    fun whatATransactionHasAlreadyStaysAfterArchivingAndRelinking() = test {
        val app = stocked()
        val stored = app.add(expense(card = card), SaveAs.APPROVED)
        app.finance.update {
            it.editCard(card, CardDetails("Card", accountIds = setOf(drams))).setAccountArchived(rubles, true)
        }
        val edited = app.change(stored) { copy(merchant = "Later") }
        assertEquals(stored.transaction.primary, edited.transaction.primary)
        assertEquals(Review.APPROVED, edited.transaction.review)
        failure<SelectionRefused> { app.add(expense(card = card)) }
        // The relinked card on the account of the other currency is a new transaction of its own.
        app.add(expense("10", drams, amd, card = card), SaveAs.APPROVED)
        assertEquals(stored.transaction.primary, app.found(stored.transaction.id).stored.transaction.primary)
    }

    /** An archived account and a card that has been unlinked from it since. */
    private suspend fun Open.retire(accounts: List<AccountId>) = finance.update { catalog ->
        accounts.fold(catalog.editCard(card, CardDetails("Card"))) { next, id -> next.setAccountArchived(id, true) }
    }

    @Test
    fun aSideMovesToTheDestinationWithWhatItHadBefore() = test {
        val app = stocked()
        val stored = app.add(income(account = rubles).let { it.copy(primary = it.primary.copy(cardId = card)) })
        app.retire(listOf(rubles))
        val moved = app.change(stored) {
            copy(type = TransactionType.TRANSFER, primary = Side.EMPTY, destination = primary)
        }
        assertEquals(stored.transaction.primary, moved.transaction.destination)
        failure<SelectionRefused> {
            app.change(moved) { copy(destination = destination.copy(accountId = drams, money = money("1", amd))) }
        }
    }

    @Test
    fun sidesThatCouldNotBeChosenAgainCanStillBeMerged() = test {
        for (fromIncome in listOf(false, true)) {
            val app = stocked()
            app.finance.update { it.editCard(card, CardDetails("Card", accountIds = setOf(rubles, moreRubles))) }
            val out = app.add(expense(card = card)).transaction.id
            val into = app.add(income().let { it.copy(primary = it.primary.copy(cardId = card)) }).transaction.id
            app.retire(listOf(rubles, moreRubles))
            val request = if (fromIncome) app.request(into, out) else app.request(out, into)
            val merged = app.transactions.merge(request).transaction
            assertEquals(card to card, merged.primary.cardId to merged.destination.cardId)
            app.finance.reset()
            app.store.close()
        }
    }

    @Test
    fun theLargestAmountComesBackUnchanged() = test {
        val app = stocked()
        val amount = "1234567890123456789012345678901234567890.123456789012345678901234567891"
        val id = app.add(expense(amount)).transaction.id
        app.store.close()
        val reopened = open()
        val edited = reopened.change(reopened.found(id).stored) { copy(description = "Later") }
        assertEquals(BigDecimal(amount), edited.transaction.primary.money.amount)
    }

    @Test
    fun aReadOnlyCatalogStillShowsTransactionsButChangesNone() = test {
        val app = stocked()
        val stored = app.add(expense(), events = setOf(eventId("e")))
        val other = app.add(income()).transaction.id
        val id = stored.transaction.id
        val request = app.request(id, other)
        sql("UPDATE cards SET payload = x'00'")
        app.finance.retry()
        assertTrue((app.finance.state.value as FinanceState.Ready).readOnly)
        val before = rows()

        assertEquals(2, app.entries().size)
        assertEquals(stored, app.found(id).stored)
        assertEquals(1, app.transactions.linkCount(eventId("e")))
        val relation = Relation.of(id, other, RelationKind.RELATED)
        val changes = listOf<suspend () -> Unit>(
            { app.add(expense()) },
            { app.change(stored) { copy(merchant = "x") } },
            { app.transactions.review(id, 1, SaveAs.APPROVED) },
            { app.transactions.settle(id, 1, Settlement.SETTLED) },
            { app.transactions.link(id, eventId("f")) },
            { app.transactions.unlink(id, eventId("e")) },
            { app.transactions.relate(relation) },
            { app.transactions.unrelate(relation) },
            { app.transactions.replaceRelation(relation, Relation.of(id, other, RelationKind.FEE)) },
            { app.transactions.merge(request) },
            { app.transactions.delete(id, 1) },
        )
        for (change in changes) failure<ReadOnlyCatalogException> { change() }
        assertEquals(before, rows())
    }

    // A second transaction for a notification is never stored unnoticed.

    @Test
    fun aNewTransactionNeedsTheExactLinksOfItsEventToBeConfirmed() = test {
        val app = stocked()
        val event = eventId("e")
        val first = app.guarded(event).transaction.id
        app.assertTaken(setOf(first.value), event)
        app.assertTaken(setOf(first.value), event, listOf(TransactionId.random()))
        app.assertTaken(setOf(first.value), event, listOf(first, TransactionId.random()))

        // A purchase and a separate fee may share the notification.
        val fee = app.guarded(event, listOf(first)).transaction.id
        assertEquals(2, app.transactions.linkCount(event))
        // One link more than was seen.
        app.assertTaken(setOf(first.value, fee.value), event, listOf(first))
        app.guarded(event, listOf(first, fee))
    }

    @Test
    fun draftsIgnoredAndUnreadableTransactionsCountAsLinks() = test {
        val app = stocked()
        val event = eventId("e")
        val draft = app.guarded(event, saveAs = SaveAs.DRAFT).transaction.id
        app.assertTaken(setOf(draft.value), event)
        val ignored = app.guarded(event, listOf(draft), saveAs = SaveAs.IGNORED).transaction.id
        app.assertTaken(setOf(draft.value, ignored.value), event, listOf(draft))

        damage(ignored)
        app.assertTaken(setOf(draft.value, ignored.value), event, listOf(draft))
        app.guarded(event, listOf(draft, ignored))
    }

    @Test
    fun anotherTransactionAfterAMergeAsksAgain() = test {
        val app = stocked()
        val event = eventId("e")
        val kept = app.add(income()).transaction.id
        val absorbed = app.guarded(event).transaction.id
        app.transactions.merge(app.request(kept, absorbed))
        app.assertTaken(setOf(kept.value), event, listOf(absorbed))
    }

    @Test
    fun aConfirmedLinkThatIsGoneWithNoneLeftNeedsNoConfirmation() = test {
        val app = stocked()
        val event = eventId("e")
        val first = app.guarded(event)
        app.transactions.delete(first.transaction.id, 1)
        app.guarded(event, listOf(first.transaction.id))
        assertEquals(1, app.transactions.linkCount(event))
    }

    @Test
    fun aLinkWithADamagedIdCountsUnderTheStandInOfTheList() = test {
        val app = stocked()
        val event = eventId("e")
        val damaged = app.guarded(event).transaction.id
        sql("UPDATE transaction_events SET transaction_id = x'61ff' WHERE transaction_id = ?", damaged.value)
        sql("UPDATE transactions SET id = x'61ff' WHERE id = ?", damaged.value)
        val listed = app.transactions.ofEvent(event).map { it.id }.toSet()

        val refused = failure<EventTakenException> { app.guarded(event) }

        assertEquals(listed, refused.links)
        assertFalse(isUuid(refused.links.single()))

        // A link that leads to nothing is in no list, and counts all the same.
        sql("DELETE FROM transactions WHERE id = x'61ff'")
        assertEquals(emptyList<TransactionEntry>(), app.transactions.ofEvent(event))
        val orphan = failure<EventTakenException> { app.guarded(event) }.links
        assertEquals(1, orphan.size)
        app.transactions.save(TransactionEdit(expense(), null, SaveAs.KEEP, setOf(NewEvidence(event, orphan))))
    }

    @Test
    fun aNotificationIsNamedOnceInAnEdit() = test {
        val app = stocked()
        val event = eventId("e")
        val twice = setOf(NewEvidence(event, emptySet()), NewEvidence(event, setOf(event)))

        val edit = TransactionEdit(expense(), null, SaveAs.KEEP, twice)
        failure<IllegalArgumentException> { app.transactions.save(edit) }

        assertEquals(0, app.transactions.linkCount(event))
    }

    @Test
    fun anOwnIdThatExistsWinsOverATakenEvent() = test {
        val app = stocked()
        val event = eventId("e")
        val edit = TransactionEdit(expense(), null, SaveAs.KEEP, setOf(NewEvidence(event, emptySet())))
        app.transactions.save(edit)
        val before = rows()

        failure<StaleTransactionException> { app.transactions.save(edit) }

        assertEquals(before, rows())
    }

    @Test
    fun aGuardedSaveWhoseFailedCommitArrivedIsASuccess() = test {
        val app = stocked()
        val event = eventId("e")
        fault = Fault.FAILS_AFTERWARDS

        val stored = app.guarded(event)

        assertEquals(setOf(event), app.found(stored.transaction.id).events)
    }

    @Test
    fun linkingAndSavingWhatExistsAskNothing() = test {
        val app = stocked()
        val event = eventId("e")
        app.guarded(event)
        val other = app.add(expense())
        app.transactions.link(other.transaction.id, event)
        app.transactions.save(
            TransactionEdit(
                other.transaction.copy(merchant = "x"),
                other.revision,
                SaveAs.KEEP,
                setOf(NewEvidence(event, emptySet())),
            ),
        )
        assertEquals(2, app.transactions.linkCount(event))
    }

    // Links and relations.

    @Test
    fun linksAreASetThatDoesNotTouchTheRecord() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(expense()).transaction.id
        app.transactions.link(first, eventId("e1"))
        app.transactions.link(second, eventId("e1"))
        app.transactions.link(second, eventId("e2"))
        val before = rows()
        val signal = app.transactions.changes.value
        app.transactions.link(first, eventId("e1"))
        app.transactions.unlink(first, eventId("e2"))
        assertEquals(before, rows())
        assertEquals(signal, app.transactions.changes.value)

        assertEquals(2, app.transactions.linkCount(eventId("e1")))
        assertEquals(2, app.transactions.linkedEvents())
        val linked = app.transactions.ofEvent(eventId("e1")).map { it.id }
        assertEquals(setOf(first.value, second.value), linked.toSet())
        assertEquals(1L, app.found(first).stored.revision)

        app.transactions.unlink(second, eventId("e1"))
        assertEquals(listOf(first.value), app.transactions.ofEvent(eventId("e1")).map { it.id })
        app.transactions.delete(second, 1)
        assertEquals(1, app.transactions.linkedEvents())
        assertEquals(0, app.transactions.linkCount(eventId("e2")))
    }

    @Test
    fun onlyAUuidGoesIntoTheClearColumnOfEvents() = test {
        val app = stocked()
        val stored = app.add(expense())
        val id = stored.transaction.id
        val before = rows()
        for (other in listOf("", "Example Market", eventId("e").uppercase(), eventId("e") + " ")) {
            failure<IllegalArgumentException> { app.transactions.link(id, other) }
            failure<IllegalArgumentException> { app.add(expense(), events = setOf(eventId("e"), other)) }
            failure<IllegalArgumentException> {
                app.transactions.save(TransactionEdit(stored.transaction, 1, SaveAs.KEEP, evidence(other)))
            }
        }
        assertEquals(before, rows())
    }

    @Test
    fun aPairHasOneRelationAndAnotherOneIsRefused() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(expense()).transaction.id
        val fee = Relation.of(first, second, RelationKind.FEE)
        app.transactions.relate(fee)
        val before = rows()
        app.transactions.relate(fee)
        for (other in listOf(
            Relation.of(second, first, RelationKind.FEE),
            Relation.of(first, second, RelationKind.REFUND),
            Relation.of(second, first, RelationKind.RELATED),
        )) {
            assertEquals(fee, failure<RelationConflictException> { app.transactions.relate(other) }.existing)
        }
        // Only what was shown is removed.
        app.transactions.unrelate(Relation.of(first, second, RelationKind.REFUND))
        assertEquals(before, rows())
        assertEquals(setOf(fee), app.found(first).relations)
        assertEquals(setOf(fee), app.found(second).relations)
        assertEquals(1L, app.found(second).stored.revision)

        app.transactions.unrelate(fee)
        assertEquals(emptySet<Relation>(), app.found(first).relations)
        app.transactions.relate(Relation.of(first, second, RelationKind.RELATED))
        val symmetric = rows()
        app.transactions.relate(Relation.of(second, first, RelationKind.RELATED))
        assertEquals(symmetric, rows())
    }

    @Test
    fun aRelationIsReplacedByAnotherOneOfThePair() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(income()).transaction.id
        val fee = Relation.of(first, second, RelationKind.FEE)
        app.transactions.relate(fee)
        val before = app.found(first).stored
        var signal = app.transactions.changes.value

        // Another kind, the other direction, and the kind that has none.
        val others = listOf(
            Relation.of(second, first, RelationKind.REFUND),
            Relation.of(first, second, RelationKind.REFUND),
            Relation.of(first, second, RelationKind.RELATED),
            fee,
        )
        var current = fee
        for (next in others) {
            app.transactions.replaceRelation(current, next)
            current = next
            assertEquals(setOf(next), app.found(first).relations)
            assertEquals(setOf(next), app.found(second).relations)
            assertNotEquals(signal, app.transactions.changes.value)
            signal = app.transactions.changes.value
        }
        // Neither entry is touched.
        assertEquals(before, app.found(first).stored)
    }

    @Test
    fun aRelationThatChangedMeanwhileIsNotReplaced() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(expense()).transaction.id
        val third = app.add(expense()).transaction.id
        val shown = Relation.of(first, second, RelationKind.FEE)
        val wanted = Relation.of(first, second, RelationKind.REVERSAL)
        app.transactions.relate(Relation.of(first, second, RelationKind.REFUND))
        var before = rows()
        failure<StaleRelationException> { app.transactions.replaceRelation(shown, wanted) }
        assertEquals(before, rows())

        app.transactions.unrelate(Relation.of(first, second, RelationKind.REFUND))
        before = rows()
        failure<StaleRelationException> { app.transactions.replaceRelation(shown, wanted) }
        failure<IllegalArgumentException> {
            app.transactions.replaceRelation(shown, Relation.of(first, third, RelationKind.FEE))
        }
        assertEquals(before, rows())

        // Already as wanted: nothing to do.
        app.transactions.relate(wanted)
        before = rows()
        val signal = app.transactions.changes.value
        app.transactions.replaceRelation(shown, wanted)
        assertEquals(before, rows())
        assertEquals(signal, app.transactions.changes.value)

        app.transactions.delete(second, 1)
        assertEquals(
            second,
            failure<TransactionGoneException> { app.transactions.replaceRelation(wanted, shown) }.id,
        )
    }

    @Test
    fun aReplacementThatFailsHalfwayKeepsTheOldRelation() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(expense()).transaction.id
        val old = Relation.of(first, second, RelationKind.FEE)
        val next = Relation.of(second, first, RelationKind.REFUND)
        app.transactions.relate(old)
        // The old one is deleted by then. Checked to stay, and replaced once nothing is in the way.
        assertFailsWhole(app, "BEFORE INSERT ON transaction_relations $abort") {
            app.transactions.replaceRelation(old, next)
        }
        assertEquals(setOf(next), app.found(first).relations)
    }

    @Test
    fun aReplacementWithAnAmbiguousCommitIsCheckedOnDisk() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(expense()).transaction.id
        val old = Relation.of(first, second, RelationKind.FEE)
        val next = Relation.of(first, second, RelationKind.REFUND)
        app.transactions.relate(old)
        fault = Fault.FAILS_INSTEAD
        failure<SQLiteDiskIOException> { app.transactions.replaceRelation(old, next) }
        assertEquals(setOf(old), app.found(first).relations)

        fault = Fault.FAILS_AFTERWARDS
        app.transactions.replaceRelation(old, next)
        assertEquals(setOf(next), app.found(first).relations)
    }

    @Test
    fun aSaveWithAConflictingOrDanglingRelationWritesNothing() = test {
        val app = stocked()
        val other = app.add(expense()).transaction.id
        val before = rows()
        val id = TransactionId.random()
        failure<RelationConflictException> {
            app.add(
                expense(id = id),
                relations = setOf(
                    Relation.of(id, other, RelationKind.FEE),
                    Relation.of(other, id, RelationKind.FEE),
                ),
            )
        }
        failure<TransactionGoneException> {
            app.add(expense(id = id), relations = setOf(Relation.of(id, TransactionId.random(), RelationKind.FEE)))
        }
        failure<IllegalArgumentException> {
            app.add(expense(id = id), relations = setOf(Relation.of(other, TransactionId.random(), RelationKind.FEE)))
        }
        assertEquals(before, rows())
    }

    @Test
    fun evidenceSurvivesWhateverHappensToTheEvents() = test {
        val events = SqliteEventRepository(context, scope, eventFile, eventKeys)
        val event = event()
        events.append(event)
        val app = stocked()
        val first = app.add(expense("1"), events = setOf(event.id)).transaction.id
        val second = app.add(expense("2"), events = setOf(event.id)).transaction.id
        assertTrue(events.find(event.id) is EventLookup.Found)

        events.delete(event.id)
        assertEquals(EventLookup.Missing, events.find(event.id))
        events.deleteAll()
        events.close()
        app.store.close()

        val reopened = open()
        assertEquals(setOf(event.id), reopened.found(first).events)
        reopened.transactions.delete(first, 1)
        assertEquals(setOf(event.id), reopened.found(second).events)
        assertEquals(1, reopened.transactions.linkCount(event.id))
    }

    @Test
    fun deletingATransactionLeavesItsSourceRecorded() = test {
        val events = SqliteEventRepository(context, scope, eventFile, eventKeys)
        val event = event()
        events.append(event)
        events.setComment(event.id, "kept")
        val app = stocked()
        val id = app.add(expense(), events = setOf(event.id)).transaction.id
        app.transactions.delete(id, 1)
        app.finance.reset()
        val found = events.find(event.id) as EventLookup.Found
        assertEquals(event to "kept", found.event.event to found.event.comment)
        events.close()
    }

    @Test
    fun eventsAreRecordedWhileFinanceIsLockedOrHasNoKey() = test {
        val app = stocked()
        app.add(expense())
        app.store.close()
        val events = SqliteEventRepository(context, scope, eventFile, eventKeys)
        val locked = event()
        database { other ->
            other.beginTransaction()
            try {
                runBlocking { events.append(locked) }
            } finally {
                other.endTransaction()
            }
        }
        keys.delete()
        val lost = open()
        failure<KeyLostException> { lost.transactions.counts() }
        val unkeyed = event()
        events.append(unkeyed)
        val recorded = events.history.first { !it.loading }.events.map { it.event.id }
        assertEquals(setOf(locked.id, unkeyed.id), recorded.toSet())
        events.close()
    }

    @Test
    fun eventsAreRecordedWhileTheFinanceFileIsCorrupt() = test {
        file.writeBytes(ByteArray(8192) { (it % 251).toByte() })
        val app = open()
        assertTrue(runCatching { app.transactions.counts() }.isFailure)
        val events = SqliteEventRepository(context, scope, eventFile, eventKeys)
        val event = event()
        events.append(event)
        assertEquals(listOf(event), events.history.first { !it.loading }.events.map { it.event })
        assertNull(events.status.value.problem)
        events.close()
    }

    // Rows that cannot be read.

    @Test
    fun aDamagedReviewStateHidesOnlyItsOwnRow() = test {
        val app = stocked()
        val ids = List(3) { app.add(expense(occurrence = at(it * 1_000L))).transaction.id }
        app.store.close()
        // An UPDATE would move the index entry; damage leaves it between the others of its state.
        // In the row the state follows the ID, in the index it precedes the times and the ID.
        val id = ids[1].value
        val state = Regex("(?<=$id)DRAFT|DRAFT(?=.{0,16}$id)", RegexOption.DOT_MATCHES_ALL)
        file.writeText(file.readText(Charsets.ISO_8859_1).replace(state, "DRAFU"), Charsets.ISO_8859_1)
        app.finance.retry()

        assertEquals(Review.entries.associateWith { if (it == Review.DRAFT) 2 else 0 }, app.transactions.counts())
        assertEquals(3, app.entries().size)
        assertEquals(TransactionLookup.Unreadable, app.transactions.find(ids[1]))
    }

    @Test
    fun aDamagedRelationIsLeftOutAndCanBeMadeAgain() = test {
        val app = stocked()
        val (first, second, third) = List(3) { app.add(expense()).transaction.id }
        val damaged = Relation.of(first, second, RelationKind.FEE)
        val sound = Relation.of(second, third, RelationKind.REFUND)
        app.transactions.relate(damaged)
        app.transactions.relate(sound)
        damage(damaged)

        assertEquals(emptySet<Relation>(), app.found(first).relations)
        assertEquals(setOf(sound), app.found(second).relations)

        // The other way round: only the pair is what the damaged row has in common with it.
        val again = Relation.of(second, first, RelationKind.REVERSAL)
        app.transactions.relate(again)
        assertEquals(setOf(again), app.found(first).relations)
        assertEquals(setOf(again, sound), app.found(second).relations)
    }

    @Test
    fun relationsThatCannotBeReadAreCountedAtBothEnds() = test {
        val app = stocked()
        val (first, second, third) = List(3) { app.add(expense()).transaction.id }
        val damaged = Relation.of(first, second, RelationKind.FEE)
        val sound = Relation.of(second, third, RelationKind.REFUND)
        app.transactions.relate(damaged)
        app.transactions.relate(sound)
        damage(damaged)

        assertEquals(1, app.found(first).unreadableRelations)
        assertEquals(1, app.found(second).unreadableRelations)
        assertEquals(setOf(sound), app.found(second).relations)
        assertEquals(0, app.found(third).unreadableRelations)

        app.transactions.relate(damaged)
        assertEquals(0, app.found(first).unreadableRelations)
        assertEquals(0, app.found(second).unreadableRelations)
        assertEquals(setOf(damaged, sound), app.found(second).relations)
    }

    @Test
    fun aRelationWithADamagedIdIsCountedAtItsSoundEnd() = test {
        val app = stocked()
        val (first, second, third) = List(3) { app.add(expense()).transaction.id }
        app.transactions.relate(Relation.of(first, second, RelationKind.FEE))
        app.transactions.relate(Relation.of(third, first, RelationKind.REFUND))
        // Only storage can do this: the keys forbid an end that is no transaction.
        database {
            it.execSQL("UPDATE transaction_relations SET to_id = 'FEF' WHERE from_id = ?", arrayOf(first.value))
            val nobody = arrayOf(TransactionId.random().value, third.value)
            it.execSQL("UPDATE transaction_relations SET from_id = ? WHERE from_id = ?", nobody)
        }

        val found = app.found(first)
        assertEquals(emptySet<Relation>(), found.relations)
        assertEquals(2, found.unreadableRelations)
        assertEquals(0, app.found(second).unreadableRelations)
        assertEquals(0, app.found(third).unreadableRelations)
    }

    @Test
    fun aTransactionWithADamagedRelationIsNotMerged() = test {
        val app = stocked()
        val (out, into) = app.pair()
        val third = app.found(into).relations.single().from
        val sound = listOf(app.request(out, into), app.request(into, out))
        damage(Relation.of(third, into, RelationKind.FEE))
        // A preview of the sound rows, and one of what can be read now, on either side.
        val requests = sound + app.request(out, into) + app.request(into, out)
        val before = rows()

        for (request in requests) {
            failure<UnreadableRelationException> { app.transactions.merge(request) }
        }

        assertEquals(before, rows())
    }

    @Test
    fun aRelationToNoTransactionKeepsAMergeFromHappening() = test {
        val app = stocked()
        val (out, into) = app.pair()
        database {
            val nobody = arrayOf(TransactionId.random().value, into.value)
            it.execSQL("UPDATE transaction_relations SET from_id = ? WHERE to_id = ?", nobody)
        }
        val before = rows()

        assertEquals(1, app.found(into).unreadableRelations)
        failure<UnreadableRelationException> { app.transactions.merge(app.request(out, into)) }
        assertEquals(before, rows())
    }

    @Test
    fun aRowThatReadsAsNullIsListedAsUnreadable() = test {
        val app = stocked()
        app.add(expense("1"))
        val kept = app.add(expense("2"))
        app.store.close()
        zeroFirstRecordHeader(file, "transactions")

        val entries = open().transactions.page(TransactionQuery(account = rubles), null, 10).entries

        assertEquals(2, entries.size)
        assertEquals(listOf(TransactionEntry.Readable(kept)), entries.filterIsInstance<TransactionEntry.Readable>())
        assertEquals(1, entries.filterIsInstance<TransactionEntry.Unreadable>().size)
    }

    @Test
    fun aBadRowHidesOnlyItselfAndIsNotEdited() = test {
        val app = stocked()
        val good = app.add(expense("1", occurrence = at(9_000_000_000_000)))
        val bad = List(6) { app.add(expense("2", occurrence = at(it * 1_000L), merchant = "Shop")).transaction }
        val (damaged, unknown, disagreeing, negative, untrimmed) = bad
        val oversized = bad[5]
        damage(damaged.id)
        fun json(transaction: Transaction) = LosslessJson.encode(Transaction.serializer(), transaction)
        reseal(unknown.id, json(unknown).replaceFirst("{", "{\"newer\":1,"))
        sql("UPDATE transactions SET currency_id = ? WHERE id = ?", amd.value, disagreeing.id.value)
        reseal(negative.id, json(negative).replace("\"2\"", "\"-2\""))
        reseal(untrimmed.id, json(untrimmed).replace("\"Shop\"", "\"Shop \""))
        sql("UPDATE transactions SET payload = zeroblob(3000000) WHERE id = ?", oversized.id.value)
        app.finance.retry()
        assertTrue("the catalog is not affected", !(app.finance.state.value as FinanceState.Ready).readOnly)

        val entries = app.entries(limit = 3)
        assertEquals(7, entries.size)
        assertEquals(TransactionEntry.Readable(good), entries.first())
        for (transaction in bad) {
            val entry = entries.single { it.id == transaction.id.value }
            assertEquals(TransactionEntry.Unreadable(transaction.id.value, transaction.sortKey), entry)
            assertEquals(TransactionLookup.Unreadable, app.transactions.find(transaction.id))
        }
        // Filters that need the payload cannot tell what such a row holds.
        assertEquals(1, app.entries(TransactionQuery(type = TransactionType.EXPENSE)).size)
        assertEquals(7, app.transactions.counts().getValue(Review.DRAFT))

        val before = rows()
        val id = damaged.id
        failure<UnreadableTransactionException> {
            app.transactions.save(TransactionEdit(damaged, 1, SaveAs.KEEP))
        }
        failure<UnreadableTransactionException> { app.transactions.review(id, 1, SaveAs.APPROVED) }
        failure<UnreadableTransactionException> { app.transactions.delete(id, 1) }
        failure<UnreadableTransactionException> {
            app.transactions.merge(
                MergeRequest(
                    MergeSource(id, 1, emptySet(), emptySet()),
                    app.source(good.transaction.id),
                    MergeChoices(emptyMap(), false),
                    false,
                ),
            )
        }
        failure<StaleTransactionException> { app.add(damaged) }
        assertEquals(before, rows())

        // Evidence and relations only need the row.
        app.transactions.link(id, eventId("e"))
        app.transactions.relate(Relation.of(id, good.transaction.id, RelationKind.FEE))
        assertEquals(listOf(id.value), app.transactions.ofEvent(eventId("e")).map { it.id })
        app.transactions.unlink(id, eventId("e"))
        app.transactions.unrelate(Relation.of(id, good.transaction.id, RelationKind.FEE))
        assertEquals(before, rows())
    }

    /** A software key that stops working while [broken]. */
    private class BreakableKey : SecretKey {
        var broken = false
        private val bytes = ByteArray(32) { it.toByte() }

        override fun getAlgorithm() = "AES"

        override fun getFormat() = "RAW"

        override fun getEncoded(): ByteArray = if (broken) ByteArray(7) else bytes.clone()
    }

    @Test
    fun anUnreadableRowStaysUnderTheFiltersOfTheClearColumnsOnly() = test {
        val app = stocked()
        val stored = app.add(expense(merchant = "Shop").copy(settlement = Settlement.SETTLED)).transaction
        damage(stored.id)
        val day = stored.sortKey.day
        val listed = listOf(TransactionEntry.Unreadable(stored.id.value, stored.sortKey))
        for (query in listOf(
            TransactionQuery(review = Review.DRAFT),
            TransactionQuery(account = rubles),
            TransactionQuery(days = day..day),
            TransactionQuery(review = Review.DRAFT, account = rubles, days = day..day),
        )) {
            assertEquals(listed, app.entries(query))
        }
        for (query in listOf(
            TransactionQuery(review = Review.APPROVED),
            TransactionQuery(account = drams),
            TransactionQuery(days = day + 1..day + 1),
            TransactionQuery(type = TransactionType.EXPENSE),
            TransactionQuery(settlement = Settlement.SETTLED),
            TransactionQuery(text = "shop"),
        )) {
            assertEquals(emptyList<TransactionEntry>(), app.entries(query))
        }
        // A filter on what is encrypted says how many it could not look into.
        assertEquals(1, app.transactions.page(TransactionQuery(text = "shop"), null, 10).skipped)
        assertEquals(1, app.transactions.page(TransactionQuery(type = TransactionType.EXPENSE), null, 10).skipped)
        assertEquals(0, app.transactions.page(TransactionQuery(account = rubles), null, 10).skipped)
        assertEquals(0, app.transactions.page(TransactionQuery(account = drams, text = "shop"), null, 10).skipped)
    }

    @Test
    fun aKeyFailureWhileReadingIsAnOutageAndNotABadRow() = test {
        val key = BreakableKey()
        val source = object : KeySource by keys {
            override fun find(): SecretKey = key
        }
        val app = stocked(source)
        val stored = app.add(expense(), events = setOf(eventId("e")))
        val id = stored.transaction.id
        val before = rows()

        val reads = listOf<suspend () -> Unit>(
            { app.transactions.page(TransactionQuery(), null, 10) },
            { app.transactions.find(id) },
            { app.transactions.ofEvent(eventId("e")) },
            { app.transactions.review(id, 1, SaveAs.APPROVED) },
            { app.transactions.delete(id, 1) },
            { app.add(expense()) },
        )
        for (read in reads) {
            key.broken = true
            failure<KeystoreUnavailableException> { read() }
            assertEquals(
                FinanceState.Unavailable(StorageProblem.KEYSTORE_UNAVAILABLE),
                app.finance.state.value,
            )
            key.broken = false
            app.finance.retry()
        }
        assertEquals(before, rows())
        assertEquals(listOf(TransactionEntry.Readable(stored)), app.entries())
    }

    /** Whoever failed to load would otherwise wake everybody else who did, without an end. */
    @Test
    fun aKeyThatFailsForOneReadTellsNobodyToLoadAgain() = test {
        val key = BreakableKey()
        var lookups = 0
        val source = object : KeySource by keys {
            // The read looks the key up once more; it is whole again when the store is looked at.
            override fun find(): SecretKey {
                if (++lookups == 2) key.broken = false
                return key
            }
        }
        val app = stocked(source)
        val stored = app.add(expense())
        val state = app.finance.state.value
        val signal = app.transactions.changes.value

        lookups = 0
        key.broken = true
        failure<KeystoreUnavailableException> { app.transactions.find(stored.transaction.id) }

        assertEquals(state, app.finance.state.value)
        assertEquals(signal, app.transactions.changes.value)
        assertEquals(stored, app.found(stored.transaction.id).stored)
    }

    @Test
    fun aDraftAloneKeepsItsKeyAndStays() = test {
        val app = open()
        app.add(expense(account = null, currency = null))
        app.store.close()
        val before = rows()
        for ((source, problem) in listOf(
            FlakyKeySource(keys).apply { missing = Int.MAX_VALUE } to StorageProblem.KEY_LOST,
            FlakyKeySource(keys).apply { failing = Int.MAX_VALUE } to StorageProblem.KEYSTORE_UNAVAILABLE,
            FlakyKeySource(keys).apply { unusable = true } to StorageProblem.KEYSTORE_UNAVAILABLE,
        )) {
            val broken = open(source)
            assertTrue(runCatching { broken.add(expense()) }.isFailure)
            assertTrue(runCatching { broken.transactions.page(TransactionQuery(), null, 10) }.isFailure)
            assertEquals(problem, (broken.finance.state.value as FinanceState.Unavailable).problem)
            assertNull(broken.transactions.linkCount(eventId("e")))
            assertEquals(0, source.created)
            broken.store.close()
            assertEquals(before, rows())
        }
        assertEquals(1, open().entries().size)
    }

    @Test
    fun aDraftAloneKeepsAKeyThatStartsFailingAfterOpening() = test {
        val key = BreakableKey()
        val source = FlakyKeySource(object : KeySource by keys {
            override fun find(): SecretKey = key
        })
        val app = open(source)
        app.add(expense(account = null, currency = null))
        val before = rows()

        key.broken = true
        failure<KeystoreUnavailableException> { app.add(expense(account = null, currency = null)) }
        assertEquals(0, source.created)
        assertEquals(before, rows())
    }

    // Failures of the storage.

    private suspend fun assertFailsWhole(app: Open, obstacle: String, change: suspend () -> Unit): Exception {
        val before = rows()
        database { db ->
            db.execSQL("CREATE TABLE used_up (n INTEGER PRIMARY KEY AUTOINCREMENT, x)")
            db.execSQL("INSERT INTO used_up VALUES (${Long.MAX_VALUE}, 0)")
            db.execSQL("CREATE TRIGGER obstacle $obstacle")
        }
        val error = failure<Exception> { change() }
        assertEquals(before, rows())
        sql("DROP TRIGGER obstacle")
        sql("DROP TABLE used_up")
        assertTrue(app.finance.state.value is FinanceState.Ready)
        change()
        assertNotEquals(before, rows())
        return error
    }

    private val abort = "BEGIN SELECT RAISE(ABORT, 'no'); END"

    /** With the highest number taken, AUTOINCREMENT fails like a full disk, and SQLite rolls back by itself. */
    private val full = "BEGIN INSERT INTO used_up (x) VALUES (0); END"

    @Test
    fun aSaveThatFailsHalfwayLeavesEverythingAsItWas() = test {
        val app = stocked()
        val stored = app.add(expense(), events = setOf(eventId("e")))
        val id = TransactionId.random()
        val relation = Relation.of(id, stored.transaction.id, RelationKind.FEE)
        assertFailsWhole(app, "BEFORE INSERT ON transaction_relations $abort") {
            app.add(expense(id = id), events = setOf(eventId("f")), relations = setOf(relation))
        }
        val disk = assertFailsWhole(app, "BEFORE INSERT ON transaction_events $full") {
            val changed = stored.transaction.copy(merchant = "x")
            app.transactions.save(TransactionEdit(changed, 1, SaveAs.KEEP, evidence(eventId("g"))))
        }
        assertTrue("$disk", disk is NotWritableException && disk.cause is SQLiteFullException)
    }

    /** A pair with evidence and a relation each, so that a merge writes to every table. */
    private suspend fun Open.pair(): Pair<TransactionId, TransactionId> {
        val third = add(expense("5")).transaction.id
        val out = add(expense(), events = setOf(eventId("out"), eventId("both"))).transaction.id
        val into = add(income(), events = setOf(eventId("into"), eventId("both"))).transaction.id
        transactions.relate(Relation.of(third, out, RelationKind.FEE))
        transactions.relate(Relation.of(third, into, RelationKind.FEE))
        return out to into
    }

    @Test
    fun aMergeThatFailsHalfwayLeavesEverythingAsItWas() = test {
        val app = stocked()
        val (out, into) = app.pair()
        val request = app.request(out, into)
        assertFailsWhole(app, "BEFORE DELETE ON transactions $abort") { app.transactions.merge(request) }
    }

    @Test
    fun aMergeOnAFullDiskLeavesEverythingAsItWas() = test {
        val app = stocked()
        val (out, into) = app.pair()
        val request = app.request(out, into)
        val disk = assertFailsWhole(app, "BEFORE DELETE ON transaction_events $full") {
            app.transactions.merge(request)
        }
        assertTrue("$disk", disk is NotWritableException && disk.cause is SQLiteFullException)
    }

    @Test
    fun aCommitThatFailedAfterReachingTheDiskCountsAsSaved() = test {
        val app = stocked()
        fault = Fault.FAILS_AFTERWARDS
        val created = app.add(expense(), events = setOf(eventId("e")))
        val id = created.transaction.id
        assertEquals(1, created.revision)
        val changed = app.change(created) { copy(merchant = "x") }
        assertEquals(2, changed.revision)
        app.transactions.link(id, eventId("f"))
        app.transactions.unlink(id, eventId("e"))
        val other = app.add(income()).transaction.id
        val relation = Relation.of(id, other, RelationKind.RELATED)
        app.transactions.relate(relation)
        app.transactions.unrelate(relation)
        val merged = app.transactions.merge(app.request(id, other))
        assertEquals(TransactionType.TRANSFER, merged.transaction.type)
        assertEquals(setOf(eventId("f")), app.found(id).events)
        app.transactions.delete(id, merged.revision)
        assertEquals(emptyList<String>(), app.entries().map { it.id })
    }

    @Test
    fun aCommitThatDidNotReachTheDiskIsReported() = test {
        val app = stocked()
        val (out, into) = app.pair()
        val stored = app.found(out).stored
        val request = app.request(out, into)
        val before = rows()
        fault = Fault.FAILS_INSTEAD
        failure<SQLiteDiskIOException> { app.add(expense()) }
        failure<SQLiteDiskIOException> { app.change(stored) { copy(merchant = "x") } }
        failure<SQLiteDiskIOException> { app.transactions.link(out, eventId("new")) }
        failure<SQLiteDiskIOException> { app.transactions.unlink(out, eventId("out")) }
        failure<SQLiteDiskIOException> { app.transactions.merge(request) }
        failure<SQLiteDiskIOException> { app.transactions.delete(out, 1) }
        assertEquals(before, rows())

        fault = Fault.NONE
        sql("CREATE TABLE parents (id INTEGER PRIMARY KEY)")
        sql("CREATE TABLE orphans (id REFERENCES parents(id) DEFERRABLE INITIALLY DEFERRED)")
        sql("CREATE TRIGGER late AFTER DELETE ON transactions BEGIN INSERT INTO orphans VALUES (1); END")
        failure<SQLiteConstraintException> { app.transactions.merge(request) }
        assertEquals(before, rows())
    }

    // Merging.

    @Test
    fun aMergeMakesOneTransferOfBothSides() = test {
        for (fromIncome in listOf(false, true)) {
            val app = stocked()
            val (out, into) = app.pair()
            val third = app.entries().map { TransactionId(it.id) }.single { it != out && it != into }
            val (survivor, absorbed) = if (fromIncome) into to out else out to into
            clock += 10
            val merged = app.transactions.merge(app.request(survivor, absorbed))

            val result = merged.transaction
            assertEquals(survivor, result.id)
            assertEquals(2L, merged.revision)
            assertEquals(TransactionType.TRANSFER, result.type)
            assertEquals(Review.NEEDS_REVIEW, result.review)
            assertEquals(side(rubles, "500", rub), result.primary)
            assertEquals(side(moreRubles, "500", rub), result.destination)
            assertEquals(setOf(absorbed), result.mergedFrom)
            assertEquals(clock, result.editedAt)
            assertEquals(TransactionLookup.Missing, app.transactions.find(absorbed))
            val found = app.found(survivor)
            assertEquals(merged, found.stored)
            assertEquals(setOf(eventId("out"), eventId("into"), eventId("both")), found.events)
            assertEquals(setOf(Relation.of(third, survivor, RelationKind.FEE)), found.relations)
            assertEquals(found.relations, app.found(third).relations)
            assertEquals(2, app.entries().size)
            app.finance.reset()
            app.store.close()
        }
    }

    @Test
    fun provenanceOfBothSidesIsKeptThroughMergesAndReopening() = test {
        val app = stocked()
        val first = app.add(expense()).transaction.id
        val second = app.add(income()).transaction.id
        val once = app.transactions.merge(app.request(first, second, approve = true))
        assertEquals(Review.APPROVED, once.transaction.review)
        // A merged transfer is made one side again and merged once more.
        val again = app.change(once, SaveAs.NEEDS_REVIEW) {
            copy(type = TransactionType.EXPENSE, destination = Side.EMPTY)
        }
        val third = app.add(income()).transaction.id
        val twice = app.transactions.merge(app.request(third, again.transaction.id))
        assertEquals(setOf(first, second), twice.transaction.mergedFrom)
        app.store.close()
        assertEquals(setOf(first, second), open().found(third).stored.transaction.mergedFrom)
    }

    @Test
    fun provenanceThatBothHistoriesShareOrThatNamesTheSurvivorIsListedOnce() = test {
        val app = stocked()
        val out = app.add(expense()).transaction
        val into = app.add(income()).transaction
        val (shared, first, second) = List(3) { TransactionId.random() }
        // Only the store writes histories, so they are put into the payloads as it would.
        fun history(transaction: Transaction, ids: Set<TransactionId>) =
            reseal(transaction.id, LosslessJson.encode(Transaction.serializer(), transaction.copy(mergedFrom = ids)))
        history(out, setOf(shared, first))
        history(into, setOf(shared, second, out.id))
        val merged = app.transactions.merge(app.request(out.id, into.id))
        assertEquals(setOf(shared, first, second, into.id), merged.transaction.mergedFrom)
        assertEquals(merged, app.found(out.id).stored)
    }

    @Test
    fun approvingAMergeWithAGapWritesNothing() = test {
        val app = stocked()
        val out = app.add(expense(occurrence = null)).transaction.id
        val into = app.add(income().copy(occurrence = null)).transaction.id
        val request = app.request(out, into, approve = true)
        val before = rows()
        assertEquals(
            TransactionViolation.NotApprovable(listOf(Issue.MissingTime)),
            violation { app.transactions.merge(request) },
        )
        assertEquals(before, rows())
        app.transactions.merge(request.copy(approve = false))
    }

    @Test
    fun aBlockedMergeWritesNothing() = test {
        val app = stocked()
        suspend fun add(transaction: Transaction, saveAs: SaveAs = SaveAs.KEEP) =
            app.add(transaction, saveAs).transaction.id
        val out = add(expense())
        val sameAccount = add(income(account = rubles))
        val ignored = add(income(), SaveAs.IGNORED)
        val otherExpense = add(expense())
        val related = add(income())
        app.transactions.relate(Relation.of(related, out, RelationKind.REFUND))
        val contradicting = add(income())
        app.transactions.relate(Relation.of(otherExpense, out, RelationKind.FEE))
        app.transactions.relate(Relation.of(otherExpense, contradicting, RelationKind.REFUND))
        val long = "n".repeat(6_000)
        val noted = add(expense().copy(notes = long))
        val alsoNoted = add(income().copy(notes = "m".repeat(6_000)))
        val cases = listOf(
            (out to sameAccount) to MergeBlock.SAME_ACCOUNT,
            (out to ignored) to MergeBlock.IGNORED,
            (out to otherExpense) to MergeBlock.WRONG_TYPES,
            (out to related) to MergeBlock.RELATED_TO_EACH_OTHER,
            (out to contradicting) to MergeBlock.CONTRADICTING_RELATIONS,
            (noted to alsoNoted) to MergeBlock.NOTES_TOO_LONG,
        )
        val before = rows()
        for ((pair, block) in cases) {
            val request = app.request(pair.first, pair.second)
            val refused = violation { app.transactions.merge(request) } as TransactionViolation.MergeBlocked
            assertTrue("$block in ${refused.reasons}", block in refused.reasons)
        }
        val same = app.request(out, out)
        violation { app.transactions.merge(same) }
        assertEquals(before, rows())
    }

    @Test
    fun aChoiceThatIsMissingWritesNothing() = test {
        val app = stocked()
        val out = app.add(expense(merchant = "A")).transaction.id
        val into = app.add(income().copy(merchant = "B")).transaction.id
        val request = app.request(out, into, choices = MergeChoices(emptyMap(), true))
        val before = rows()
        assertEquals(TransactionViolation.MergeChoiceMissing, violation { app.transactions.merge(request) })
        assertEquals(before, rows())
    }

    @Test
    fun anyChangeAfterThePreviewRefusesTheMerge() = test {
        val app = stocked()
        val third = app.add(expense("5")).transaction.id
        val out = app.add(expense(), events = setOf(eventId("out"))).transaction.id
        val into = app.add(income(), events = setOf(eventId("into"))).transaction.id
        val fourth = app.add(expense("6")).transaction.id
        for (id in listOf(out, into)) app.transactions.relate(Relation.of(third, id, RelationKind.FEE))

        val relation = { id: TransactionId -> Relation.of(third, id, RelationKind.FEE) }
        val changes = listOf<Pair<String, suspend (TransactionId) -> Unit>>(
            "edit" to { id -> app.change(app.found(id).stored) { copy(merchant = "New $revisionMark") } },
            "link" to { id -> app.transactions.link(id, eventId("late-${id.value}")) },
            "unlink" to { id -> app.transactions.unlink(id, eventId("late-${id.value}")) },
            "relate" to { id -> app.transactions.relate(Relation.of(fourth, id, RelationKind.RELATED)) },
            "unrelate" to { id -> app.transactions.unrelate(Relation.of(fourth, id, RelationKind.RELATED)) },
            "kind" to { id ->
                app.transactions.unrelate(relation(id))
                app.transactions.relate(Relation.of(third, id, RelationKind.REVERSAL))
            },
        )
        for (id in listOf(out, into)) {
            for ((change, apply) in changes) {
                val request = app.request(out, into)
                apply(id)
                val before = rows()
                failure<StaleMergeException> { app.transactions.merge(request) }
                assertEquals(change, before, rows())
            }
            app.transactions.unrelate(Relation.of(third, id, RelationKind.REVERSAL))
            app.transactions.relate(relation(id))
        }
        val request = app.request(out, into)
        app.transactions.merge(request)
        failure<TransactionGoneException> { app.transactions.merge(request) }
    }

    private val revisionMark get() = UUID.randomUUID().toString()

    // Lists.

    private val newestFirst = compareByDescending<Transaction> { it.sortKey.day }
        .thenByDescending { it.sortKey.at }
        .thenByDescending { it.id.value }

    /** 320 transactions with few distinct times in several zones, some of them undated. */
    private suspend fun Open.many(): List<Transaction> = List(320) { index ->
        clock = 1_000_000L + index % 3
        val instant = 1_780_000_000_000 + (index % 5) * 3_600_000L
        val occurrence = if (index % 11 == 0) null else at(instant, listOf(-36_000, 0, 14_400, 46_800)[index % 4])
        var transaction = expense("${index + 1}", occurrence = occurrence)
        if (index % 3 == 0) transaction = transaction.copy(settlement = Settlement.SETTLED)
        if (index % 7 == 0) {
            transaction = transaction.copy(
                type = TransactionType.TRANSFER,
                primary = side(drams, "1", amd),
                destination = side(rubles, "1", rub),
            )
        }
        if (index % 5 == 0) transaction = transaction.copy(description = "Weekly Groceries")
        add(transaction, if (index % 2 == 0) SaveAs.NEEDS_REVIEW else SaveAs.DRAFT).transaction
    }

    @Test
    fun pagesListEveryRowOnceInOrderWithEveryFilter() = test {
        val app = stocked()
        val all = app.many().sortedWith(newestFirst)
        assertEquals(SortKey.UNDATED_DAY, all.first().sortKey.day)

        val day = all.first { it.occurrence != null }.sortKey.day
        val queries = listOf<Pair<TransactionQuery, (Transaction) -> Boolean>>(
            TransactionQuery() to { true },
            TransactionQuery(review = Review.NEEDS_REVIEW) to { it.review == Review.NEEDS_REVIEW },
            TransactionQuery(account = drams) to { it.primary.accountId == drams },
            TransactionQuery(account = rubles) to
                { it.primary.accountId == rubles || it.destination.accountId == rubles },
            TransactionQuery(days = day..day) to { it.occurrence?.localDay == day },
            TransactionQuery(type = TransactionType.TRANSFER) to { it.type == TransactionType.TRANSFER },
            TransactionQuery(settlement = Settlement.SETTLED) to { it.settlement == Settlement.SETTLED },
            TransactionQuery(text = "  gROCER ") to { it.description != null },
            TransactionQuery(review = Review.DRAFT, account = rubles, type = TransactionType.EXPENSE) to
                { it.review == Review.DRAFT && it.type == TransactionType.EXPENSE },
        )
        for ((query, matches) in queries) {
            val expected = all.filter(matches).map { it.id.value }
            assertTrue(expected.isNotEmpty())
            assertEquals(query.toString(), expected, app.entries(query, limit = 7).map { it.id })
        }
        assertEquals(expected320(all), app.transactions.counts())
        val first = app.transactions.page(TransactionQuery(), null, 1_000)
        assertEquals("one call decrypts a bounded number of rows", 200, first.entries.size)
    }

    private fun expected320(all: List<Transaction>) =
        Review.entries.associateWith { review -> all.count { it.review == review } }

    @Test
    fun aSearchFindsArmenianCapitalsAndLeavesOtherLettersAsTheyAre() = test {
        val app = stocked()
        // YEREVAN CITY as a bank writes it, and a Russian word with the letter Yo.
        val armenian = app.add(expense(merchant = "\u0535\u0550\u0535\u054e\u0531\u0546 \u054d\u053b\u0539\u053b")).transaction.id
        val russian = app.add(expense(merchant = "\u0401\u041b\u041a\u0410")).transaction.id

        for (needle in listOf("\u0565\u0580\u0587\u0561\u0576", "\u0565\u0580\u0565\u0582\u0561\u0576")) {
            assertEquals(listOf(armenian.value), app.entries(TransactionQuery(text = needle), limit = 20).map { it.id })
        }
        assertEquals(
            listOf(russian.value),
            app.entries(TransactionQuery(text = "\u0451\u043b"), limit = 20).map { it.id },
        )
    }

    @Test
    fun aSearchFindsTheOnlyHitAmongTheOldestRows() = test {
        val app = stocked()
        val oldest = app.add(expense(occurrence = at(0), merchant = "Needle Shop")).transaction.id
        repeat(230) { app.add(expense()) }
        val query = TransactionQuery(text = "needle")
        val first = app.transactions.page(query, null, 20)
        assertEquals(emptyList<TransactionEntry>(), first.entries)
        assertTrue(first.next != null)
        assertEquals(listOf(oldest.value), app.entries(query, limit = 20).map { it.id })
    }

    @Test
    fun changesBetweenTwoPagesRepeatNothing() = test {
        val app = stocked()
        val stored = List(30) { app.add(expense(occurrence = at(it * 1_000L))) }
        val first = app.transactions.page(TransactionQuery(), null, 10)
        // The row the cursor names goes, one appears above and one below it.
        app.transactions.delete(TransactionId((first.next as Cursor.Place).id), 1)
        app.add(expense(occurrence = at(1_000_000)))
        val added = app.add(expense(occurrence = at(500))).transaction.id
        val rest = mutableListOf<String>()
        var after = first.next
        while (after != null) {
            val page = app.transactions.page(TransactionQuery(), after, 10)
            rest += page.entries.map { it.id }
            after = page.next
        }
        val seen = first.entries.map { it.id } + rest
        assertEquals(seen.distinct(), seen)
        val expected = stored.map { it.transaction.id.value } + added.value
        assertEquals(expected.toSet(), seen.toSet())
    }

    // Rows whose place in the order is damaged.

    /** 04:00 of day 20801 where [at] has its offset. */
    private val noon = 20_801L * 86_400_000

    private suspend fun Open.addAt(time: Long, merchant: String? = null) =
        add(expense(occurrence = at(time), merchant = merchant)).transaction.id

    private fun set(id: TransactionId, column: String, value: String) =
        sql("UPDATE transactions SET $column = $value WHERE id = ?", id.value)

    /** Every healthy row in order, then the damaged ones without a place, the last stored first. */
    private suspend fun Open.assertPaged(
        healthy: List<TransactionId>,
        damaged: List<TransactionId>,
        query: TransactionQuery = TransactionQuery(),
        limits: List<Int> = listOf(50, 1, 3),
    ) {
        for (limit in limits) {
            val entries = entries(query, limit)
            assertEquals("limit $limit", (healthy + damaged.reversed()).map { it.value }, entries.map { it.id })
            assertTrue(entries.take(healthy.size).all { it is TransactionEntry.Readable })
            for (entry in entries.drop(healthy.size)) assertNull((entry as TransactionEntry.Unreadable).key)
        }
    }

    @Test
    fun aDamagedDayAtTheEndOfAPageHidesNoHealthyRow() = test {
        val app = stocked()
        val older = List(5) { app.addAt(noon + (it + 1) * 1_000L) }
        val damaged = app.addAt(noon)
        val newer = List(49) { app.addAt(noon + 86_400_000 + it * 1_000L) }
        set(damaged, "day", "20801.5")

        app.assertPaged(newer.reversed() + older.reversed(), listOf(damaged))
    }

    @Test
    fun aDamagedTimeOfAnyStorageClassHidesNoHealthyRow() = test {
        val app = stocked()
        val damaged = mutableListOf<TransactionId>()
        val healthy = mutableListOf<TransactionId>()
        // A healthy row on both sides of each damaged one. The fraction of the first reads as a whole day.
        val cases = listOf(
            "day" to "20801.0000001",
            "day" to "20801.5",
            "day" to "'soon'",
            "day" to "x'3230383031'",
            "occurred_at" to "occurred_at + 0.5",
            "occurred_at" to "'soon'",
            "occurred_at" to "x'00'",
        )
        cases.forEachIndexed { index, (column, value) ->
            healthy += app.addAt(noon + index * 2_000L)
            val id = app.addAt(noon + index * 2_000L + 1_000)
            set(id, column, value)
            damaged += id
        }
        healthy += app.addAt(noon + cases.size * 2_000L)

        app.assertPaged(healthy.reversed(), damaged)
        for (id in damaged) assertEquals(TransactionLookup.Unreadable, app.transactions.find(id))
    }

    @Test
    fun moreDamagedRowsThanAPageAreAllReached() = test {
        val app = stocked()
        val damaged = List(60) { app.addAt(noon + it * 1_000L) }
        val healthy = List(3) { app.addAt(noon + 100_000 + it * 1_000L) }
        damaged.forEachIndexed { index, id ->
            set(id, if (index % 2 == 0) "day" else "occurred_at", if (index % 3 == 0) "'soon'" else "x'00'")
        }

        app.assertPaged(healthy.reversed(), damaged, limits = listOf(50, 7))
    }

    @Test
    fun aRowThatReadsAsNullIsListedOnceAfterTheHealthyOnes() = test {
        var app = stocked()
        val zeroed = app.addAt(noon + 10_000)
        val healthy = List(4) { app.addAt(noon + it * 1_000L) }.reversed()
        app.store.close()
        zeroFirstRecordHeader(file, "transactions")
        app = open()

        for (query in listOf(
            TransactionQuery(),
            TransactionQuery(account = rubles),
            TransactionQuery(review = Review.DRAFT),
        )) {
            for (limit in listOf(1, 2, 50)) {
                val entries = app.entries(query, limit)
                assertEquals("$query $limit", healthy.map { it.value }, entries.take(4).map { it.id })
                // Whether a filter still finds it depends on the index that SQLite asks.
                if (query == TransactionQuery()) assertEquals(5, entries.size)
                assertTrue(entries.size <= 5)
                val last = entries.drop(4).singleOrNull() as TransactionEntry.Unreadable? ?: continue
                assertNull(last.key)
                // Its ID may still be known from an index.
                assertTrue(last.id == zeroed.value || !isUuid(last.id))
            }
        }
    }

    @Test
    fun damagedIdsAreListedApartAndDoNotHoldThePagesUp() = test {
        val app = stocked()
        val damaged = List(3) { app.addAt(noon + it * 1_000L) }
        val healthy = List(2) { app.addAt(noon + 10_000 + it * 1_000L) }.reversed()
        // Not UTF-8, and two with a NUL, after which SQLite compares no further.
        listOf("x'61ff'", "x'610062'", "x'610063'").zip(damaged).forEach { (value, id) ->
            set(id, "id", "CAST($value AS TEXT)")
        }

        for (limit in listOf(1, 2, 50)) {
            val entries = app.entries(limit = limit)
            assertEquals(5, entries.size)
            assertEquals(healthy.map { it.value }, entries.take(2).map { it.id })
            val others = entries.drop(2).map { it as TransactionEntry.Unreadable }
            assertEquals(3, others.map { it.id }.distinct().size)
            for (entry in others) {
                assertTrue(!isUuid(entry.id))
                assertNull(entry.key)
            }
        }
    }

    @Test
    fun filteredScansPassDamagedRows() = test {
        val app = stocked()
        // More than one scan, which ends among the damaged rows: they come after 198 healthy ones.
        val damaged = List(3) { app.addAt(noon) }
        val healthy = List(198) { app.addAt(noon + (it + 1) * 1_000L, merchant = if (it % 50 == 0) "Needle" else null) }
        damaged.forEach { set(it, "day", "20801.5") }
        val newestFirst = healthy.reversed()
        val needles = healthy.filterIndexed { index, _ -> index % 50 == 0 }.reversed()

        for (query in listOf(TransactionQuery(review = Review.DRAFT), TransactionQuery(account = rubles))) {
            app.assertPaged(newestFirst, damaged, query, limits = listOf(50, 199))
        }
        for ((query, matches) in listOf(
            TransactionQuery(type = TransactionType.EXPENSE) to newestFirst,
            TransactionQuery(text = "needle") to needles,
            TransactionQuery(text = "needle", account = rubles) to needles,
        )) {
            for (limit in listOf(2, 50)) {
                val (entries, skipped) = app.walk(query, limit)
                assertEquals(matches.map { it.value }, entries.map { it.id })
                assertEquals(3, skipped)
            }
        }
    }

    @Test
    fun aDamagedRowOfAnEventIsListedLastAndWithoutADay() = test {
        val app = stocked()
        val event = eventId("e")
        val damaged = app.add(expense(occurrence = at(noon)), events = setOf(event)).transaction.id
        val healthy = app.add(expense(occurrence = at(noon + 1_000)), events = setOf(event)).transaction.id
        for (value in listOf("x'00'", "20801.5")) {
            set(damaged, "day", value)
            val entries = app.transactions.ofEvent(event)
            assertEquals(listOf(healthy.value, damaged.value), entries.map { it.id })
            assertNull((entries.last() as TransactionEntry.Unreadable).key)
        }
    }

    // What the catalog may not do to transactions.

    private suspend fun Open.assertProtected(kind: EntityKind, count: Int, change: (FinanceCatalog) -> FinanceCatalog) {
        val before = rows()
        val state = finance.state.value
        val refused = failure<RuleViolation> { finance.update(change) }.violation
        assertEquals(Violation.UsedByTransactions(kind, count), refused)
        assertEquals(before, rows())
        assertEquals(state, finance.state.value)
    }

    @Test
    fun whatATransactionUsesInAnyColumnCannotBeDeleted() = test {
        val app = stocked()
        val spare = List(3) { CurrencyId.random() }
        val (booked, received, paid) = spare
        val secondCard = CardId.random()
        app.finance.update {
            spare.foldIndexed(it) { index, catalog, id ->
                catalog.addCustomCurrency(id, CurrencyDetails("SPARE$index", "Spare", null, 0))
            }.addCard(secondCard, institution, CardDetails("Second", accountIds = setOf(moreRubles)))
                .editCard(card, CardDetails("Card", accountIds = emptySet()))
        }
        val cases = listOf(
            // The transaction, what it protects, and the deletion.
            Triple(expense(account = drams, currency = amd), EntityKind.ACCOUNT) { it: FinanceCatalog ->
                it.deleteAccount(drams)
            },
            Triple(transfer(Side.EMPTY, side(tenge, "1", kzt)), EntityKind.ACCOUNT) { it: FinanceCatalog ->
                it.deleteAccount(tenge)
            },
            Triple(expense(account = null, card = card), EntityKind.CARD) { it: FinanceCatalog ->
                it.deleteCard(card)
            },
            Triple(transfer(Side.EMPTY, Side(null, secondCard, PartialMoney.NONE)), EntityKind.CARD) {
                it: FinanceCatalog ->
                it.deleteCard(secondCard)
            },
            Triple(expense(account = null, currency = booked), EntityKind.CURRENCY) { it: FinanceCatalog ->
                it.deleteCurrency(booked)
            },
            Triple(transfer(Side.EMPTY, side(null, "1", received)), EntityKind.CURRENCY) { it: FinanceCatalog ->
                it.deleteCurrency(received)
            },
            Triple(expense(account = null).copy(original = money("1", paid)), EntityKind.CURRENCY) {
                it: FinanceCatalog ->
                it.deleteCurrency(paid)
            },
        )
        for ((transaction, kind, deletion) in cases) {
            val id = app.add(transaction).transaction.id
            app.assertProtected(kind, 1, deletion)
            // What cannot be read protects all the same.
            damage(id)
            app.assertProtected(kind, 1, deletion)
        }
        for ((transaction, _, deletion) in cases) {
            sql("DELETE FROM transactions WHERE id = ?", transaction.id.value)
            app.finance.update(deletion)
        }
    }

    @Test
    fun theCurrencyOfAUsedAccountAndTheCodeOfAUsedCurrencyStay() = test {
        val app = stocked()
        val miles = CurrencyId.random()
        app.finance.update { it.addCustomCurrency(miles, CurrencyDetails("MILES", "Air miles", null, 0)) }
        app.add(transfer(side(drams, "1", amd), side(moreRubles, "1", rub), money("1", miles)))
        // In two places of one transaction, which counts once.
        app.add(expense(account = null, currency = miles).copy(original = money("2", miles)))
        app.add(expense(account = moreRubles))

        app.assertProtected(EntityKind.ACCOUNT, 1) { it.editAccount(drams, AccountDetails("Drams", kzt)) }
        app.assertProtected(EntityKind.ACCOUNT, 2) { it.editAccount(moreRubles, AccountDetails("More", amd)) }
        app.assertProtected(EntityKind.CURRENCY, 2) {
            it.editCurrency(miles, CurrencyDetails("POINTS", "Air miles", null, 0))
        }

        app.finance.update {
            it.editCurrency(miles, CurrencyDetails("miles", "Renamed", "mi", 5))
                .editCurrency(amd, CurrencyDetails("AMD", "Renamed", "d", 0))
                .editAccount(drams, AccountDetails("Renamed", amd))
                .setAccountArchived(drams, true)
                .setInstitutionArchived(institution, true)
        }
        // Unused ones change as before.
        app.finance.update {
            it.setInstitutionArchived(institution, false).editAccount(tenge, AccountDetails("Tenge", amd))
        }
        assertEquals(3, app.entries().size)
    }

    // Signals and privacy.

    @Test
    fun theSignalRisesAfterEveryChange() = test {
        val app = stocked()
        var last = app.transactions.changes.value
        var step = 0
        suspend fun rises(change: suspend () -> Unit) {
            step++
            change()
            val now = app.transactions.changes.value
            assertTrue("step $step: $now after $last", now > last)
            last = now
        }
        val id = TransactionId.random()
        val other = TransactionId.random()
        rises { app.add(expense(id = id)) }
        rises { app.add(income().copy(id = other)) }
        rises { app.transactions.link(id, eventId("e")) }
        rises { app.transactions.unlink(id, eventId("e")) }
        rises { app.transactions.relate(Relation.of(id, other, RelationKind.RELATED)) }
        rises { app.transactions.unrelate(Relation.of(id, other, RelationKind.RELATED)) }
        rises { app.transactions.review(id, 1, SaveAs.NEEDS_REVIEW) }
        rises { app.transactions.settle(id, 2, Settlement.PENDING) }
        rises { app.transactions.merge(app.request(id, other)) }
        rises { app.transactions.delete(id, 4) }
        rises { app.finance.update { it.editInstitution(institution, "Renamed", null) } }
        rises { app.finance.retry() }
        rises { app.finance.reset() }
    }

    @Test
    fun databaseFilesContainNoFinancialValuesInTheClear() = test {
        val app = stocked()
        val secret = expense("987654321.987654321", coins, coin, merchant = "Secret merchant").copy(
            description = "Secret description",
            notes = "Secret notes",
            settlement = Settlement.SETTLED,
            original = money("123456789.5", amd),
            payee = LookupRef("secret-source", LookupKind.PAYEE, "secret-owner", "secret-remote-id", "Secret payee"),
            category = LookupRef("secret-source", LookupKind.CATEGORY, "secret-owner", "secret-category", "Secret category"),
            budgetTag = LookupRef("secret-source", LookupKind.BUDGET_TAG, "secret-owner", "secret-tag", "Secret tag"),
            labels = listOf(
                LookupRef("secret-source", LookupKind.LABEL, "secret-owner", "secret-label", "Secret label"),
            ),
        )
        val stored = app.add(secret, SaveAs.APPROVED)
        app.change(stored) { copy(description = "Secret description, changed") }
        val pair = app.add(income())
        app.transactions.delete(pair.transaction.id, 1)
        val markers = listOf(
            "987654321", "123456789", "EXPENSE", "SETTLED", "ZZPRIVATECOINXYZ", "Secret", "secret-source",
            "secret-owner", "secret-remote-id", "secret-category", "secret-tag", "secret-label",
        )
        fun check() {
            val files = context.noBackupFilesDir.listFiles()!!.filter { it.name.startsWith(file.name) }
            assertTrue(files.isNotEmpty())
            for (found in files) {
                val content = found.readBytes().toString(Charsets.ISO_8859_1)
                for (marker in markers) {
                    for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
                        val bytes = marker.toByteArray(charset).toString(Charsets.ISO_8859_1)
                        assertTrue("$marker as $charset in ${found.name}", bytes !in content)
                    }
                }
            }
        }
        // While a change is open, the journal holds the pages as they were before it.
        database { db ->
            db.beginTransaction()
            db.execSQL("UPDATE transactions SET revision = revision + 1")
            check()
            db.endTransaction()
        }
        app.store.close()
        check()
    }

    private fun event() = CapturedEvent(
        id = UUID.randomUUID().toString(),
        type = EventType.POSTED,
        capturedAt = 1_000,
        timezoneId = "Europe/Moscow",
        utcOffsetSeconds = 10_800,
        packageName = "com.example.bank",
        appLabel = "Label",
        key = "key",
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = false,
        channelId = "c",
        flags = 0,
        category = null,
        postTime = 1_000,
        notificationWhen = 1_000,
        removalReason = null,
        template = null,
        text = NotificationText(title = "title"),
        extras = emptyList(),
    )

    private companion object {
        val TABLES = listOf(
            "institutions", "currencies", "accounts", "cards", "card_accounts",
            "transactions", "transaction_events", "transaction_relations",
        )
    }
}
