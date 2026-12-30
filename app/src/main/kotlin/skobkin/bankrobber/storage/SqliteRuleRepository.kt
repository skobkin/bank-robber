package skobkin.bankrobber.storage

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.saveErrors
import skobkin.bankrobber.finance.rules.structureErrors
import skobkin.bankrobber.model.LosslessJson
import javax.crypto.AEADBadTagException

private const val RULES = "rules"

/** The name SQLite gives the index of the primary key. */
private const val ID_INDEX = "sqlite_autoindex_rules_1"

/** What a stored rule may say; anything else was written by a later version. */
private const val RULE_VERSION = 1

/**
 * One row per rule, its payload encrypted. The [FinanceStore] reads them with the catalog and guards
 * the database, so that every change starts from the last committed rules.
 *
 * Rules and the messages of the parser hold user data. None of them may reach a log or an exception
 * that leaves this class.
 */
class SqliteRuleRepository internal constructor(
    private val store: FinanceStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val commit: (SQLiteDatabase, () -> Unit) -> Unit = store::transaction,
) : RuleRepository {
    override val state: StateFlow<RulesState> = store.rules

    override suspend fun open() = store.open()

    override suspend fun save(rule: Rule, base: Long?): StoredRule = store.locked {
        val current = ready()
        val db = store.database()
        val old = if (base == null) {
            if (rowId(db, rule.id) != null) throw StaleRuleException()
            null
        } else {
            current(db, current, rule.id, base)
        }
        require(rule.version == RULE_VERSION) { "A rule of another version" }
        val errors = saveErrors(rule)
        if (errors.isNotEmpty()) throw InvalidRuleException(errors)
        requireInstitution(db, rule.institutionId)
        val others = current.rules.count {
            it.rule.id != rule.id && it.rule.institutionId == rule.institutionId &&
                it.rule.packageName == rule.packageName
        }
        if (others >= RuleLimits.RULES_PER_SOURCE) {
            val error = RuleError(RulePlace.Whole, RuleProblem.TooMany(RuleLimits.RULES_PER_SOURCE))
            throw InvalidRuleException(listOf(error))
        }
        put(db, current, StoredRule(rule.copy(editedAt = now()), (old?.revision ?: 0) + 1), old)
    }

    override suspend fun setEnabled(id: RuleId, base: Long, enabled: Boolean): StoredRule = store.locked {
        val current = ready()
        val db = store.database()
        val old = current(db, current, id, base)
        if (old.rule.enabled == enabled) return@locked old
        put(db, current, StoredRule(old.rule.copy(enabled = enabled), base + 1), old)
    }

    override suspend fun delete(id: RuleId, base: Long) = store.locked {
        val current = ready()
        val db = store.database()
        current(db, current, id, base)
        val next = current.copy(rules = current.rules.filter { it.rule.id != id })
        // Both are asked: a damaged index can lack a rule that is still in the table, and the rules as read
        // again lack one that can no longer be read.
        val gone = { reread: SQLiteDatabase ->
            rowId(reread, id) == null &&
                (store.rules.value as? RulesState.Ready)?.rules?.none { it.rule.id == id } == true
        }
        write(db, next, gone) {
            one(db.delete(RULES, "id = ? AND revision = $base", arrayOf(id.value)))
        }
    }

    override suspend fun deleteUnreadable(row: Long) = store.locked {
        val current = ready()
        val db = store.database()
        // Only a row that was shown as unreadable, so that an old number never reaches another rule.
        if (current.unreadable.none { it.row == row }) {
            if (row in ruleRows(db)) throw StaleRuleException()
            throw RuleGoneException()
        }
        // A failure of the key says nothing about the row, so it is thrown and nothing is deleted.
        if (outageOnKeyFailure { store.readRule(db, row) }.rule != null) {
            store.reload()
            throw StaleRuleException()
        }
        val next = current.copy(unreadable = current.unreadable.filter { it.row != row })
        val inTable = rows(db, "NOT INDEXED")
        // None for a row that only the index knows.
        val records = if (row in inTable) 1 else 0
        val otherLost = rows(db, "INDEXED BY $ID_INDEX ORDER BY id") - inTable.toSet() - row
        write(db, next, { row !in ruleRows(it) }) {
            // A damaged record can disagree with the index of the IDs: SQLite then refuses the deletion or,
            // when it is old, leaves an entry behind. So the index is first built anew from the records.
            // That has a price: the ID of another damaged row, which only the index still held, can be lost.
            db.execSQL("REINDEX $RULES")
            check(db.delete(RULES, "rowid = $row", null) == records) { "The database does not match what was read" }
            // The new index has forgotten the other rows without a record, and with them that rules were
            // lost there. A marker keeps each listed as unreadable until it is deleted by itself.
            for (lost in otherLost) {
                db.execSQL(
                    "INSERT INTO $RULES (rowid, id, institution_id, revision, payload) " +
                        "VALUES ($lost, 'lost $lost', '', 0, x'')",
                )
            }
        }
    }

    // Under the lock from here on.

    private suspend fun ready(): RulesState.Ready {
        store.ready()
        return store.rules.value as? RulesState.Ready ?: throw checkNotNull(store.rulesFailure)
    }

    private suspend fun requireInstitution(db: SQLiteDatabase, id: InstitutionId) {
        val catalog = store.ready()
        if (id in catalog.catalog.institutions) return
        // Only a record that cannot be read is in the database and not in the catalog.
        val query = "SELECT COUNT(*) FROM institutions WHERE id = ?"
        if (catalog.readOnly && DatabaseUtils.longForQuery(db, query, arrayOf(id.value)) > 0) {
            throw RuleInstitutionUnreadableException()
        }
        throw RuleInstitutionGoneException()
    }

    /** The stored rule, which has to be at [base]. */
    private fun current(db: SQLiteDatabase, state: RulesState.Ready, id: RuleId, base: Long): StoredRule {
        val stored = state.rules.find { it.rule.id == id }
        if (stored == null) {
            if (rowId(db, id) != null) throw UnreadableRuleException()
            throw RuleGoneException()
        }
        if (stored.revision != base) throw StaleRuleException()
        return stored
    }

    /** Writes [stored] in the place of [old], or as a new row. */
    private suspend fun put(
        db: SQLiteDatabase,
        state: RulesState.Ready,
        stored: StoredRule,
        old: StoredRule?,
    ): StoredRule {
        val rule = stored.rule
        val id = rule.id.value
        val values = ContentValues().apply {
            put("institution_id", rule.institutionId.value)
            put("revision", stored.revision)
        }
        val json = LosslessJson.encode(Rule.serializer(), rule).toByteArray(Charsets.UTF_8)
        outageOnKeyFailure {
            store.seal(db) { cipher ->
                values.put("payload", keystore { cipher.encrypt(json, RecordPurpose.RULE, id) })
            }
        }
        val rules = if (old == null) state.rules + stored else state.rules.map { if (it == old) stored else it }
        write(db, state.copy(rules = rules), { holds(stored) }) {
            if (old == null) {
                // SQLite would give the number of a lost record again, which only the index still has.
                values.put("rowid", (ruleRows(db).lastOrNull() ?: 0) + 1)
                values.put("id", id)
                db.insertOrThrow(RULES, null, values)
            } else {
                one(db.update(RULES, values, "id = ? AND revision = ${old.revision}", arrayOf(id)))
            }
        }
        return stored
    }

    /** After everything was read again. */
    private fun holds(stored: StoredRule): Boolean =
        (store.rules.value as? RulesState.Ready)?.rules?.contains(stored) == true

    /**
     * Runs one change in a transaction of the database and publishes [next]. A commit that failed may
     * still have reached the disk: then [arrived], asked after everything was read again, makes the
     * change a success.
     */
    private suspend fun write(
        db: SQLiteDatabase,
        next: RulesState.Ready,
        arrived: (SQLiteDatabase) -> Boolean,
        block: () -> Unit,
    ) {
        try {
            commit(db, block)
        } catch (e: Exception) {
            store.reload()
            val saved = try {
                arrived(store.database())
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                false
            }
            if (!saved) throw e
            return
        }
        store.publish(next)
    }

    /** A key that fails says nothing about any record, so the whole store is looked at again. */
    private suspend fun <T> outageOnKeyFailure(block: suspend () -> T): T = try {
        block()
    } catch (e: KeyLostException) {
        store.recheck()
        throw e
    } catch (e: KeystoreUnavailableException) {
        store.recheck()
        throw e
    }

    private fun rowId(db: SQLiteDatabase, id: RuleId): Long? =
        db.query(RULES, arrayOf("rowid"), "id = ?", arrayOf(id.value), null, null, null).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    private fun one(rows: Int) = check(rows == 1) { "The database does not match what was read" }
}

