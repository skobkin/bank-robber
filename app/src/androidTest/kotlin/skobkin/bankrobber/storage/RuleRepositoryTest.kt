package skobkin.bankrobber.storage

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.model.LosslessJson
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuleRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-rules-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val journal = File(context.noBackupFilesDir, "$name.db-journal")
    private val keys = KeystoreKeySource(name)
    private val stores = mutableListOf<FinanceStore>()

    private var clock = 1_000_000L
    private var fault = Fault.NONE

    /** Runs inside every change of a rule, before it is committed. */
    private var beforeCommit: () -> Unit = {}

    /** Runs in place of a commit that fails without committing. */
    private var insteadOfCommit: () -> Unit = {}

    private val institution = InstitutionId.random()
    private val other = InstitutionId.random()

    /** What a commit does besides, or instead of, committing. */
    private enum class Fault { NONE, FAILS_AFTERWARDS, FAILS_INSTEAD }

    private class Open(
        val store: FinanceStore,
        val finance: SqliteFinanceRepository,
        val rules: SqliteRuleRepository,
    )

    @After
    fun cleanUp() {
        runBlocking { stores.forEach { it.close() } }
        SQLiteDatabase.deleteDatabase(file)
        keys.delete()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(120_000) { block() } }

    private fun open(source: KeySource = keys): Open {
        val store = FinanceStore(context, file, source, Dispatchers.IO).also { stores += it }
        val rules = SqliteRuleRepository(store, { clock }) { db, write ->
            if (fault == Fault.FAILS_INSTEAD) {
                insteadOfCommit()
            } else {
                store.transaction(db) {
                    write()
                    beforeCommit()
                }
            }
            if (fault != Fault.NONE) throw SQLiteDiskIOException("commit")
        }
        return Open(store, SqliteFinanceRepository(store, events = null), rules)
    }

    private suspend fun stocked(source: KeySource = keys) = open(source).also { app ->
        app.finance.update {
            it.addInstitution(institution, "Example Bank", null).addInstitution(other, "Other Example Bank", null)
        }
    }

    private fun rule(
        ruleName: String = "Card purchase",
        at: InstitutionId = institution,
        packageName: String = "com.example.bank",
        id: RuleId = RuleId.random(),
    ) = Rule(
        id = id,
        name = ruleName,
        institutionId = at,
        packageName = packageName,
        purpose = Purpose.OPERATION,
        all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("Paid"))),
        reads = listOf(Read(setOf(SourceField.TEXT), listOf(Option(Pattern(template = "Paid {booked}"))))),
    )

    /** Structurally sound, but larger than a rule may be saved. */
    private fun oversized(id: RuleId) = rule(id = id).let { rule ->
        val texts = List(20) { "x".repeat(200) }
        rule.copy(all = List(20) { Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, texts) })
    }

    private val Open.ready get() = rules.state.value as RulesState.Ready

    private val FinanceRepository.ready get() = state.value as FinanceState.Ready

    private fun <T> database(block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    private fun sql(statement: String, vararg arguments: Any) = database { it.execSQL(statement, arguments) }

    /** Every row of the rules, byte by byte. */
    private fun rows(): List<String> = database { db ->
        db.rawQuery("SELECT id, institution_id, revision, payload FROM rules ORDER BY rowid", null).use {
            buildList {
                while (it.moveToNext()) {
                    val clear = (0..2).joinToString("|") { column -> it.getString(column) }
                    add("$clear|${it.getBlob(3).contentToString()}")
                }
            }
        }
    }

    private fun row(id: RuleId): Long = database {
        DatabaseUtils.longForQuery(it, "SELECT rowid FROM rules WHERE id = ?", arrayOf(id.value))
    }

    private fun encoded(rule: Rule) = LosslessJson.encode(Rule.serializer(), rule)

    /** Puts [json] where the payload of a rule was, sealed as the repository would. */
    private fun reseal(id: RuleId, json: String) {
        val payload = RecordCipher(keys.find()!!).encrypt(json.toByteArray(), RecordPurpose.RULE, id.value)
        sql("UPDATE rules SET payload = ? WHERE id = ?", payload, id.value)
    }

    private fun damage(id: RuleId) = sql("UPDATE rules SET payload = x'00' WHERE id = ?", id.value)

    private inline fun <reified E : Exception> failure(block: () -> Unit): E {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("$error", error is E)
        return error as E
    }

    // Saving and the revision.

    @Test
    fun nothingIsOpenedUntilItIsAskedFor() = test {
        val app = open()
        assertEquals(RulesState.Loading, app.rules.state.value)
        assertFalse(file.exists())
        app.rules.open()
        assertEquals(RulesState.Ready(emptyList()), app.rules.state.value)
    }

    @Test
    fun aSavedRuleSurvivesReopeningWithTheTimeOfTheStore() = test {
        val app = stocked()
        val drafted = rule("Half \uD83D").copy(editedAt = 5, enabled = false)
        val stored = app.rules.save(drafted, null)
        assertEquals(StoredRule(drafted.copy(editedAt = clock), 1), stored)
        assertEquals(listOf(stored), app.ready.rules)

        clock += 10
        val changed = app.rules.save(stored.rule.copy(name = "Renamed", institutionId = other), 1)
        assertEquals(StoredRule(drafted.copy(name = "Renamed", institutionId = other, editedAt = clock), 2), changed)
        app.store.close()
        val reopened = open()
        reopened.rules.open()
        assertEquals(RulesState.Ready(listOf(changed)), reopened.rules.state.value)
    }

    @Test
    fun switchingARuleLeavesItsContentAndTimeAlone() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        clock += 10
        val off = app.rules.setEnabled(stored.rule.id, 1, false)
        assertEquals(StoredRule(stored.rule.copy(enabled = false), 2), off)
        val before = rows()
        assertEquals(off, app.rules.setEnabled(stored.rule.id, 2, false))
        assertEquals(before, rows())
        assertEquals(listOf(off), app.ready.rules)
    }

    @Test
    fun aDeletedRuleIsGone() = test {
        val app = stocked()
        val kept = app.rules.save(rule("Kept"), null)
        val stored = app.rules.save(rule(), null)
        app.rules.delete(stored.rule.id, 1)
        assertEquals(listOf(kept), app.ready.rules)
        assertEquals(1, rows().size)
        failure<RuleGoneException> { app.rules.delete(stored.rule.id, 1) }
        failure<RuleGoneException> { app.rules.save(stored.rule, 1) }
        failure<RuleGoneException> { app.rules.setEnabled(stored.rule.id, 1, false) }
    }

    @Test
    fun aChangeOnAnOldRevisionIsStaleAndChangesNothing() = test {
        val app = stocked()
        val first = app.rules.save(rule(), null)
        val second = app.rules.save(first.rule.copy(name = "First"), 1)
        val before = rows()
        failure<StaleRuleException> { app.rules.save(first.rule.copy(name = "Second"), 1) }
        failure<StaleRuleException> { app.rules.setEnabled(first.rule.id, 1, false) }
        failure<StaleRuleException> { app.rules.delete(first.rule.id, 1) }
        // As new, under an ID that is taken.
        failure<StaleRuleException> { app.rules.save(first.rule, null) }
        assertEquals(before, rows())
        assertEquals(listOf(second), app.ready.rules)
    }

    @Test
    fun repositoriesOnOneStoreSeeTheSameRules() = test {
        val app = stocked()
        val second = SqliteRuleRepository(app.store)
        val stored = app.rules.save(rule(), null)
        assertEquals(RulesState.Ready(listOf(stored)), second.state.value)
        second.save(stored.rule.copy(name = "From the second"), 1)
        failure<StaleRuleException> { app.rules.save(stored.rule.copy(name = "From the first"), 1) }
        assertEquals("From the second", app.ready.rules.single().rule.name)
    }

    @Test
    fun savingRefusesAnUnsoundRuleAndOneWithoutItsInstitution() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        val before = rows()
        val blank = failure<InvalidRuleException> { app.rules.save(rule(" "), null) }
        assertEquals(listOf(RuleError(RulePlace.Name, RuleProblem.Blank)), blank.errors)
        val large = failure<InvalidRuleException> { app.rules.save(oversized(stored.rule.id), 1) }
        assertEquals(listOf(RuleError(RulePlace.Whole, RuleProblem.TooLarge)), large.errors)
        failure<IllegalArgumentException> { app.rules.save(rule().copy(version = 2), null) }
        failure<RuleInstitutionGoneException> { app.rules.save(rule(at = InstitutionId.random()), null) }
        failure<RuleInstitutionGoneException> {
            app.rules.save(stored.rule.copy(institutionId = InstitutionId.random()), 1)
        }
        assertEquals(before, rows())
    }

    @Test
    fun oneAppOfAnInstitutionHoldsAHundredRules() = test {
        val app = stocked()
        repeat(RuleLimits.RULES_PER_SOURCE) { app.rules.save(rule("Rule $it"), null) }
        val full = listOf(RuleError(RulePlace.Whole, RuleProblem.TooMany(RuleLimits.RULES_PER_SOURCE)))
        assertEquals(full, failure<InvalidRuleException> { app.rules.save(rule(), null) }.errors)

        val elsewhere = app.rules.save(rule(packageName = "com.example.other"), null)
        val moved = elsewhere.rule.copy(packageName = "com.example.bank")
        assertEquals(full, failure<InvalidRuleException> { app.rules.save(moved, 1) }.errors)
        app.rules.save(rule(at = other), null)
        // One of the hundred can still be changed.
        app.rules.save(app.ready.rules.first().rule.copy(name = "Changed"), 1)

        app.store.close()
        val reopened = open()
        reopened.rules.open()
        assertEquals(RuleLimits.RULES_PER_SOURCE + 2, reopened.ready.rules.size)
        assertEquals(emptyList<UnreadableRule>(), reopened.ready.unreadable)
    }

    @Test
    fun aRuleOfADeletedInstitutionStaysReadable() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        app.finance.update { it.deleteInstitution(institution) }
        app.store.close()
        val reopened = open()
        reopened.rules.open()
        assertEquals(listOf(stored), reopened.ready.rules)
        val off = reopened.rules.setEnabled(stored.rule.id, 1, false)
        failure<RuleInstitutionGoneException> { reopened.rules.save(off.rule, 2) }
        reopened.rules.delete(stored.rule.id, 2)
    }

    // What is on the disk.

    private fun ByteArray.holds(needle: ByteArray) =
        (0..size - needle.size).any { at -> needle.indices.all { this[at + it] == needle[it] } }

    @Test
    fun neitherTheFileNorItsJournalHoldsATextOfARule() = test {
        val app = stocked()
        val secrets = listOf("Zzsecretname", "com.example.zzsecretpackage", "Zzsecretpattern", "Zzsecretword")
        val rule = rule(secrets[0], packageName = secrets[1]).copy(
            all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf(secrets[3]))),
            reads = listOf(Read(setOf(SourceField.TEXT), listOf(Option(Pattern(template = "${secrets[2]} {booked}"))))),
        )
        var journals = 0
        fun check(path: File) {
            val bytes = path.readBytes()
            for (secret in secrets) assertFalse("$secret in ${path.name}", bytes.holds(secret.toByteArray()))
        }
        beforeCommit = {
            assertTrue("no journal", journal.length() > 0)
            check(journal)
            journals++
        }
        app.rules.save(rule, null)
        // The journal of a change keeps the pages as they were.
        app.rules.setEnabled(rule.id, 1, false)
        app.rules.delete(rule.id, 2)
        app.rules.save(rule, null)
        assertEquals(4, journals)
        app.store.close()
        check(file)
        if (journal.exists()) check(journal)
    }

    // Rows that cannot be read.

    @Test
    fun aRowThatIsNotAsItWasSavedIsUnreadableAndKept() = test {
        val app = stocked()
        val ids = List(9) { app.rules.save(rule("Rule $it"), null).rule.id }
        val good = app.rules.save(rule("Good"), null)
        val large = app.rules.save(rule("Large"), null)
        val saved = app.ready.rules.associateBy { it.rule.id }
        fun json(id: RuleId) = encoded(saved.getValue(id).rule)
        app.store.close()

        damage(ids[0])
        reseal(ids[1], json(ids[1]).replace("\"version\":1", "\"version\":2"))
        reseal(ids[2], json(ids[2]).dropLast(1) + ",\"later\":true}")
        reseal(ids[3], json(ids[4]))
        reseal(ids[4], encoded(saved.getValue(ids[4]).rule.copy(all = emptyList())))
        sql("UPDATE rules SET institution_id = ? WHERE id = ?", other.value, ids[5].value)
        sql("UPDATE rules SET institution_id = 'damaged' WHERE id = ?", ids[6].value)
        sql("UPDATE rules SET revision = 'x' WHERE id = ?", ids[7].value)
        // A payload that was sealed for another rule.
        val copy = "UPDATE rules SET payload = (SELECT payload FROM rules WHERE id = ?) WHERE id = ?"
        sql(copy, ids[7].value, ids[8].value)
        // Too large to be saved, which is not asked when reading.
        reseal(large.rule.id, encoded(oversized(large.rule.id)))
        val expected = ids.mapIndexed { index, id ->
            // The payload of the fifth proves its column wrong, which no other damage does.
            val named = if (index == 5 || index == 6) null else institution
            UnreadableRule(row(id), named)
        }
        val before = rows()

        val reopened = open()
        reopened.rules.open()
        assertEquals(listOf(good, StoredRule(oversized(large.rule.id), 1)), reopened.ready.rules)
        assertEquals(expected, reopened.ready.unreadable)
        assertFalse(reopened.finance.ready.readOnly)
        reopened.finance.update { it.addInstitution(InstitutionId.random(), "Third Example Bank", null) }
        failure<UnreadableRuleException> { reopened.rules.save(saved.getValue(ids[0]).rule, 1) }
        failure<UnreadableRuleException> { reopened.rules.setEnabled(ids[0], 1, false) }
        failure<UnreadableRuleException> { reopened.rules.delete(ids[0], 1) }
        failure<StaleRuleException> { reopened.rules.save(saved.getValue(ids[0]).rule, null) }
        assertEquals(before, rows())
        val off = StoredRule(oversized(large.rule.id).copy(enabled = false), 2)
        assertEquals(off, reopened.rules.setEnabled(large.rule.id, 1, false))
    }

    @Test
    fun aRowThatReadsAsNullHasNoInstitutionAndCanBeDeleted() = test {
        val app = stocked()
        app.rules.save(rule(), null)
        val kept = app.rules.save(rule("Kept"), null)
        app.store.close()
        zeroFirstRecordHeader(file, "rules")

        val reopened = open()
        reopened.rules.open()
        val damaged = reopened.ready.unreadable.single()
        assertNull(damaged.institutionId)
        assertEquals(listOf(kept), reopened.ready.rules)
        reopened.rules.deleteUnreadable(damaged.row)
        assertEquals(RulesState.Ready(listOf(kept)), reopened.rules.state.value)
        // The file is whole again.
        reopened.store.retry()
        assertEquals(RulesState.Ready(listOf(kept)), reopened.rules.state.value)
        assertEquals("ok", database { DatabaseUtils.stringForQuery(it, "PRAGMA integrity_check", null) })
        reopened.rules.save(rule("Added"), null)
    }

    /** Where SQLite does not notice that its index disagrees with the record, an entry could stay behind. */
    @Test
    fun deletingTheLastRuleLeavesNothingThatNeedsTheKey() = test {
        val app = stocked()
        app.rules.save(rule(), null)
        app.finance.update { it.deleteInstitution(institution).deleteInstitution(other) }
        app.store.close()
        zeroFirstRecordHeader(file, "rules")
        val reopened = open()
        reopened.rules.open()

        reopened.rules.deleteUnreadable(reopened.ready.unreadable.single().row)
        reopened.store.close()

        assertEquals("ok", database { DatabaseUtils.stringForQuery(it, "PRAGMA integrity_check", null) })
        keys.delete()
        val last = open()
        last.rules.open()
        assertEquals(RulesState.Ready(emptyList()), last.rules.state.value)
    }

    /**
     * Puts the root page of [name], the table of rules or the index of their IDs, back to what it was
     * before [add]: what was added is then only in the other one.
     */
    private suspend fun putBack(name: String, add: suspend () -> Unit) {
        val (size, root) = database {
            DatabaseUtils.longForQuery(it, "PRAGMA page_size", null) to
                DatabaseUtils.longForQuery(it, "SELECT rootpage FROM sqlite_master WHERE name = '$name'", null)
        }
        val page = ByteArray(size.toInt())
        RandomAccessFile(file, "r").use {
            it.seek((root - 1) * size)
            it.readFully(page)
        }
        add()
        RandomAccessFile(file, "rw").use {
            it.seek((root - 1) * size)
            it.write(page)
        }
    }

    @Test
    fun aRowThatOnlyTheIndexKnowsIsUnreadableAndCanBeDeleted() = test {
        val app = stocked()
        val kept = app.rules.save(rule("Kept"), null)
        app.store.close()
        val lost = rule("Lost")
        putBack("rules") {
            app.rules.save(lost, null)
            app.store.close()
        }

        val reopened = open()
        reopened.rules.open()
        val entry = reopened.ready.unreadable.single()
        assertNull(entry.institutionId)
        assertEquals(listOf(kept), reopened.ready.rules)
        failure<StaleRuleException> { reopened.rules.save(lost, null) }
        failure<UnreadableRuleException> { reopened.rules.delete(lost.id, 1) }

        // A new rule must not take the number of the lost one and hide it.
        val added = reopened.rules.save(rule("Added"), null)
        reopened.store.retry()
        assertEquals(RulesState.Ready(listOf(kept, added), listOf(entry)), reopened.rules.state.value)

        fault = Fault.FAILS_INSTEAD
        failure<SQLiteDiskIOException> { reopened.rules.deleteUnreadable(entry.row) }
        assertEquals(listOf(entry), reopened.ready.unreadable)
        fault = Fault.FAILS_AFTERWARDS
        reopened.rules.deleteUnreadable(entry.row)
        assertEquals(RulesState.Ready(listOf(kept, added)), reopened.rules.state.value)
        reopened.store.retry()
        assertEquals(RulesState.Ready(listOf(kept, added)), reopened.rules.state.value)
        assertEquals("ok", database { DatabaseUtils.stringForQuery(it, "PRAGMA integrity_check", null) })
    }

    private suspend fun reread() = open().also { it.rules.open() }

    /** Deletes every unreadable row, one by one, each time from what a fresh store lists. */
    private suspend fun deleteOneByOne(rows: List<Long>) {
        val expected = rows.map { UnreadableRule(it, null) }
        for (index in expected.indices) {
            val app = reread()
            assertEquals(expected.drop(index), app.ready.unreadable)
            app.rules.deleteUnreadable(expected[index].row)
            assertEquals(expected.drop(index + 1), app.ready.unreadable)
            app.store.close()
        }
        assertEquals("ok", database { DatabaseUtils.stringForQuery(it, "PRAGMA integrity_check", null) })
        // Nothing is left that needs the key.
        val app = reread()
        app.finance.update { it.deleteInstitution(institution).deleteInstitution(other) }
        app.store.close()
        keys.delete()
        assertEquals(RulesState.Ready(emptyList()), reread().rules.state.value)
    }

    @Test
    fun deletingAZeroedRowKeepsTheOneThatOnlyTheIndexKnows() = test {
        val app = stocked()
        app.rules.save(rule("Zeroed"), null)
        app.store.close()
        putBack("rules") {
            app.rules.save(rule("Lost"), null)
            app.store.close()
        }
        zeroFirstRecordHeader(file, "rules")

        deleteOneByOne(listOf(1, 2))
    }

    @Test
    fun deletingOneOfTwoRowsThatOnlyTheIndexKnowsKeepsTheOther() = test {
        val app = stocked()
        app.store.close()
        putBack("rules") {
            app.rules.save(rule("Lost"), null)
            app.rules.save(rule("Lost too"), null)
            app.store.close()
        }

        deleteOneByOne(listOf(1, 2))
    }

    @Test
    fun aDeletionThatCannotKeepTheOtherLostRowsChangesNothing() = test {
        val app = stocked()
        app.store.close()
        putBack("rules") {
            app.rules.save(rule("Lost"), null)
            app.rules.save(rule("Lost too"), null)
            app.store.close()
        }
        // Takes the ID under which the second one would be kept.
        sql("INSERT INTO rules (rowid, id, institution_id, revision, payload) VALUES (9, 'lost 2', '', 0, x'')")
        val reopened = reread()
        val state = reopened.rules.state.value

        assertTrue(runCatching { reopened.rules.deleteUnreadable(1) }.isFailure)
        assertEquals(state, reopened.rules.state.value)
    }

    @Test
    fun aRuleThatTheIndexLacksIsNotReportedAsDeleted() = test {
        val app = stocked()
        app.store.close()
        var saved: StoredRule? = null
        putBack("sqlite_autoindex_rules_1") {
            saved = app.rules.save(rule(), null)
            app.store.close()
        }
        val reopened = reread()
        val stored = checkNotNull(saved)
        val before = rows()

        assertTrue(runCatching { reopened.rules.delete(stored.rule.id, 1) }.isFailure)
        assertEquals(listOf(stored), reopened.ready.rules)
        assertEquals(before, rows())
    }

    @Test
    fun onlyARowThatIsStillUnreadableIsDeletedByItsNumber() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        val kept = app.rules.save(rule("Kept"), null)
        app.store.close()
        val sound = encoded(stored.rule)
        damage(stored.rule.id)
        val reopened = open()
        reopened.rules.open()
        val damaged = reopened.ready.unreadable.single()

        // Readable again since it was read: nothing is deleted, and the state says so.
        reseal(stored.rule.id, sound)
        failure<StaleRuleException> { reopened.rules.deleteUnreadable(damaged.row) }
        assertEquals(RulesState.Ready(listOf(stored, kept)), reopened.rules.state.value)
        failure<StaleRuleException> { reopened.rules.deleteUnreadable(row(kept.rule.id)) }
        assertEquals(2, rows().size)

        // Damaged again, but not shown as unreadable yet.
        damage(stored.rule.id)
        failure<StaleRuleException> { reopened.rules.deleteUnreadable(damaged.row) }
        assertEquals(2, rows().size)
        reopened.store.retry()
        reopened.rules.deleteUnreadable(damaged.row)
        assertEquals(RulesState.Ready(listOf(kept)), reopened.rules.state.value)
        assertEquals(1, rows().size)
        failure<RuleGoneException> { reopened.rules.deleteUnreadable(damaged.row) }
    }

    @Test
    fun unreadableCatalogRecordsDoNotBlockRules() = test {
        val app = stocked()
        app.finance.update {
            it.addCustomCurrency(CurrencyId.random(), CurrencyDetails("POINTS", "Bonus points", null, 0))
        }
        app.store.close()
        sql("UPDATE currencies SET payload = x'00'")
        val reopened = open()
        reopened.rules.open()
        assertTrue(reopened.finance.ready.readOnly)
        val stored = reopened.rules.save(rule(), null)
        reopened.rules.setEnabled(stored.rule.id, 1, false)
        reopened.rules.delete(stored.rule.id, 2)
    }

    @Test
    fun aRuleOfAnUnreadableInstitutionIsNotSaidToHaveLostIt() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        app.store.close()
        sql("UPDATE institutions SET payload = x'00' WHERE id = ?", institution.value)
        val reopened = open()
        reopened.rules.open()
        val before = rows()

        failure<RuleInstitutionUnreadableException> { reopened.rules.save(rule(), null) }
        failure<RuleInstitutionUnreadableException> { reopened.rules.save(stored.rule, 1) }
        failure<RuleInstitutionGoneException> { reopened.rules.save(rule(at = InstitutionId.random()), null) }
        assertEquals(before, rows())
        reopened.rules.save(rule(at = other), null)
    }

    @Test
    fun aDamagedTableOfRulesLeavesTheCatalogUsable() = test {
        val app = stocked()
        app.rules.save(rule(), null)
        val draft = Transaction(TransactionId.random(), createdAt = 0, editedAt = 0, review = Review.DRAFT)
        SqliteTransactionRepository(app.store).save(TransactionEdit(draft, null, SaveAs.KEEP))
        app.store.close()
        val (size, root) = database {
            DatabaseUtils.longForQuery(it, "PRAGMA page_size", null) to
                DatabaseUtils.longForQuery(it, "SELECT rootpage FROM sqlite_master WHERE name = 'rules'", null)
        }
        RandomAccessFile(file, "rw").use {
            it.seek((root - 1) * size)
            it.write(ByteArray(size.toInt()))
        }
        val bytes = file.readBytes()

        val reopened = open()
        reopened.rules.open()
        assertEquals(RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE), reopened.rules.state.value)
        assertEquals(2, reopened.finance.ready.catalog.institutions.size)
        assertFalse(reopened.finance.ready.readOnly)
        assertTrue(runCatching { reopened.rules.save(rule(), null) }.isFailure)
        assertTrue(bytes.contentEquals(file.readBytes()))

        val third = InstitutionId.random()
        reopened.finance.update { it.addInstitution(third, "Third Example Bank", null) }
        assertTrue(third in reopened.finance.ready.catalog.institutions)
        val transactions = SqliteTransactionRepository(reopened.store)
        assertTrue(transactions.find(draft.id) is TransactionLookup.Found)
        val added = transactions.save(TransactionEdit(draft.copy(id = TransactionId.random()), null, SaveAs.KEEP))
        assertEquals(TransactionLookup.Found(added, emptySet(), emptySet(), 0), transactions.find(added.transaction.id))
    }

    // Commits that fail.

    @Test
    fun aFailedCommitThatArrivedCountsAsSaved() = test {
        val app = stocked()
        val damaged = app.rules.save(rule("Damaged"), null).rule.id
        app.store.close()
        damage(damaged)
        app.store.retry()
        fault = Fault.FAILS_AFTERWARDS

        val stored = app.rules.save(rule(), null)
        val changed = app.rules.save(stored.rule.copy(name = "Changed"), 1)
        val off = app.rules.setEnabled(stored.rule.id, 2, false)
        assertEquals(StoredRule(changed.rule.copy(enabled = false), 3), off)
        assertEquals(listOf(off), app.ready.rules)
        app.rules.delete(stored.rule.id, 3)
        assertEquals(emptyList<StoredRule>(), app.ready.rules)
        app.rules.deleteUnreadable(app.ready.unreadable.single().row)
        assertEquals(RulesState.Ready(emptyList()), app.rules.state.value)
        assertEquals(emptyList<String>(), rows())
    }

    @Test
    fun aCommitThatDidNotArriveChangesNothing() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        val damaged = app.rules.save(rule("Damaged"), null).rule.id
        app.store.close()
        damage(damaged)
        app.store.retry()
        val before = rows()
        val state = app.rules.state.value
        fault = Fault.FAILS_INSTEAD

        failure<SQLiteDiskIOException> { app.rules.save(rule("New"), null) }
        failure<SQLiteDiskIOException> { app.rules.save(stored.rule.copy(name = "Changed"), 1) }
        failure<SQLiteDiskIOException> { app.rules.setEnabled(stored.rule.id, 1, false) }
        failure<SQLiteDiskIOException> { app.rules.delete(stored.rule.id, 1) }
        failure<SQLiteDiskIOException> { app.rules.deleteUnreadable(row(damaged)) }
        assertEquals(before, rows())
        assertEquals(state, app.rules.state.value)
    }

    @Test
    fun aRuleThatCanNoLongerBeReadDoesNotCountAsDeleted() = test {
        val app = stocked()
        val stored = app.rules.save(rule(), null)
        insteadOfCommit = { damage(stored.rule.id) }
        fault = Fault.FAILS_INSTEAD

        failure<SQLiteDiskIOException> { app.rules.delete(stored.rule.id, 1) }

        assertEquals(listOf(UnreadableRule(row(stored.rule.id), institution)), app.ready.unreadable)
    }

    // The key.

    /** Nothing but a rule: its institution was deleted after it was saved. */
    private suspend fun onlyRules() {
        val app = stocked()
        app.rules.save(rule(), null)
        app.finance.update { it.deleteInstitution(institution).deleteInstitution(other) }
        app.store.close()
    }

    private suspend fun assertKeyProblem(source: FlakyKeySource, problem: StorageProblem) {
        val before = rows()
        val app = open(source)
        app.rules.open()
        assertEquals(RulesState.Unavailable(problem), app.rules.state.value)
        assertEquals(FinanceState.Unavailable(problem), app.finance.state.value)
        assertTrue(runCatching { app.finance.update { it.addInstitution(institution, "New", null) } }.isFailure)
        assertTrue(runCatching { app.rules.save(rule(), null) }.isFailure)
        app.finance.retry()
        assertEquals(RulesState.Unavailable(problem), app.rules.state.value)
        assertEquals("never creates or replaces the key", 0, source.created)
        app.store.close()
        assertEquals(before, rows())
    }

    @Test
    fun aMissingKeyWithOnlyRulesIsReportedAndNeverReplaced() = test {
        onlyRules()
        keys.delete()
        assertKeyProblem(FlakyKeySource(keys), StorageProblem.KEY_LOST)
        assertNull(keys.find())
    }

    @Test
    fun anUnusableKeyWithOnlyRulesIsReportedAndNeverReplaced() = test {
        onlyRules()
        assertKeyProblem(FlakyKeySource(keys).apply { unusable = true }, StorageProblem.KEYSTORE_UNAVAILABLE)
    }

    /** Reading it never comes to the key, so only the count of the rows can tell that one is needed. */
    @Test
    fun aMissingKeyIsReportedForARuleThatCannotEvenBeRead() = test {
        onlyRules()
        zeroFirstRecordHeader(file, "rules")
        keys.delete()
        val source = FlakyKeySource(keys)
        val app = open(source)
        app.rules.open()
        assertEquals(RulesState.Unavailable(StorageProblem.KEY_LOST), app.rules.state.value)
        assertEquals(0, source.created)
    }

    @Test
    fun erasingTheFinancialDataRemovesTheRules() = test {
        onlyRules()
        keys.delete()
        val app = open()
        app.rules.open()
        app.finance.reset()
        assertEquals(RulesState.Ready(emptyList()), app.rules.state.value)
        assertEquals(emptyList<String>(), rows())
    }
}
