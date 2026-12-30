package skobkin.bankrobber.storage

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import java.io.File
import java.util.UUID

/**
 * Real stores with the profile of [SyntheticReplay], and the small loop that stands for the processor:
 * walk, evaluate without a lock, commit.
 */
internal abstract class ProcessingTestBase {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val names = mutableListOf<String>()
    private val opened = mutableListOf<Open>()

    private lateinit var name: String
    protected lateinit var file: File
    protected lateinit var eventFile: File
    protected lateinit var keys: FlakyKeySource

    /** What the commit with this number does besides, or instead of, committing. */
    protected val faults = mutableMapOf<Int, Fault>()
    protected var commits = 0

    protected enum class Fault { FAILS_AFTERWARDS, FAILS_INSTEAD, FAILS_INSIDE, DIES_AFTERWARDS }

    /** Stands for the process being killed: nothing handles it. */
    protected class Killed : Error()

    protected class Events(private val real: SqliteEventRepository) : EventRepository by real {
        @Volatile var down = false

        /** Only the look at a single event fails. */
        @Volatile var findDown = false
        var asked = mutableListOf<String>()

        /** Runs before an event is looked up. */
        var beforeFind: suspend (String) -> Unit = {}

        override suspend fun find(eventId: String): EventLookup {
            beforeFind(eventId)
            return if (findDown) EventLookup.Unavailable else real.find(eventId)
        }

        /** Runs after a position was read. */
        var afterPosition: suspend () -> Unit = {}

        override suspend fun position(): EventPosition? {
            val position = if (down) null else real.position()
            afterPosition()
            return position
        }

        /** Runs before rows are read. */
        var beforeRead: suspend () -> Unit = {}

        override suspend fun after(position: EventPosition?, limit: Int): EventRead {
            beforeRead()
            return if (down) EventRead.Unavailable else real.after(position, limit)
        }

        override suspend fun exists(eventId: String): Boolean? {
            asked += eventId
            return if (down) null else real.exists(eventId)
        }

        override suspend fun existing(eventIds: Set<String>): Set<String>? =
            if (down) null else real.existing(eventIds)

        suspend fun close() = real.close()
    }

    protected class Open(
        val store: FinanceStore,
        val finance: SqliteFinanceRepository,
        val rules: SqliteRuleRepository,
        val transactions: SqliteTransactionRepository,
        val processing: SqliteProcessingRepository,
        val events: Events,
    )

    /** New files: an independent run. */
    protected fun fresh() {
        name = "test-decisions-${UUID.randomUUID()}".also { names += it }
        file = File(context.noBackupFilesDir, "$name.db")
        eventFile = File(context.noBackupFilesDir, "$name-events.db")
        keys = FlakyKeySource(KeystoreKeySource(name))
        faults.clear()
    }

    init {
        fresh()
    }