/** Failures of the key are thrown, as are those of the table as a whole. */
internal suspend fun FinanceStore.readRules(db: SQLiteDatabase): RulesState.Ready {
    val rules = mutableListOf<StoredRule>()
    val unreadable = mutableListOf<UnreadableRule>()
    for (row in ruleRows(db)) {
        val (rule, institutionId) = readRule(db, row)
        if (rule == null) unreadable += UnreadableRule(row, institutionId) else rules += rule
    }
    return RulesState.Ready(rules, unreadable)
}

/**
 * By SQLite's own row number, which can be read even where a column cannot, in order. The table and
 * the index of the IDs are each asked, as a damaged file can have a rule in only one of them: the
 * index alone would leave it out unnoticed, and with it what it excludes.
 */
private fun ruleRows(db: SQLiteDatabase): List<Long> =
    (rows(db, "NOT INDEXED") + rows(db, "INDEXED BY $ID_INDEX ORDER BY id")).distinct().sorted()

private fun rows(db: SQLiteDatabase, from: String): List<Long> =
    db.rawQuery("SELECT rowid FROM $RULES $from", null).use {
        buildList { while (it.moveToNext()) add(it.getLong(0)) }
    }

private class RuleRow(val id: String, val institutionId: String, val revision: Long, val payload: ByteArray)

