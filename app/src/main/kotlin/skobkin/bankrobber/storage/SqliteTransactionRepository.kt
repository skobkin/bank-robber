package skobkin.bankrobber.storage

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.requireUuid
import skobkin.bankrobber.finance.transactions.Associations
import skobkin.bankrobber.finance.transactions.Linked
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.checkSelections
import skobkin.bankrobber.finance.transactions.checked
import skobkin.bankrobber.finance.transactions.merged
import skobkin.bankrobber.finance.transactions.reviewAfter
import skobkin.bankrobber.finance.transactions.searchFold
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.processing.COUNTERPART_ROWS
import skobkin.bankrobber.processing.COUNTERPART_WINDOW
import skobkin.bankrobber.processing.isCounterpart
import javax.crypto.AEADBadTagException

/**
 * One row per transaction, its payload encrypted, with the links to events and the relations between
 * transactions beside it. Everything runs under the lock of the [FinanceStore], so that a change is
 * made against the committed catalog and the stored rows.
 *
 * Transactions and the messages of the parser hold user data. None of them may reach a log or an
 * exception that leaves this class.
 */
class SqliteTransactionRepository internal constructor(
    private val store: FinanceStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val commit: (SQLiteDatabase, () -> Unit) -> Unit = store::transaction,
) : TransactionRepository {
    override val changes: StateFlow<Long> = store.changes

    override suspend fun page(query: TransactionQuery, after: Cursor?, limit: Int): TransactionPage {
        require(limit > 0)
        return reading { db ->
            val needle = searchFold(query.text.trim())
            // These are only in the payload, so they filter after decryption.
            val filtered = query.type != null || query.settlement != null || needle.isNotEmpty()
            val scan = if (filtered) SCAN else minOf(limit, SCAN)
            // One more than is looked at tells whether there is more.
            val headers = headers(db, query, after, scan + 1)
            val entries = mutableListOf<TransactionEntry>()
            var visited = 0
            var skipped = 0
            while (visited < minOf(scan, headers.size) && entries.size < limit) {
                val header = headers[visited++]
                val stored = read(db, header.rowId)
                if (stored == null) {
                    if (filtered) skipped++ else entries += header.unreadable()
                } else if (matches(stored.transaction, query, needle)) {
                    entries += TransactionEntry.Readable(stored)
                }
            }
            val last = if (visited < headers.size) headers[visited - 1] else null
            TransactionPage(entries, last?.cursor(), skipped)
        }
    }

    override suspend fun counts(): Map<Review, Int> = reading { db ->
        val counts = Review.entries.associateWith { 0 }.toMutableMap()
        db.rawQuery("SELECT review, COUNT(*) FROM $TRANSACTIONS GROUP BY review", null).use {
            while (it.moveToNext()) {
                // A damaged value stands between the rows of its group: it is left out, and they are added up.
                val name = it.getString(0)
                val review = Review.entries.find { entry -> entry.name == name } ?: continue
                counts[review] = counts.getValue(review) + it.getInt(1)
            }
        }
        counts
    }

    override suspend fun find(id: TransactionId): TransactionLookup = reading { db ->
        val rowId = rowId(db, id) ?: return@reading TransactionLookup.Missing
        val stored = read(db, rowId) ?: return@reading TransactionLookup.Unreadable
        val relations = relationRows(db, id)
        val readable = relations.filterNotNull().toSet()
        TransactionLookup.Found(stored, eventsOf(db, id), readable, relations.count { it == null })
    }

    override suspend fun ofEvent(eventId: String): List<TransactionEntry> = reading { db -> linkedTo(db, eventId) }

    /** Under the lock. */
    internal suspend fun linkedTo(db: SQLiteDatabase, eventId: String): List<TransactionEntry> {
        // As in the lists: by their place, then those without a sound one.
        val sql = "SELECT $HEADER_COLUMNS FROM $EVENTS AS e " +
            "JOIN $TRANSACTIONS ON id = e.transaction_id WHERE e.event_id = ? " +
            "ORDER BY $SOUND DESC, CASE WHEN NOT $SOUND THEN $TRANSACTIONS.rowid END DESC, " +
            "day DESC, occurred_at DESC, id DESC"
        return entries(db, headers(db, sql, arrayOf(eventId)))
    }

    private suspend fun entries(db: SQLiteDatabase, headers: List<Header>): List<TransactionEntry> =
        headers.map { header -> read(db, header.rowId)?.let(TransactionEntry::Readable) ?: header.unreadable() }

    override suspend fun linkCount(eventId: String): Int? =
        count("SELECT COUNT(*) FROM $EVENTS WHERE event_id = ?", arrayOf(eventId))

    override suspend fun linkedEvents(): Int? = count("SELECT COUNT(DISTINCT event_id) FROM $EVENTS", null)

    override suspend fun save(edit: TransactionEdit): StoredTransaction =
        changing { db, catalog -> save(db, catalog, edit) }

    override suspend fun review(id: TransactionId, base: Long, saveAs: SaveAs): StoredTransaction =
        changing { db, catalog ->
            val stored = current(db, id, base)
            save(db, catalog, TransactionEdit(stored.transaction, base, saveAs))
        }

    override suspend fun settle(id: TransactionId, base: Long, settlement: Settlement): StoredTransaction =
        changing { db, catalog ->
            val stored = current(db, id, base).transaction.copy(settlement = settlement)
            save(db, catalog, TransactionEdit(stored, base, SaveAs.KEEP))
        }

    override suspend fun link(id: TransactionId, eventId: String) = changing { db, _ ->
        // The one value of a caller that goes into a clear column.
        requireUuid(eventId)
        requireRow(db, id)
        if (eventId !in eventsOf(db, id)) {
            writeLinking(db, listOf(eventId), { eventId in eventsOf(it, id) }) { insertEvent(db, id, eventId) }
        }
    }

    override suspend fun unlink(id: TransactionId, eventId: String) = changing { db, _ ->
        requireRow(db, id)
        if (eventId in eventsOf(db, id)) {
            write(db, { eventId !in eventsOf(it, id) }) {
                one(db.delete(EVENTS, "transaction_id = ? AND event_id = ?", arrayOf(id.value, eventId)))
            }
        }
    }

    override suspend fun relate(relation: Relation) = changing { db, _ ->
        requireRow(db, relation.from)
        val added = newRelations(db, relation.from, setOf(relation))
        if (added.isNotEmpty()) {
            write(db, { relation in relationsOf(it, relation.from) }) { added.forEach { insertRelation(db, it) } }
        }
    }

    override suspend fun unrelate(relation: Relation) = changing { db, _ ->
        requireRow(db, relation.from)
        requireRow(db, relation.to)
        // Exactly this one: what replaced it in the meantime has not been seen by anybody.
        if (relation in relationsOf(db, relation.from)) {
            write(db, { relation !in relationsOf(it, relation.from) }) { removeRelation(db, relation) }
        }
    }

    override suspend fun replaceRelation(existing: Relation, replacement: Relation) = changing { db, _ ->
        val pair = setOf(existing.from, existing.to)
        require(pair == setOf(replacement.from, replacement.to)) { "A relation of another pair" }
        requireRow(db, existing.from)
        requireRow(db, existing.to)
        val stored = relationsOf(db, existing.from)
        // Somebody else may have made the same replacement already.
        if (replacement !in stored) {
            if (existing !in stored) throw StaleRelationException()
            write(db, { replacement in relationsOf(it, existing.from) }) {
                removeRelation(db, existing)
                insertRelation(db, replacement)
            }
        }
    }

    override suspend fun merge(request: MergeRequest): StoredTransaction = changing { db, catalog ->
        val (first, second) = request.survivor to request.absorbed
        // Both are looked for first: that one is gone says more than that the other one changed.
        requireRow(db, first.id)
        requireRow(db, second.id)
        // The merge writes the relations anew and would lose these. Said before what changed otherwise.
        if (listOf(first, second).any { null in relationRows(db, it.id) }) throw UnreadableRelationException()
        val survivor = previewed(db, first)
        val absorbed = previewed(db, second)

        val time = now()
        val result = merged(survivor.linked, absorbed.linked, request.choices, time)
        val (kept, gone) = survivor.linked.transaction to absorbed.linked.transaction
        val next = checked(result.transaction, catalog)
        requireSelectable(next, Associations.of(kept, gone), catalog)
        val saveAs = if (request.approve) SaveAs.APPROVED else SaveAs.NEEDS_REVIEW
        val record = next.copy(review = reviewAfter(kept, next, saveAs, catalog))
        val stored = StoredTransaction(record, survivor.revision + 1)
        val values = sealed(db, stored)

        val arrived: suspend (SQLiteDatabase) -> Boolean = {
            holds(it, stored) && rowId(it, gone.id) == null &&
                eventsOf(it, kept.id) == result.events && relationsOf(it, kept.id) == result.relations
        }
        writeLinking(db, result.events, arrived) {
            removeAssociations(db, kept.id)
            removeAssociations(db, gone.id)
            update(db, values, kept.id, survivor.revision)
            remove(db, gone.id, absorbed.revision)
            result.events.forEach { insertEvent(db, kept.id, it) }
            result.relations.forEach { insertRelation(db, it) }
        }
        stored
    }

    override suspend fun delete(id: TransactionId, base: Long) = changing { db, _ ->
        current(db, id, base)
        write(db, { rowId(it, id) == null }) {
            removeAssociations(db, id)
            remove(db, id, base)
        }
    }

    // Under the lock from here on.

    private suspend fun <T> reading(block: suspend (SQLiteDatabase) -> T): T = store.locked {
        store.ready()
        store.outageOnKeyFailure { block(store.database()) }
    }

    private suspend fun <T> changing(block: suspend (SQLiteDatabase, FinanceCatalog) -> T): T = store.locked {
        val current = store.ready()
        if (current.readOnly) throw ReadOnlyCatalogException()
        store.outageOnKeyFailure { block(store.database(), current.catalog) }
    }

    /** As [write], with the rows that say that the owner linked [eventIds]. */
    private suspend fun writeLinking(
        db: SQLiteDatabase,
        eventIds: Collection<String>,
        arrived: suspend (SQLiteDatabase) -> Boolean,
        block: () -> Unit,
    ) {
        val owned = store.ownerRows(db, eventIds)
        val rows = store.sealedDecisions(db, owned.rows)
        val notes = if (owned.unwalked.isEmpty()) null else lookAtNotes(db)
        val published = store.committed(db, commit, arrived) {
            block()
            for ((eventId, row) in rows) db.putDecision(eventId, row)
            notes?.add(db, owned.unwalked)
        }
        // After a commit that failed the store has been read again, and [db] with it.
        if (published) {
            if (rows.isNotEmpty()) store.publishCounts(db)
            store.changed()
        }
    }

    /** Runs one change in a transaction of the database; see [FinanceStore.committed]. */
    private suspend fun write(db: SQLiteDatabase, arrived: suspend (SQLiteDatabase) -> Boolean, block: () -> Unit) {
        if (store.committed(db, commit, arrived, block)) store.changed()
    }

    private suspend fun save(db: SQLiteDatabase, catalog: FinanceCatalog, edit: TransactionEdit): StoredTransaction {
        val id = edit.transaction.id
        val added = edit.evidence.map { it.eventId }.toSet()
        require(added.size == edit.evidence.size) { "A notification twice" }
        added.forEach(::requireUuid)
        val stored = if (edit.base == null) {
            if (rowId(db, id) != null) throw StaleTransactionException()
            null
        } else {
            current(db, id, edit.base)
        }
        val old = stored?.transaction
        val record = record(old, edit.transaction, edit.saveAs, catalog)
        val time = record.editedAt

        if (old == null) edit.evidence.forEach { requireUntaken(db, it) }
        val events = added - eventsOf(db, id)
        val relations = newRelations(db, id, edit.addRelations)
        if (old != null && events.isEmpty() && relations.isEmpty() && record == old.copy(editedAt = time)) {
            return stored
        }

        val result = StoredTransaction(record, (stored?.revision ?: 0) + 1)
        val values = sealed(db, result)
        val arrived: suspend (SQLiteDatabase) -> Boolean = {
            holds(it, result) && eventsOf(it, id).containsAll(events) && relationsOf(it, id).containsAll(relations)
        }
        writeLinking(db, events, arrived) {
            if (stored == null) {
                insert(db, id, values)
            } else {
                update(db, values, id, stored.revision)
            }
            events.forEach { insertEvent(db, id, it) }
            relations.forEach { insertRelation(db, it) }
        }
        return result
    }

    /** [edited] as it is stored over [old]: the one set of checks for a save by hand and by processing. */
    internal fun record(old: Transaction?, edited: Transaction, saveAs: SaveAs, catalog: FinanceCatalog): Transaction {
        val time = now()
        val next = checked(
            edited.copy(createdAt = old?.createdAt ?: time, editedAt = time, mergedFrom = old?.mergedFrom.orEmpty()),
            catalog,
        )
        requireSelectable(next, old?.let { Associations.of(it) } ?: Associations.of(), catalog)
        return next.copy(review = reviewAfter(old, next, saveAs, catalog))
    }

    internal fun insert(db: SQLiteDatabase, id: TransactionId, values: ContentValues) {
        values.put("id", id.value)
        db.insertOrThrow(TRANSACTIONS, null, values)
    }

    /** Links the events that are not linked yet to [id], which has to be at [base]. Values stay as they are. */
    internal suspend fun addEvidence(db: SQLiteDatabase, id: TransactionId, base: Long, eventIds: Set<String>) {
        eventIds.forEach(::requireUuid)
        try {
            current(db, id, base)
        } catch (_: TransactionGoneException) {
            throw TargetChangedException()
        } catch (_: UnreadableTransactionException) {
            throw TargetChangedException()
        } catch (_: StaleTransactionException) {
            throw TargetChangedException()
        }
        val added = eventIds - eventsOf(db, id)
        writeLinking(db, eventIds, { eventsOf(it, id).containsAll(eventIds) }) {
            added.forEach { insertEvent(db, id, it) }
        }
    }

    /** The transactions that may be what [proposal] would make, also drafts, ignored and unreadable ones. */
    internal suspend fun counterpartsOf(db: SQLiteDatabase, proposal: Transaction): Counterparts {
        val (sql, arguments) = counterpartQuery(proposal) ?: return Counterparts()
        val headers = headers(db, sql, arguments)
        if (headers.size > COUNTERPART_ROWS) return Counterparts(more = true)
        val entries = entries(db, headers).filter {
            it !is TransactionEntry.Readable || isCounterpart(proposal, it.stored.transaction)
        }
        return Counterparts(entries)
    }

    /** The rows to look at for [proposal], or null if there can be none. */
    internal fun counterpartQuery(proposal: Transaction): Pair<String, Array<String>>? {
        val occurrence = proposal.occurrence
        val sides = listOf("" to proposal.primary, "to_" to proposal.destination)
        val currencies = sides.mapNotNull { (prefix, side) ->
            side.money.currencyId?.takeIf { side.money.amount != null }?.let { "${prefix}currency_id" to it.value }
        }
        val accounts = sides.mapNotNull { (prefix, side) ->
            side.accountId?.let { "${prefix}account_id" to it.value }
        }
        if (proposal.type != TransactionType.TRANSFER || occurrence == null) return null
        if (currencies.isEmpty() || accounts.isEmpty()) return null
        val from = occurrence.at - COUNTERPART_WINDOW
        val to = occurrence.at + COUNTERPART_WINDOW
        // The days that the window can fall on with any offset, for the index. Leaves out the undated.
        val days = Math.floorDiv(from - DAY_MILLIS, DAY_MILLIS)..Math.floorDiv(to + DAY_MILLIS, DAY_MILLIS)
        val conditions = listOf("day BETWEEN ${days.first} AND ${days.last}", "occurred_at BETWEEN $from AND $to") +
            accounts.map { (column, _) -> "($column IS NULL OR $column = ?)" } +
            // One of them has to be known there too.
            accounts.joinToString(" OR ", "(", ")") { (column, _) -> "$column = ?" } +
            currencies.joinToString(" OR ", "(", ")") { (column, _) -> "$column = ?" }
        // Left to itself SQLite takes a currency index and reads every transaction in that currency.
        val sql = "SELECT $HEADER_COLUMNS FROM $TRANSACTIONS INDEXED BY transactions_day WHERE ${conditions.joinToString(" AND ")} " +
            "LIMIT ${COUNTERPART_ROWS + 1}"
        return sql to (accounts + accounts + currencies).map { it.second }.toTypedArray()
    }

    private fun requireUntaken(db: SQLiteDatabase, evidence: NewEvidence) {
        // Every link counts, also one that leads to nothing. The stand-in for a row is that of the lists.
        val sql = "SELECT CASE WHEN $TRANSACTIONS.rowid IS NULL THEN 'link ' || e.rowid WHEN $CLEAN_ID THEN id " +
            "ELSE 'row ' || $TRANSACTIONS.rowid END FROM $EVENTS AS e " +
            "LEFT JOIN $TRANSACTIONS ON id = e.transaction_id WHERE e.event_id = ?"
        val links = db.rawQuery(sql, arrayOf(evidence.eventId)).use {
            buildSet { while (it.moveToNext()) add(it.getString(0)) }
        }
        if (links.isNotEmpty() && links != evidence.confirmedLinks) throw EventTakenException(evidence.eventId, links)
    }

    /** The stored transaction, which has to be at [base]. */
    private suspend fun current(db: SQLiteDatabase, id: TransactionId, base: Long): StoredTransaction {
        val rowId = rowId(db, id) ?: throw TransactionGoneException(id)
        val stored = read(db, rowId) ?: throw UnreadableTransactionException()
        if (stored.revision != base) throw StaleTransactionException()
        return stored
    }

    private class Previewed(val linked: Linked, val revision: Long)

    /** One side of a merge, which has to be exactly as the preview showed it. */
    private suspend fun previewed(db: SQLiteDatabase, source: MergeSource): Previewed {
        val stored = read(db, checkNotNull(rowId(db, source.id))) ?: throw UnreadableTransactionException()
        val events = eventsOf(db, source.id)
        val relations = relationsOf(db, source.id)
        if (stored.revision != source.revision || events != source.events || relations != source.relations) {
            throw StaleMergeException()
        }
        return Previewed(Linked(stored.transaction, events, relations), stored.revision)
    }

    private fun requireSelectable(transaction: Transaction, known: Associations, catalog: FinanceCatalog) {
        val problems = checkSelections(transaction, known, catalog)
        if (problems.isNotEmpty()) throw SelectionRefused(problems)
    }

    /** What of [added] is not stored yet. A pair of transactions has one relation at most. */
    private fun newRelations(db: SQLiteDatabase, id: TransactionId, added: Set<Relation>): List<Relation> {
        val new = mutableListOf<Relation>()
        for (relation in added) {
            require(id == relation.from || id == relation.to) { "A relation of another transaction" }
            val other = if (relation.from == id) relation.to else relation.from
            requireRow(db, other)
            val pair = setOf(relation.from, relation.to)
            val existing = (relationsOf(db, other) + new).find { setOf(it.from, it.to) == pair }
            if (existing != null && existing != relation) throw RelationConflictException(existing)
            if (existing == null) new += relation
        }
        return new
    }

    private fun matches(transaction: Transaction, query: TransactionQuery, needle: String): Boolean {
        fun contains(text: String?) = text != null && needle in searchFold(text)
        return (query.type == null || transaction.type == query.type) &&
            (query.settlement == null || transaction.settlement == query.settlement) &&
            (needle.isEmpty() || contains(transaction.merchant) || contains(transaction.description))
    }

    /** [key] is null for a row without a sound place. */
    private class Header(val rowId: Long, val id: String, val key: SortKey?) {
        fun cursor() = key?.let { Cursor.Place(it.day, it.at, id) } ?: Cursor.DamagedRow(rowId)

        fun unreadable() = TransactionEntry.Unreadable(id, key)
    }

    /**
     * The columns in the clear that lists are filtered and ordered by. The rows with a sound place come
     * first, in the order of the index, then the others by row number: their columns are no order.
     */
    private fun headers(db: SQLiteDatabase, query: TransactionQuery, after: Cursor?, limit: Int): List<Header> {
        val conditions = mutableListOf<String>()
        val arguments = mutableListOf<String>()
        query.review?.let {
            conditions += "review = ?"
            arguments += it.name
        }
        query.account?.let {
            conditions += "(account_id = ? OR to_account_id = ?)"
            arguments += listOf(it.value, it.value)
        }
        // Numbers are written into the statement: a bound text does not compare as a number everywhere.
        query.days?.let { conditions += "day BETWEEN ${it.start} AND ${it.endInclusive}" }

        fun select(more: List<String>, moreArguments: List<String>, order: String, rows: Int): List<Header> {
            val sql = "SELECT $HEADER_COLUMNS FROM $TRANSACTIONS " +
                "WHERE ${(conditions + more).joinToString(" AND ")} ORDER BY $order LIMIT $rows"
            return headers(db, sql, (arguments + moreArguments).toTypedArray())
        }

        val placed = when (after) {
            is Cursor.DamagedRow -> emptyList()
            is Cursor.Place -> select(
                listOf(SOUND, "(day, occurred_at, id) < (${after.day}, ${after.at}, ?)"),
                listOf(after.id),
                LIST_ORDER,
                limit,
            )
            null -> select(listOf(SOUND), emptyList(), LIST_ORDER, limit)
        }
        if (placed.size == limit) return placed
        val below = (after as? Cursor.DamagedRow)?.let { listOf("rowid < ${it.rowId}") }.orEmpty()
        return placed + select(listOf("NOT $SOUND") + below, emptyList(), "rowid DESC", limit - placed.size)
    }

    /** [sql] selects [HEADER_COLUMNS]. */
    private fun headers(db: SQLiteDatabase, sql: String, arguments: Array<String>): List<Header> =
        db.rawQuery(sql, arguments).use {
            buildList {
                while (it.moveToNext()) {
                    val rowId = it.getLong(0)
                    // Damaged values arrive as NULL. Such an ID is replaced by one that is no UUID.
                    val id = if (it.isNull(1)) "row $rowId" else it.getString(1)
                    val key = if (it.isNull(2)) null else SortKey(it.getLong(2), it.getLong(3))
                    add(Header(rowId, id, key))
                }
            }
        }

    private fun rowId(db: SQLiteDatabase, id: TransactionId): Long? =
        db.query(TRANSACTIONS, arrayOf("rowid"), "id = ?", arrayOf(id.value), null, null, null).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    private fun requireRow(db: SQLiteDatabase, id: TransactionId) {
        rowId(db, id) ?: throw TransactionGoneException(id)
    }

    private class Row(val id: String, val revision: Long, val clear: List<String?>, val payload: ByteArray)

    /** Null when the row cannot be fetched, not even at the second attempt. */
    private fun fetch(db: SQLiteDatabase, rowId: Long): Row? {
        val columns = arrayOf("id", "revision", "payload", *CLEAR_COLUMNS)
        repeat(2) {
            try {
                // A damaged value may convert to the very text that is expected: SOUND looks at what it is.
                db.query(TRANSACTIONS, columns, "rowid = $rowId AND $SOUND", null, null, null, null).use {
                    if (!it.moveToFirst()) return null
                    val clear = List(CLEAR_COLUMNS.size) { index -> it.getString(3 + index) }
                    return Row(it.getString(0), it.getLong(1), clear, it.getBlob(2))
                }
            } catch (_: RuntimeException) {
            }
        }
        return null
    }

    /**
     * Null when the row cannot be read or is at odds with itself; it stays there. Failures of the key
     * are thrown.
     */
    private suspend fun read(db: SQLiteDatabase, rowId: Long): StoredTransaction? {
        val row = fetch(db, rowId) ?: return null
        val plaintext = try {
            store.decrypt(row.payload, RecordPurpose.TRANSACTION, row.id)
        } catch (_: AEADBadTagException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        return try {
            // Strict: an unknown field would be dropped by the next change. The messages of the parser
            // quote the payload, so nothing of a failure is kept.
            val transaction = Json.decodeFromString(Transaction.serializer(), plaintext.toString(Charsets.UTF_8))
            val sound = transaction.id.value == row.id && clearValues(transaction) == row.clear &&
                checked(transaction) == transaction
            if (sound) StoredTransaction(transaction, row.revision) else null
        } catch (_: Exception) {
            null
        }
    }

    /** What [CLEAR_COLUMNS] hold for [transaction]. */
    private fun clearValues(transaction: Transaction): List<String?> {
        val (primary, destination) = transaction.primary to transaction.destination
        val key = transaction.sortKey
        return listOf(
            transaction.review.name,
            key.day.toString(),
            key.at.toString(),
            primary.accountId?.value,
            primary.money.currencyId?.value,
            primary.cardId?.value,
            destination.accountId?.value,
            destination.money.currencyId?.value,
            destination.cardId?.value,
            transaction.original.currencyId?.value,
        )
    }

    /** The row of [stored] without its ID. */
    internal suspend fun sealed(db: SQLiteDatabase, stored: StoredTransaction): ContentValues {
        val transaction = stored.transaction
        val values = ContentValues()
        CLEAR_COLUMNS.zip(clearValues(transaction)).forEach { (column, value) -> values.put(column, value) }
        values.put("revision", stored.revision)
        val json = LosslessJson.encode(Transaction.serializer(), transaction).toByteArray(Charsets.UTF_8)
        store.seal(db) { cipher ->
            values.put("payload", keystore { cipher.encrypt(json, RecordPurpose.TRANSACTION, transaction.id.value) })
        }
        return values
    }

    private suspend fun holds(db: SQLiteDatabase, stored: StoredTransaction): Boolean {
        val rowId = rowId(db, stored.transaction.id) ?: return false
        return read(db, rowId) == stored
    }

    private fun eventsOf(db: SQLiteDatabase, id: TransactionId): Set<String> =
        db.query(EVENTS, arrayOf("event_id"), "transaction_id = ?", arrayOf(id.value), null, null, null).use {
            buildSet { while (it.moveToNext()) add(it.getString(0)) }
        }

    /** Without the rows that cannot be read, so that one of them does not take both transactions with it. */
    private fun relationsOf(db: SQLiteDatabase, id: TransactionId): Set<Relation> =
        relationRows(db, id).filterNotNull().toSet()

    /** Null for a row that cannot be read. The keys forbid an end without a row, so such an ID is damaged. */
    private fun relationRows(db: SQLiteDatabase, id: TransactionId): List<Relation?> {
        val columns = arrayOf("from_id", "to_id", "kind")
        val arguments = arrayOf(id.value, id.value)
        return db.query(RELATIONS, columns, "from_id = ? OR to_id = ?", arguments, null, null, null).use {
            buildList {
                while (it.moveToNext()) {
                    val relation = try {
                        val (from, to) = TransactionId(it.getString(0)) to TransactionId(it.getString(1))
                        Relation(from, to, RelationKind.valueOf(it.getString(2)))
                            .takeIf { rowId(db, if (from == id) to else from) != null }
                    } catch (_: RuntimeException) {
                        null
                    }
                    add(relation)
                }
            }
        }
    }

    internal fun insertEvent(db: SQLiteDatabase, id: TransactionId, eventId: String) {
        val values = ContentValues().apply {
            put("transaction_id", id.value)
            put("event_id", eventId)
        }
        db.insertOrThrow(EVENTS, null, values)
    }

    private fun insertRelation(db: SQLiteDatabase, relation: Relation) {
        val values = ContentValues().apply {
            put("from_id", relation.from.value)
            put("to_id", relation.to.value)
            put("kind", relation.kind.name)
        }
        // Only a row that cannot be read can be in the way: the callers have looked for every other one.
        db.insertWithOnConflict(RELATIONS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun removeRelation(db: SQLiteDatabase, relation: Relation) {
        val arguments = arrayOf(relation.from.value, relation.to.value, relation.kind.name)
        one(db.delete(RELATIONS, "from_id = ? AND to_id = ? AND kind = ?", arguments))
    }

    private fun removeAssociations(db: SQLiteDatabase, id: TransactionId) {
        db.delete(EVENTS, "transaction_id = ?", arrayOf(id.value))
        db.delete(RELATIONS, "from_id = ? OR to_id = ?", arrayOf(id.value, id.value))
    }

    private fun update(db: SQLiteDatabase, values: ContentValues, id: TransactionId, base: Long) =
        one(db.update(TRANSACTIONS, values, "id = ? AND revision = $base", arrayOf(id.value)))

    private fun remove(db: SQLiteDatabase, id: TransactionId, base: Long) =
        one(db.delete(TRANSACTIONS, "id = ? AND revision = $base", arrayOf(id.value)))

    private fun one(rows: Int) = check(rows == 1) { "The database does not match what was read" }

    private suspend fun count(sql: String, arguments: Array<String>?): Int? {
        // Checked before the lock too, so that nothing waits for a store that is still opening.
        if (store.state.value !is FinanceState.Ready) return null
        return store.reading {
            if (store.state.value !is FinanceState.Ready) return@reading null
            try {
                DatabaseUtils.longForQuery(store.database(), sql, arguments).toInt()
            } catch (_: Exception) {
                null
            }
        }
    }

    private companion object {
        const val TRANSACTIONS = "transactions"
        const val EVENTS = "transaction_events"
        const val RELATIONS = "transaction_relations"

        const val DAY_MILLIS = 86_400_000L

        /** The most rows that one page decrypts, so that the lock is released between steps of a search. */
        const val SCAN = 200

        /** An ID as the app writes it, or a part of one: no NUL, after which SQLite compares nothing. */
        const val CLEAN_ID = "(typeof(id) = 'text' AND id NOT GLOB '*[^0-9a-f-]*' " +
            "AND length(id) = length(CAST(id AS BLOB)))"

        /**
         * The row has a place in the order of the lists. The payload is in no index, so asking for it
         * makes a row whose record reads as NULL unsound, whichever index the other columns are from.
         */
        const val SOUND = "(typeof(day) = 'integer' AND typeof(occurred_at) = 'integer' " +
            "AND typeof(payload) = 'blob' AND $CLEAN_ID)"

        /** Without a damaged value: NULL in its place. */
        const val HEADER_COLUMNS = "$TRANSACTIONS.rowid, CASE WHEN $CLEAN_ID THEN id END, " +
            "CASE WHEN $SOUND THEN day END, CASE WHEN $SOUND THEN occurred_at END"

        const val LIST_ORDER = "day DESC, occurred_at DESC, id DESC"

        /** In the order of [clearValues]. */
        val CLEAR_COLUMNS = arrayOf(
            "review", "day", "occurred_at", "account_id", "currency_id", "card_id",
            "to_account_id", "to_currency_id", "to_card_id", "original_currency_id",
        )
    }
}