    @After
    fun cleanUp() {
        runBlocking { opened.toList().forEach { close(it) } }
        scope.cancel()
        for (name in names) {
            SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir, "$name.db"))
            SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir, "$name-events.db"))
            KeystoreKeySource(name).delete()
            KeystoreKeySource("$name-events").delete()
        }
    }

    protected fun test(block: suspend () -> Unit) = runBlocking { withTimeout(300_000) { block() } }

    protected fun open(): Open {
        val store = FinanceStore(context, file, keys, Dispatchers.IO)
        val events = Events(SqliteEventRepository(context, scope, eventFile, KeystoreKeySource("$name-events")))
        val commit: (SQLiteDatabase, () -> Unit) -> Unit = { db, write ->
            val fault = faults[++commits]
            when (fault) {
                Fault.FAILS_INSTEAD -> Unit
                // Everything is written, and rolled back by the failure.
                Fault.FAILS_INSIDE -> store.transaction(db) {
                    write()
                    throw SQLiteDiskIOException("write")
                }
                else -> store.transaction(db, write)
            }
            when (fault) {
                null -> Unit
                Fault.DIES_AFTERWARDS -> throw Killed()
                else -> throw SQLiteDiskIOException("commit")
            }
        }
        val open = Open(
            store,
            SqliteFinanceRepository(store, events, commit),
            SqliteRuleRepository(store, commit = commit),
            SqliteTransactionRepository(store, commit = commit),
            SqliteProcessingRepository(store, events, NoLookupSource, { RESET_TIME }, commit),
            events,
        )
        return open.also { opened += it }
    }

    protected suspend fun close(open: Open) {
        open.store.close()
        open.events.close()
        opened -= open
    }

    protected suspend fun restart(open: Open): Open {
        close(open)
        return open().also { it.processing.open() }
    }

    protected suspend fun stocked(
        catalog: FinanceCatalog = SyntheticReplay.catalog,
        rules: List<Rule> = SyntheticReplay.profile,
    ): Open = open().also { open ->
        open.finance.update { catalog }
        rules.forEach { open.rules.save(it, null) }
    }

    protected fun on(ids: List<InstitutionId> = listOf(SyntheticReplay.bank, SyntheticReplay.wallet)) =
        ProcessingSettings(institutions = ids.associate { it to ProcessingMode.PREPARE })

    /** [stocked] with processing on for [ids]. */
    protected suspend fun started(
        ids: List<InstitutionId> = listOf(SyntheticReplay.bank, SyntheticReplay.wallet),
    ): Open = stocked().also { it.switch(on(ids)) }

    protected suspend fun Open.switch(settings: ProcessingSettings) = processing.change { settings }

    protected suspend fun Open.record(event: CapturedEvent): CapturedEvent = event.also { events.append(it) }

    protected suspend fun Open.record(line: Int) = record(SyntheticReplay.line(line))

    /** A new callback like [base], [offset] later, with a fresh ID. */
    protected fun clone(
        base: CapturedEvent,
        offset: Long,
        key: String = "clone-${UUID.randomUUID()}",
        keepWhen: Boolean = false,
        keepPostTime: Boolean = false,
        body: String? = null,
    ): CapturedEvent = base.copy(
        id = UUID.randomUUID().toString(),
        key = key,
        type = EventType.POSTED,
        removalReason = null,
        capturedAt = base.capturedAt + offset,
        notificationWhen = base.notificationWhen + if (keepWhen) 0 else offset,
        postTime = base.postTime + if (keepPostTime) 0 else offset,
        text = if (body == null) base.text else base.text.copy(text = body, bigText = body),
    )

    protected fun Open.inputs() = EvaluationInputs(
        finance.state.value as FinanceState.Ready,
        rules.state.value as RulesState.Ready,
        NoLookupSource.state.value,
    )

    protected suspend fun Open.stored(eventId: String): CapturedEvent =
        (events.find(eventId) as EventLookup.Found).event.event

    protected suspend fun Open.evaluated(eventId: String, inputs: EvaluationInputs = inputs()): Evaluation = evaluate(
        stored(eventId),
        CompiledRules.of(inputs.rules.rules.map { it.rule }, inputs.rules.unreadable.map { it.institutionId }),
        inputs.catalog.catalog,
        !inputs.catalog.readOnly,
        inputs.lookups,
    )

    protected suspend fun Open.commit(eventId: String): Committed {
        val inputs = inputs()
        return processing.commit(eventId, evaluated(eventId, inputs), inputs)
    }

    protected suspend fun Open.walk() {
        repeat(200) {
            when (processing.walk()) {
                Walk.MORE -> Unit
                Walk.NOTHING -> return
                Walk.SWITCH_OPEN -> processing.completeSwitch()
                Walk.UNAVAILABLE -> return
            }
        }
        error("the walk never ends")
    }

    /** Walks and decides until nothing moves any more; returns what was done. */
    protected suspend fun Open.run(): List<Committed> {
        val done = mutableListOf<Committed>()
        repeat(200) {
            walk()
            val results = processing.next().map { commit(it) }
            done += results
            val moved = results.any {
                it != Committed.Waits && it != Committed.Unavailable && it != Committed.Blocked
            }
            if (!moved) return done
        }
        error("never done")
    }

    protected fun List<Committed>.created() = count { it is Committed.Created }

    protected fun <T> database(path: File = file, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    protected fun sql(statement: String, vararg arguments: Any) = database { it.execSQL(statement, arguments) }

    private fun strings(query: String): List<String> = database { db ->
        db.rawQuery(query, null).use {
            buildList {
                while (it.moveToNext()) {
                    add((0 until it.columnCount).joinToString("|") { column -> it.getString(column) })
                }
            }
        }
    }

    /** The state of every decision row by event ID. */
    protected fun rows(): Map<String, DecisionState> = strings("SELECT event_id, state FROM event_decisions")
        .associate { it.substringBefore('|') to DecisionState.valueOf(it.substringAfter('|')) }

    protected fun state(event: CapturedEvent) = rows()[event.id]

    protected fun links(): List<String> = strings("SELECT event_id FROM transaction_events")

    /** The events that were linked by hand and are still to be looked at. */
    protected fun notes(): List<String> = strings("SELECT event_id FROM manual_events")

    /** Also those whose ID cannot be read. */
    protected fun noteCount(): Int = strings("SELECT COUNT(*) FROM manual_events").single().toInt()

    protected suspend fun Open.decision(event: CapturedEvent) =
        (processing.decision(event.id) as DecisionLookup.Found).decision

    protected suspend fun Open.all(): List<Transaction> = transactions.page(TransactionQuery(), null, 500)
        .entries.map { (it as TransactionEntry.Readable).stored.transaction }

    protected suspend fun Open.of(event: CapturedEvent): List<Transaction> =
        transactions.ofEvent(event.id).map { (it as TransactionEntry.Readable).stored.transaction }

    protected suspend fun Open.one(event: CapturedEvent): Transaction = of(event).single()

    protected val Open.ready get() = processing.state.value as ProcessingState.Ready

    /** A save by the owner, as the editor makes it. */
    protected suspend fun Open.save(
        transaction: Transaction,
        vararg events: CapturedEvent,
        confirmed: Set<String> = emptySet(),
    ): StoredTransaction = transactions.save(
        TransactionEdit(
            transaction.copy(id = TransactionId.random(), review = Review.DRAFT),
            base = null,
            saveAs = SaveAs.NEEDS_REVIEW,
            evidence = events.map { NewEvidence(it.id, confirmed) }.toSet(),
        ),
    )

    /** What the rules propose for [event], to be saved by hand. */
    protected suspend fun Open.proposal(event: CapturedEvent): Transaction =
        checkNotNull(evaluated(event.id).proposal)

    protected fun assertStates(vararg expected: Pair<CapturedEvent, DecisionState>) =
        assertEquals(expected.associate { it.first.id to it.second }, rows())

    /** A notification of [packageName] with [text] as its body. */
    protected fun event(
        text: String = "Nothing to see",
        packageName: String = SyntheticReplay.BANK_APP,
        key: String = "key-${UUID.randomUUID()}",
        time: Long = 2_000,
        type: EventType = EventType.POSTED,
        summary: Boolean = false,
    ) = CapturedEvent(
        id = UUID.randomUUID().toString(), type = type, capturedAt = 1_000, timezoneId = "UTC",
        utcOffsetSeconds = 0, packageName = packageName, appLabel = null, key = key, notificationId = 1,
        tag = null, groupKey = null, group = null, isGroupSummary = summary, channelId = null, flags = 0,
        category = null, postTime = time, notificationWhen = time, removalReason = null, template = null,
        text = NotificationText(title = "Demo Shop", text = text, bigText = text), extras = emptyList(),
    )

    protected companion object {
        const val RESET_TIME = 5_000_000_000_000L
    }
}