/** Null when the row cannot be fetched, not even at the second attempt. */
private fun fetch(db: SQLiteDatabase, row: Long): RuleRow? {
    val columns = arrayOf("id", "institution_id", "revision", "payload")
    // A damaged revision may convert to a number: its type is looked at.
    val selection = "rowid = $row AND typeof(revision) = 'integer'"
    repeat(2) {
        try {
            db.query(RULES, columns, selection, null, null, null, null).use {
                if (!it.moveToFirst()) return null
                // A damaged row can read as NULL; without the checks that would pass for a failure of the key.
                return RuleRow(it.getString(0)!!, it.getString(1)!!, it.getLong(2), it.getBlob(3)!!)
            }
        } catch (_: RuntimeException) {
        }
    }
    return null
}

/** [rule] is null when the row cannot be read; [institutionId] as in [UnreadableRule] then. */
private data class Reading(val rule: StoredRule?, val institutionId: InstitutionId? = null)

/** A row that cannot be read or is at odds with its payload stays there. */
private suspend fun FinanceStore.readRule(db: SQLiteDatabase, rowId: Long): Reading {
    fun unreadable() = Reading(null, institutionOf(db, rowId))

    val row = fetch(db, rowId) ?: return unreadable()
    val plaintext = try {
        decrypt(row.payload, RecordPurpose.RULE, row.id)
    } catch (_: AEADBadTagException) {
        return unreadable()
    } catch (_: IllegalArgumentException) {
        return unreadable()
    }
    return try {
        // Strict: an unknown field would be dropped by the next change. The messages of the parser
        // quote the payload, so nothing of a failure is kept.
        val rule = Json.decodeFromString(Rule.serializer(), plaintext.toString(Charsets.UTF_8))
        val sound = rule.version == RULE_VERSION && rule.id.value == row.id && structureErrors(rule).isEmpty()
        when {
            // The column is proven wrong, and which of the two is right is not known.
            rule.institutionId.value != row.institutionId -> Reading(null)
            sound -> Reading(StoredRule(rule, row.revision))
            else -> unreadable()
        }
    } catch (_: Exception) {
        unreadable()
    }
}

private fun institutionOf(db: SQLiteDatabase, row: Long): InstitutionId? = try {
    db.query(RULES, arrayOf("institution_id"), "rowid = $row", null, null, null, null).use {
        if (it.moveToFirst()) InstitutionId(it.getString(0)!!) else null
    }
} catch (_: RuntimeException) {
    null
}
