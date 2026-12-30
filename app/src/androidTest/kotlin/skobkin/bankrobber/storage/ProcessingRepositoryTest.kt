package skobkin.bankrobber.storage

import org.junit.Assert.assertThrows
import android.database.sqlite.SQLiteException
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import java.io.File
import java.util.UUID
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class ProcessingRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-processing-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val eventFile = File(context.noBackupFilesDir, "$name-events.db")
    private val keys = KeystoreKeySource(name)
    private val eventKeys = KeystoreKeySource("$name-events")
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val opened = mutableListOf<Open>()

    private val bank = InstitutionId.random()
    private val wallet = InstitutionId.random()

    /** What the commit with this number does besides, or instead of, committing. */
    private var faults = mutableMapOf<Int, Fault>()
    private var commits = 0
    private var beforeCommit: () -> Unit = {}

    private enum class Fault { FAILS_AFTERWARDS, FAILS_INSTEAD, DIES_AFTERWARDS }

    /** Stands for the process being killed: nothing handles it. */
    private class Killed : Error()

    /** The real event history, which can be made to fail and be watched. */
    private class Events(private val real: SqliteEventRepository) : EventRepository by real {
        @Volatile var down = false

        /** As after a start of the process, when nothing was read yet. */
        @Volatile var cold = false

        /** Runs after a position was read. */
        var afterPosition: suspend () -> Unit = {}
        var afterRead: suspend () -> Unit = {}
        var positions = 0
        val reads = mutableListOf<EventPosition?>()

        override suspend fun position(): EventPosition? {
            positions++
            val position = if (down) null else real.position()
            afterPosition()
            return position
        }

        override fun lastKnown(): EventPosition? = if (cold) null else real.lastKnown()

        override suspend fun after(position: EventPosition?, limit: Int): EventRead {
            reads += position
            val read = if (down) EventRead.Unavailable else real.after(position, limit)
            afterRead()
            return read
        }

        suspend fun close() = real.close()
    }

    private class Open(
        val store: FinanceStore,
        val finance: SqliteFinanceRepository,
        val processing: SqliteProcessingRepository,
        val events: Events,
    )

    @After
    fun cleanUp() {
        runBlocking { opened.forEach { close(it) } }
        scope.cancel()
        SQLiteDatabase.deleteDatabase(file)
        SQLiteDatabase.deleteDatabase(eventFile)
        keys.delete()
        eventKeys.delete()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(180_000) { block() } }

    private fun open(source: KeySource = keys): Open {
        val store = FinanceStore(context, file, source, Dispatchers.IO)
        val events = Events(SqliteEventRepository(context, scope, eventFile, eventKeys))
        val commit: (SQLiteDatabase, () -> Unit) -> Unit = { db, write ->
            beforeCommit()
            val fault = faults[++commits]
            if (fault != Fault.FAILS_INSTEAD) store.transaction(db, write)
            when (fault) {
                null -> Unit
                Fault.DIES_AFTERWARDS -> throw Killed()
                else -> throw SQLiteDiskIOException("commit")
            }
        }
        val finance = SqliteFinanceRepository(store, events, commit)
        val processing = SqliteProcessingRepository(store, events, NoLookupSource, { RESET_TIME }, commit)
        return Open(store, finance, processing, events).also { opened += it }
    }

    private suspend fun close(open: Open) {
        open.store.close()
        open.events.close()
    }

    private suspend fun restart(open: Open): Open {
        close(open)
        opened -= open
        return open().also { it.processing.open() }
    }

    /** Demo Bank and Demo Wallet, each with its own app. Nothing is on. */
    private suspend fun stocked(): Open = open().also { open ->
        open.finance.update {
            it.addInstitution(bank, "Demo Bank", null)
                .addInstitution(wallet, "Demo Wallet", null)
                .linkPackage(bank, BANK_APP)
                .linkPackage(wallet, WALLET_APP)
        }
    }

    private fun on(ids: List<InstitutionId> = listOf(bank)) =
        ProcessingSettings(institutions = ids.associateWith { ProcessingMode.PREPARE })

    private suspend fun Open.switch(settings: ProcessingSettings) = processing.change { settings }

    private fun event(
        packageName: String = BANK_APP,
        key: String = UUID.randomUUID().toString(),
        type: EventType = EventType.POSTED,
        summary: Boolean = false,
        time: Long = 2_000,
    ) = CapturedEvent(
        id = UUID.randomUUID().toString(), type = type, capturedAt = 1_000, timezoneId = "UTC",
        utcOffsetSeconds = 0, packageName = packageName, appLabel = null, key = key, notificationId = 1,
        tag = null, groupKey = null, group = null, isGroupSummary = summary, channelId = null, flags = 0,
        category = null, postTime = time, notificationWhen = time, removalReason = null, template = null,
        text = NotificationText(title = "Demo Bank", text = "Card payment"), extras = emptyList(),
    )

    private suspend fun Open.record(event: CapturedEvent = event()): String {
        events.append(event)
        return event.id
    }

    private suspend fun Open.drain(limit: Int = 16) {
        repeat(100) {
            when (processing.walk(limit)) {
                Walk.MORE -> Unit
                Walk.NOTHING -> return
                Walk.SWITCH_OPEN -> processing.completeSwitch()
                Walk.UNAVAILABLE -> error("unavailable")
            }
        }
        error("never done")
    }

    private fun <T> database(path: File = file, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    private fun SQLiteDatabase.strings(sql: String): List<String> = rawQuery(sql, null).use {
        buildList {
            while (it.moveToNext()) add((0 until it.columnCount).joinToString("|") { column -> it.getString(column) })
        }
    }

    /** The state of every decision row by event ID. */
    private fun rows(): Map<String, DecisionState> = database { db ->
        db.strings("SELECT event_id, state FROM event_decisions").associate {
            it.substringBefore('|') to DecisionState.valueOf(it.substringAfter('|'))
        }
    }

    private fun recordRows(): List<String> = database { it.strings("SELECT id, revision, hex(payload) FROM processing") }

    private suspend fun Open.found(id: String) = processing.decision(id) as DecisionLookup.Found

    private val Open.ready get() = processing.state.value as ProcessingState.Ready

    /** Adds a row as the owner's manual link would. */
    private fun decide(id: String, decision: Decision = Decision(), state: DecisionState = DecisionState.DONE) {
        val json = LosslessJson.encode(Decision.serializer(), decision).toByteArray()
        val payload = RecordCipher(checkNotNull(keys.find())).encrypt(json, RecordPurpose.DECISION, id)
        database { it.execSQL("INSERT INTO event_decisions VALUES (?, ?, 1, ?)", arrayOf<Any>(id, state.name, payload)) }
    }

    private fun damageRecord() = database { it.execSQL("UPDATE processing SET payload = x'0102'") }

    private fun damageDecision(id: String) =
        database { it.execSQL("UPDATE event_decisions SET payload = x'0102' WHERE event_id = ?", arrayOf(id)) }

    /** Makes a stored event unreadable and returns what undoes that. */
    private fun damageEvent(id: String, loseId: Boolean = false): () -> Unit {
        val (seq, payload) = database(eventFile) { db ->
            db.rawQuery("SELECT seq, payload FROM events WHERE uuid = ?", arrayOf(id)).use {
                check(it.moveToFirst())
                it.getLong(0) to it.getBlob(1)
            }
        }
        database(eventFile) {
            it.execSQL("UPDATE events SET payload = x'0102' WHERE seq = $seq")
            if (loseId) it.execSQL("UPDATE events SET uuid = 'row $seq' WHERE seq = $seq")
        }
        return {
            database(eventFile) {
                it.execSQL("UPDATE events SET uuid = ?, payload = ? WHERE seq = $seq", arrayOf<Any>(id, payload))
            }
        }
    }

    // Off and on

    @Test
    fun withoutOptInNothingIsReadOrWritten() = test {
        val open = stocked()
        open.record()
        assertEquals(Walk.NOTHING, open.processing.walk())
        open.switch(ProcessingSettings())
        assertEquals(ProcessingState.Ready(), open.processing.state.value)
        assertTrue(recordRows().isEmpty())
        assertTrue(rows().isEmpty())
        assertTrue(open.events.reads.isEmpty())
    }

    /** S02: history from before the opt-in is never looked at. */
    @Test
    fun whatWasRecordedBeforeSwitchingOnIsNeverListed() = test {
        val open = stocked()
        repeat(33) { open.record(event(if (it % 2 == 0) BANK_APP else WALLET_APP)) }
        open.switch(on(listOf(bank, wallet)))
        open.drain()
        open.drain()
        assertTrue(rows().isEmpty())
        val next = open.record()
        open.drain()
        assertEquals(mapOf(next to DecisionState.WAITING), rows())
        assertEquals(mapOf(DecisionState.WAITING to 1), open.ready.counts)
    }

    @Test
    fun removalsAndSummariesAreDoneAndAppsOfNoBankThatIsOnGetNoRow() = test {
        val open = stocked()
        open.switch(on())
        val posted = open.record(event(key = "k"))
        val removed = open.record(event(key = "k", type = EventType.REMOVED))
        val summary = open.record(event(summary = true))
        open.record(event(WALLET_APP))
        open.record(event("com.example.chat"))
        open.drain(limit = 2)
        assertEquals(
            mapOf(posted to DecisionState.WAITING, removed to DecisionState.DONE, summary to DecisionState.DONE),
            rows(),
        )
        val row = open.found(removed)
        assertEquals(listOf("REMOVAL"), row.decision.reasons)
        assertEquals(setOf(bank), row.decision.eligible)
        assertTrue(row.decision.byWalk)
        assertEquals(1L, row.revision)
    }

    @Test
    fun whatIsRecordedWhilePausedStaysOut() = test {
        val open = stocked()
        open.switch(on())
        val before = open.record()
        open.switch(on().copy(paused = true))
        open.record()
        open.drain()
        open.switch(on())
        val after = open.record()
        open.drain()
        assertEquals(mapOf(before to DecisionState.WAITING, after to DecisionState.WAITING), rows())
    }

    @Test
    fun aLinkAndTheArchiveSwitchAsTheSettingsDo() = test {
        val open = stocked()
        open.switch(on())
        open.finance.update { it.unlinkPackage(bank, BANK_APP) }
        open.record()
        open.finance.update { it.linkPackage(bank, BANK_APP) }
        val linked = open.record()
        open.finance.update { it.setInstitutionArchived(bank, true) }
        open.record()
        open.finance.update { it.setInstitutionArchived(bank, false) }
        val restored = open.record()
        open.drain()
        assertEquals(mapOf(linked to DecisionState.WAITING, restored to DecisionState.WAITING), rows())
    }

    @Test
    fun switchingOnIsRefusedWhileNoPositionCanBeReadAndOffNeverIs() = test {
        val open = stocked()
        open.switch(on())
        open.events.down = true
        assertTrue(runCatching { open.switch(on(listOf(bank, wallet))) }.exceptionOrNull() is EventsUnavailableException)
        assertEquals(on(), open.ready.settings)
        open.switch(on().copy(paused = true))
        assertTrue(open.ready.settings.paused)
        assertTrue(open.ready.switching)
        assertTrue("resuming is switching on", runCatching { open.switch(on()) }.isFailure)
        open.switch(ProcessingSettings())
        assertEquals(ProcessingSettings(), open.ready.settings)
    }

    @Test
    fun aCatalogChangeIsNotRefusedForTheEventHistory() = test {
        val open = stocked()
        open.switch(on())
        open.events.down = true
        open.finance.update { it.linkPackage(bank, "com.example.second") }
        assertTrue(open.ready.switching)
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        assertEquals(false, open.processing.completeSwitch())
        open.events.down = false
        assertEquals(true, open.processing.completeSwitch())
        val next = open.record(event("com.example.second"))
        open.drain()
        assertEquals(mapOf(next to DecisionState.WAITING), rows())
    }

    @Test
    fun aLinkThatNoPositionCouldBeNamedForStartsLaterAndTheOwnerIsTold() = test {
        val first = stocked()
        first.finance.update { it.unlinkPackage(bank, BANK_APP) }
        first.switch(on())
        val open = restart(first)
        open.events.down = true
        open.events.cold = true
        open.finance.update { it.linkPackage(bank, BANK_APP) }
        open.events.down = false
        val between = open.record()
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        assertTrue(open.processing.completeSwitch())
        assertTrue(open.ready.missed)
        val next = open.record()
        open.drain()
        assertEquals(mapOf(next to DecisionState.WAITING), rows())
        open.processing.lookForMissed()
        open.drain()
        assertEquals(mapOf(between to DecisionState.UNCERTAIN, next to DecisionState.WAITING), rows())
    }

    // Changes that were not switched

    /** Bank and wallet on, one event walked, and [change] stored while the record could not be read. */
    private suspend fun unswitched(change: (FinanceCatalog) -> FinanceCatalog): Pair<Open, String> {
        val open = stocked()
        open.switch(on(listOf(bank, wallet)))
        val walked = open.record()
        open.drain()
        hideRecord()
        open.finance.update(change)
        showRecord()
        return open to walked
    }

    private fun hideRecord() = database { it.execSQL("ALTER TABLE processing RENAME TO hidden") }

    private fun showRecord() = database { it.execSQL("ALTER TABLE hidden RENAME TO processing") }

    @Test
    fun aLinkRemovedWithoutASwitchLeavesWhatFollowedTheCursorUncertain() = test {
        val (open, walked) = unswitched { it.unlinkPackage(bank, BANK_APP) }
        val after = open.record()
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        open.drain()
        assertEquals(mapOf(walked to DecisionState.WAITING, after to DecisionState.UNCERTAIN), rows())
        assertEquals(false, open.ready.missed)
    }

    @Test
    fun aLinkAddedWithoutASwitchLosesNothing() = test {
        val (open, walked) = unswitched { it.linkPackage(bank, "com.example.second") }
        val after = open.record(event("com.example.second"))
        open.drain()
        assertEquals(mapOf(walked to DecisionState.WAITING, after to DecisionState.UNCERTAIN), rows())
    }

    @Test
    fun aChangeOfSettingsRepairsFirst() = test {
        val (open, walked) = unswitched { it.unlinkPackage(bank, BANK_APP) }
        val after = open.record()
        open.switch(on(listOf(bank, wallet)).copy(default = ProcessingMode.PREPARE))
        open.drain()
        assertEquals(mapOf(walked to DecisionState.WAITING, after to DecisionState.UNCERTAIN), rows())
    }

    @Test
    fun aChangeOfTheCatalogRepairsFirst() = test {
        val (open, walked) = unswitched { it.unlinkPackage(bank, BANK_APP) }
        val after = open.record()
        open.finance.update { it.linkPackage(wallet, "com.example.second") }
        open.drain()
        assertEquals(mapOf(walked to DecisionState.WAITING, after to DecisionState.UNCERTAIN), rows())
    }

    @Test
    fun aRecordThatCouldNotBeReadAtFirstIsStillSwitched() = test {
        val first = stocked()
        first.switch(on())
        val walked = first.record()
        first.drain()
        close(first)
        opened -= first
        hideRecord()
        val open = open()
        open.processing.open()
        assertTrue(open.processing.state.value is ProcessingState.Unavailable)
        showRecord()
        open.finance.update { it.unlinkPackage(bank, BANK_APP) }
        open.record()
        open.drain()
        assertEquals(mapOf(walked to DecisionState.WAITING), rows())
    }

    @Test
    fun theStateIsRightAgainOnceAReadThatFailedWorks() = test {
        val first = stocked()
        first.switch(on())
        first.record()
        first.drain()
        close(first)
        opened -= first
        hideRecord()
        val open = open()
        open.processing.open()
        assertTrue(open.processing.state.value is ProcessingState.Unavailable)
        showRecord()
        // Nothing is left to write.
        open.drain()
        assertEquals(on(), open.ready.settings)
        assertEquals(mapOf(DecisionState.WAITING to 1), open.ready.counts)
    }

    @Test
    fun aSwitchWithoutAnOpenBoundaryIsShownAsPending() = test {
        val (first, _) = unswitched { it.unlinkPackage(bank, BANK_APP) }
        val open = restart(first)
        assertTrue(open.ready.switching)
        open.drain()
        assertEquals(false, open.ready.switching)
    }

    @Test
    fun aPendingSwitchThatTheWalkFindsIsShown() = test {
        val (open, _) = unswitched { it.unlinkPackage(bank, BANK_APP) }
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        assertTrue(open.ready.switching)
    }

    @Test
    fun aBankThatCannotBeReadStaysOnUntilItIsSwitchedOff() = test {
        val open = stocked()
        open.switch(on(listOf(bank, wallet)))
        database { it.execSQL("UPDATE institutions SET payload = x'0102' WHERE id = ?", arrayOf(bank.value)) }
        open.finance.retry()
        open.switch(on(listOf(bank, wallet)).copy(default = ProcessingMode.PREPARE))
        assertTrue(open.processing.completeSwitch())
        val kept = open.record()
        open.drain()
        open.switch(on(listOf(wallet)))
        open.record()
        open.drain()
        assertEquals(mapOf(kept to DecisionState.WAITING), rows())
        open.switch(on(listOf(wallet)).copy(paused = true))
        assertTrue(open.ready.settings.paused)
    }

    /** Archived and restored while the record could not be read, so that the spans still match. */
    private suspend fun archivedAndRestoredUnseen() = changedBackUnseen(::archive, ::restore)

    private suspend fun unlinkedAndRelinkedUnseen() =
        changedBackUnseen({ it.unlinkPackage(bank, BANK_APP) }, { it.linkPackage(bank, BANK_APP) })

    private fun archive(catalog: FinanceCatalog) = catalog.setInstitutionArchived(bank, true)

    private fun restore(catalog: FinanceCatalog) = catalog.setInstitutionArchived(bank, false)

    private suspend fun changedBackUnseen(
        away: (FinanceCatalog) -> FinanceCatalog,
        back: (FinanceCatalog) -> FinanceCatalog,
    ): Triple<Open, String, String> {
        val open = stocked()
        open.switch(on())
        val walked = open.record()
        open.drain()
        hideRecord()
        open.finance.update(away)
        val during = open.record()
        open.finance.update(back)
        showRecord()
        return Triple(open, walked, during)
    }

    @Test
    fun twoOppositeChangesThatWereNotSwitchedLeaveWhatFollowedUncertain() = test {
        val (open, walked, during) = archivedAndRestoredUnseen()
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        assertTrue(open.processing.completeSwitch())
        val after = open.record()
        open.drain()
        assertEquals(
            mapOf(
                walked to DecisionState.WAITING,
                during to DecisionState.UNCERTAIN,
                after to DecisionState.WAITING,
            ),
            rows(),
        )
    }

    @Test
    fun aChangeOfSettingsRepairsAnUnmadeSwitch() = test {
        val (open, _, during) = archivedAndRestoredUnseen()
        open.switch(on(listOf(bank, wallet)))
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    @Test
    fun aChangeOfTheCatalogRepairsAnUnmadeSwitch() = test {
        val (open, _, during) = archivedAndRestoredUnseen()
        open.finance.update { it.linkPackage(wallet, "com.example.second") }
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    @Test
    fun anUnmadeSwitchIsRememberedUntilItsRepairIsStored() = test {
        val (open, _, during) = archivedAndRestoredUnseen()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(false, open.processing.completeSwitch())
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    // A mark of a switch that was not made, across restarts

    /** The restart comes before anything repaired or walked, so only the disk can tell. */
    private suspend fun assertRememberedOverARestart(unswitched: Triple<Open, String, String>) {
        val (first, walked, during) = unswitched
        val open = restart(first)
        assertTrue(open.ready.switching)
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        assertTrue(open.processing.completeSwitch())
        assertEquals(false, open.ready.switching)
        val after = open.record()
        open.drain()
        assertEquals(
            mapOf(walked to DecisionState.WAITING, during to DecisionState.UNCERTAIN, after to DecisionState.WAITING),
            rows(),
        )
        assertEquals(listOf(after), open.processing.next())
        open.processing.processPending()
        assertTrue(during !in open.processing.next())

        val later = restart(open)
        assertEquals("the mark is gone", false, later.ready.switching)
        assertEquals(Walk.NOTHING, later.processing.walk())
    }

    @Test
    fun anArchiveAndRestoreThatWereNotSwitchedAreRememberedOverARestart() = test {
        assertRememberedOverARestart(archivedAndRestoredUnseen())
    }

    @Test
    fun anUnlinkAndRelinkThatWereNotSwitchedAreRememberedOverARestart() = test {
        assertRememberedOverARestart(unlinkedAndRelinkedUnseen())
    }

    /** The damage may pass, and the record then says what it said before the changes. */
    @Test
    fun aSwitchNotMadeOverADamagedRecordIsRememberedOverARestart() = test {
        val open = stocked()
        open.switch(on())
        val walked = open.record()
        open.drain()
        val payload = database { db ->
            db.rawQuery("SELECT payload FROM processing", null).use {
                check(it.moveToFirst())
                it.getBlob(0)
            }
        }
        damageRecord()
        open.finance.update(::archive)
        val during = open.record()
        open.finance.update(::restore)
        database { it.execSQL("UPDATE processing SET payload = ?", arrayOf<Any>(payload)) }
        assertRememberedOverARestart(Triple(open, walked, during))
    }

    @Test
    fun aResetToOffLeavesNoMarkOfASwitchNotMadeOverADamagedRecord() = test {
        val open = stocked()
        open.switch(on())
        damageRecord()
        open.finance.update(::archive)
        open.finance.update(::restore)
        assertEquals(1L, database { DatabaseUtils.queryNumEntries(it, "unmade_switch") })
        open.processing.resetToOff()
        assertEquals(0L, database { DatabaseUtils.queryNumEntries(it, "unmade_switch") })
        assertEquals(false, restart(open).ready.switching)
    }

    @Test
    fun aRestartBetweenTheTwoOppositeChangesKeepsTheFirstInMind() = test {
        val first = stocked()
        first.switch(on())
        first.record()
        first.drain()
        hideRecord()
        first.finance.update(::archive)
        val second = restart(first)
        val during = second.record()
        second.finance.update(::restore)
        showRecord()
        val open = restart(second)
        assertTrue(open.ready.switching)
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    @Test
    fun aRepairThatWasNotStoredIsStillDueAfterARestart() = test {
        val (first, _, during) = archivedAndRestoredUnseen()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(false, first.processing.completeSwitch())
        val open = restart(first)
        assertTrue(open.ready.switching)
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    @Test
    fun aRepairWhoseCommitFailedAfterwardsIsNotMadeAgain() = test {
        val (first, _, during) = archivedAndRestoredUnseen()
        faults[commits + 1] = Fault.FAILS_AFTERWARDS
        first.processing.completeSwitch()
        val open = restart(first)
        assertEquals(false, open.ready.switching)
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    @Test
    fun aKilledCommitOfTheCatalogChangeKeepsTheMarkWithTheChange() = test {
        val first = stocked()
        first.switch(on())
        first.record()
        first.drain()
        hideRecord()
        first.finance.update(::archive)
        val during = first.record()
        faults[commits + 1] = Fault.DIES_AFTERWARDS
        assertTrue(runCatching { first.finance.update(::restore) }.exceptionOrNull() is Killed)
        showRecord()
        val open = restart(first)
        assertTrue(open.ready.switching)
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
    }

    private fun repairAfterARestart(repair: suspend (Open) -> Unit) = test {
        val (first, _, during) = archivedAndRestoredUnseen()
        val open = restart(first)
        repair(open)
        open.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[during])
        assertTrue(during !in open.processing.next())
        assertEquals("the mark is gone", false, restart(open).ready.switching)
    }

    @Test
    fun aChangeOfSettingsAfterARestartRepairs() = repairAfterARestart { it.switch(on(listOf(bank, wallet))) }

    @Test
    fun aChangeOfTheCatalogAfterARestartRepairs() =
        repairAfterARestart { open -> open.finance.update { it.linkPackage(wallet, "com.example.second") } }

    @Test
    fun processPendingAfterARestartRepairs() = repairAfterARestart { it.processing.processPending() }

    @Test
    fun aResetToOffAfterARestartRemovesTheMark() = test {
        val (first, _, _) = archivedAndRestoredUnseen()
        damageRecord()
        val second = restart(first)
        second.processing.resetToOff()
        assertEquals(false, restart(second).ready.switching)
    }

    /** A mark table that is gone, the worst that can be done to it from here. */
    private suspend fun markUnreadable(): Open {
        val first = stocked()
        first.switch(on())
        first.record()
        first.drain()
        database { it.execSQL("ALTER TABLE unmade_switch RENAME TO hidden_mark") }
        return restart(first).also { assertTrue(it.ready.switching) }
    }

    @Test
    fun aMarkThatCannotBeReadCountsAsOneAndIsReplacedByTheRepair() = test {
        val open = markUnreadable()
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        assertTrue(open.processing.completeSwitch())
        assertEquals(false, restart(open).ready.switching)
    }

    @Test
    fun aMarkThatCannotBeReadDoesNotKeepTheCatalogFromChanging() = test {
        val open = markUnreadable()
        open.finance.update { it.editInstitution(bank, "Demo Bank Two", null) }
        assertEquals(false, open.ready.switching)
        assertEquals(false, restart(open).ready.switching)
    }

    /** SQLite does not drop a table whose page is damaged. */
    @Test
    fun aDamagedPageOfTheMarkKeepsNeitherSettingsNorCatalogNorRepairFromBeingStored() = test {
        val actions = listOf<suspend (Open) -> Unit>(
            { it.switch(on().copy(paused = true)) },
            // Another name each time: a catalog that stays as it is is not stored.
            { open -> open.finance.update { it.editInstitution(bank, UUID.randomUUID().toString(), null) } },
            { assertTrue(it.processing.completeSwitch()) },
        )
        for (act in actions) {
            val first = stocked()
            first.switch(on())
            first.record()
            first.drain()
            // Twice, as the damaged table stays in the file.
            var open = first
            repeat(2) {
                close(open)
                zeroRootPage(file, "unmade_switch")
                open = restart(open)
                assertTrue(open.ready.switching)
                act(open)
                assertEquals(false, open.ready.switching)
            }
            assertEquals(false, restart(open).ready.switching)
            startOver()
        }
    }

    /**
     * A removal of the mark that SQLite answers by rolling the whole transaction back, as it does for a full
     * disk: nothing may be written after it.
     */
    private fun failingRemoval(prepare: () -> Unit = {}, repair: suspend (Open) -> Unit) = test {
        val (first, _, during) = archivedAndRestoredUnseen()
        prepare()
        val open = restart(first)
        database {
            it.execSQL("CREATE TRIGGER full BEFORE DELETE ON unmade_switch BEGIN SELECT RAISE(ROLLBACK, 'full'); END")
        }
        val record = recordRows()
        runCatching { repair(open) }
        assertEquals(record, recordRows())
        assertEquals(1L, database { DatabaseUtils.queryNumEntries(it, "unmade_switch") })
        database { it.execSQL("DROP TRIGGER full") }
        val later = restart(open)
        repair(later)
        later.drain()
        assertTrue(during !in later.processing.next())
        assertEquals(false, restart(later).ready.switching)
    }

    @Test
    fun aRepairByCompletingWhoseMarkCannotBeRemovedKeepsMarkAndRecord() =
        failingRemoval { it.processing.completeSwitch() }

    @Test
    fun aCatalogChangeWhoseMarkCannotBeRemovedKeepsMarkAndRecord() =
        failingRemoval { open -> open.finance.update { it.linkPackage(wallet, "com.example.second") } }

    @Test
    fun aResetWhoseMarkCannotBeRemovedKeepsMarkAndRecord() =
        failingRemoval(prepare = ::damageRecord) { it.processing.resetToOff() }

    /** With everything [stopped], a repair finds nothing to change in the record, and still ends the mark. */
    private fun unchangedRepair(repair: suspend (Open) -> Unit) = test {
        for (stopped in listOf(ProcessingSettings(), on().copy(paused = true))) {
            val first = stocked()
            first.switch(on())
            first.switch(stopped)
            hideRecord()
            first.finance.update(::archive)
            first.finance.update(::restore)
            showRecord()
            val open = restart(first)
            assertTrue(open.ready.switching)
            repair(open)
            assertEquals(false, open.ready.switching)
            assertEquals(false, restart(open).ready.switching)
            startOver()
        }
    }

    @Test
    fun completingASwitchEndsAMarkThatLeavesTheRecordAsItIs() = unchangedRepair { it.processing.completeSwitch() }

    @Test
    fun aChangeOfSettingsEndsAMarkThatLeavesTheRecordAsItIs() = unchangedRepair { it.processing.change { old -> old } }

    @Test
    fun aChangeOfTheCatalogEndsAMarkThatLeavesTheRecordAsItIs() =
        unchangedRepair { open -> open.finance.update { it.editInstitution(wallet, "Demo Wallet Two", null) } }

    @Test
    fun processPendingEndsAMarkThatLeavesTheRecordAsItIs() = unchangedRepair { it.processing.processPending() }

    @Test
    fun anOrdinaryEditWhileTheRecordCannotBeReadLeavesNoMark() = test {
        val first = stocked()
        first.switch(on())
        first.record()
        first.drain()
        hideRecord()
        first.finance.update { it.editInstitution(bank, "Demo Bank Two", null) }
        showRecord()
        assertEquals(false, restart(first).ready.switching)
    }

    @Test
    fun aSearchThatCannotSeeEveryBankKeepsSayingThatSomeAreMissed() = test {
        val open = stocked()
        open.switch(on(listOf(bank, wallet)))
        val found = open.record()
        val unseen = open.record(event(WALLET_APP))
        damageRecord()
        database { it.execSQL("UPDATE institutions SET payload = x'0102' WHERE id = ?", arrayOf(wallet.value)) }
        open.finance.retry()
        open.processing.resetToOff()
        open.processing.lookForMissed()
        open.drain()
        assertEquals(mapOf(found to DecisionState.UNCERTAIN), rows())
        assertTrue("$unseen was not looked at", open.ready.missed)
        val commitsAfter = commits
        open.drain()
        assertEquals("it does not start over", commitsAfter, commits)
    }

    // Damaged cells

    private fun spoil(table: String, column: String, value: String, where: String = "1") =
        database { it.execSQL("UPDATE $table SET $column = $value WHERE $where") }

    @Test
    fun aDecisionWithACellOfTheWrongTypeIsUnreadableAndTheWalkGoesOn() = test {
        val open = stocked()
        open.switch(on())
        val first = open.record()
        val second = open.record()
        val third = open.record()
        decide(first)
        decide(second)
        spoil("event_decisions", "revision", "x'00'", "event_id = '$first'")
        spoil("event_decisions", "payload", "7", "event_id = '$second'")
        open.drain()
        assertEquals(DecisionLookup.Unreadable, open.processing.decision(first))
        assertEquals(DecisionLookup.Unreadable, open.processing.decision(second))
        assertEquals(
            mapOf(first to DecisionState.DONE, second to DecisionState.DONE, third to DecisionState.WAITING),
            rows(),
        )
    }

    @Test
    fun aResetPassesOverARowWithACellOfTheWrongType() = test {
        val open = stocked()
        open.switch(on())
        val older = open.record()
        open.drain()
        val newest = open.record()
        open.drain()
        val unread = open.record()
        spoil("event_decisions", "revision", "x'00'", "event_id = '$newest'")
        spoil("processing", "revision", "x'00'")
        val again = restart(open)
        assertEquals(ProcessingState.Damaged, again.processing.state.value)
        again.processing.resetToOff()
        again.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[unread])
        assertEquals(DecisionState.WAITING, rows()[older])
    }

    @Test
    fun aRecordWithAnIntegerForAPayloadIsDamaged() = test {
        val open = stocked()
        open.switch(on())
        spoil("processing", "payload", "7")
        val again = restart(open)
        assertEquals(ProcessingState.Damaged, again.processing.state.value)
        again.processing.resetToOff()
        assertEquals(ProcessingSettings(), again.ready.settings)
    }

    @Test
    fun aSpoiledProblemRowDoesNotKeepTheOthersFromBeingTriedAgain() = test {
        val open = stocked()
        open.switch(on())
        val spoiled = open.record()
        val other = open.record()
        val repairs = listOf(damageEvent(spoiled), damageEvent(other))
        open.drain()
        repairs.forEach { it() }
        spoil("event_decisions", "revision", "x'00'", "event_id = '$spoiled'")
        assertTrue(open.processing.retryUnreadable())
        assertEquals(mapOf(spoiled to DecisionState.PROBLEM, other to DecisionState.WAITING), rows())
    }

    // The position before a switch

    /**
     * Runs [switch] with the history cleared twice and the newer one walked between the position it
     * reads first and its commit, as far as the lock allows that.
     */
    private suspend fun Open.switchOverClearedHistory(switch: ProcessingSettings) = coroutineScope {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        events.afterPosition = {
            events.afterPosition = {}
            reached.complete(Unit)
            withTimeoutOrNull(5_000) { release.await() }
        }
        events.deleteAll()
        val switching = async(Dispatchers.Default) { switch(switch) }
        reached.await()
        events.deleteAll()
        val walking = async(Dispatchers.Default) { processing.walk() }
        withTimeoutOrNull(1_000) { walking.await() }
        release.complete(Unit)
        awaitAll(switching, walking)
    }

    @Test
    fun aHistoryClearedWhileSwitchingOffLeavesNothingWaiting() = test {
        val open = stocked()
        open.switch(on())
        open.record()
        open.drain()
        database { it.execSQL("DELETE FROM event_decisions") }
        open.switchOverClearedHistory(ProcessingSettings())
        repeat(3) { open.record() }
        open.drain()
        assertTrue(rows().values.none { it == DecisionState.WAITING })
    }

    @Test
    fun aHistoryClearedWhileSwitchingOnStillGivesLaterEventsRows() = test {
        val open = stocked()
        open.switch(on(listOf(wallet)))
        open.record(event(WALLET_APP))
        open.drain()
        open.switchOverClearedHistory(on(listOf(bank, wallet)))
        val later = open.record()
        open.drain()
        assertEquals(DecisionState.WAITING, rows()[later])
    }

    @Test
    fun aWalkDropsTheAnswerAboutAHistoryThatASwitchHasSinceMovedPast() = test {
        val open = stocked()
        open.switch(on())
        open.record()
        open.drain()
        open.events.deleteAll()
        val answered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        open.events.afterRead = {
            open.events.afterRead = {}
            answered.complete(Unit)
            release.await()
        }
        coroutineScope {
            val walking = async(Dispatchers.Default) { open.processing.walk() }
            answered.await()
            open.events.deleteAll()
            open.switch(on(listOf(bank, wallet)))
            val stored = recordRows()
            release.complete(Unit)
            assertEquals(Walk.MORE, walking.await())
            assertEquals("notes nothing older", stored, recordRows())
        }
    }

    // What is shown

    @Test
    fun unreadableEventsWithoutAnIdAreCounted() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        val repair = damageEvent(id, loseId = true)
        open.drain()
        assertEquals(1, open.ready.unreadableWithoutId)
        repair()
        assertTrue(open.processing.retryUnreadable())
        assertEquals(0, open.ready.unreadableWithoutId)
    }

    @Test
    fun rowsWalkedWhileSomeAreMissedDoNotProveAnything() = test {
        val open = stocked()
        open.switch(on())
        damageRecord()
        val again = restart(open)
        again.processing.resetToOff()
        again.switch(on())
        val id = again.record()
        again.drain()
        assertEquals(false, again.found(id).decision.byWalk)
        damageRecord()
        val later = restart(again)
        later.processing.resetToOff()
        assertTrue(later.ready.missed)
    }

    @Test
    fun aResetWithABankThatCannotBeReadSaysThatSomeMayBeMissed() = test {
        val open = stocked()
        open.switch(on(listOf(bank, wallet)))
        open.record()
        open.drain()
        database { it.execSQL("UPDATE institutions SET payload = x'0102' WHERE id = ?", arrayOf(bank.value)) }
        damageRecord()
        val again = restart(open)
        again.processing.resetToOff()
        assertTrue(again.ready.missed)
    }

    @Test
    fun aDeletedEventTakesItsPlaceholderAlongAlsoWithAHistoryMadeAnew() = test {
        val open = stocked()
        open.switch(on())
        val deleted = open.record()
        val cleared = open.record()
        damageEvent(deleted)
        damageEvent(cleared)
        open.drain()
        open.events.delete(deleted)
        assertTrue(open.processing.retryUnreadable())
        assertEquals(mapOf(cleared to DecisionState.PROBLEM), rows())
        open.events.deleteAll()
        open.record()
        open.drain()
        assertTrue(open.processing.retryUnreadable())
        assertNull(rows()[cleared])
    }

    @Test
    fun aKeyThatFailsDuringACatalogChangeMakesFinanceUnavailable() = test {
        val source = BreakingKeys()
        val open = open(source)
        open.finance.update { it.addInstitution(bank, "Demo Bank", null).linkPackage(bank, BANK_APP) }
        open.switch(on())
        source.broken = true
        assertTrue(runCatching { open.finance.update { it.unlinkPackage(bank, BANK_APP) } }.isFailure)
        assertTrue(open.finance.state.value is FinanceState.Unavailable)
    }

    /** A software key that stops working, also in a cipher that is cached. */
    private class BreakingKeys : KeySource {
        @Volatile var broken = false

        private val key = object : SecretKey {
            override fun getAlgorithm() = "AES"

            override fun getFormat() = "RAW"

            // Not a length AES has.
            override fun getEncoded() = ByteArray(if (broken) 7 else 32)
        }

        override fun find(): SecretKey = key

        override fun create(): SecretKey = key

        override fun delete() = Unit
    }

    @Test
    fun aResetGivesTheLockBackAndWritesOnlyOnce() = test {
        val open = stocked()
        open.switch(on())
        damageRecord()
        val again = restart(open)
        repeat(120) { decide(UUID.randomUUID().toString()) }
        coroutineScope {
            var other: Deferred<Unit>? = null
            again.events.afterPosition = {
                again.events.afterPosition = {}
                other = async(Dispatchers.Default) {
                    again.finance.update { it.linkPackage(bank, "com.example.second") }
                }
                assertNull(withTimeoutOrNull(500) { other!!.await() })
            }
            // Whether the catalog change was through, seen at each commit: the reset commits last.
            val linked = mutableListOf<Boolean>()
            beforeCommit = {
                val catalog = (again.finance.state.value as FinanceState.Ready).catalog
                linked += "com.example.second" in catalog.institutions.getValue(bank).packages
            }
            again.processing.resetToOff()
            other!!.await()
            beforeCommit = {}
            assertEquals("the catalog change did not wait for the reset", listOf(false, true), linked)
        }
        val before = commits
        damageRecord()
        coroutineScope { List(2) { async(Dispatchers.Default) { again.processing.resetToOff() } }.awaitAll() }
        assertEquals(before + 1, commits)
    }

    // Kills while a switch is open

    private suspend fun killedWhileSwitching(change: suspend (Open) -> Unit) {
        val first = stocked()
        first.switch(on())
        val before = first.record()
        faults[commits + 1] = Fault.DIES_AFTERWARDS
        assertTrue(runCatching { change(first) }.exceptionOrNull() is Killed)
        val between = first.record()
        val open = restart(first)
        open.drain()
        assertEquals(mapOf(before to DecisionState.WAITING, between to DecisionState.UNCERTAIN), rows())
    }

    @Test
    fun aKillWhileSwitchingOffLeavesWhatFollowedUncertain() = test {
        killedWhileSwitching { it.switch(ProcessingSettings()) }
    }

    @Test
    fun aKillWhilePausingLeavesWhatFollowedUncertain() = test {
        killedWhileSwitching { it.switch(on().copy(paused = true)) }
    }

    @Test
    fun aKillWhileArchivingLeavesWhatFollowedUncertain() = test {
        killedWhileSwitching { open -> open.finance.update { it.setInstitutionArchived(bank, true) } }
    }

    @Test
    fun rangesWithoutABankThatIsOnAreNotRead() = test {
        val open = stocked()
        open.switch(on())
        open.record()
        open.switch(ProcessingSettings())
        open.drain()
        open.events.reads.clear()
        repeat(5) { open.record() }
        assertEquals(Walk.NOTHING, open.processing.walk())
        assertTrue("nothing is on and the last span is passed", open.events.reads.isEmpty())
        open.switch(on())
        val from = checkNotNull(open.events.position())
        val next = open.record()
        open.drain()
        assertEquals(from, open.events.reads.first())
        assertEquals(DecisionState.WAITING, rows()[next])
    }

    @Test
    fun aClearedHistoryIsReadFromItsStartAndTheKeysAreKept() = test {
        val open = stocked()
        open.switch(on())
        val first = open.record(event(key = "k"))
        open.drain()
        open.events.deleteAll()
        val again = open.record(event(key = "k"))
        open.drain()
        assertEquals(DecisionState.WAITING, rows()[again])
        assertEquals(listOf(first), open.found(again).decision.related)
    }

    @Test
    fun severalPostsOfOneKeyNameTheEarlierOnes() = test {
        val open = stocked()
        open.switch(on())
        val posts = List(3) { open.record(event(key = "k")) }
        open.drain(limit = 1)
        assertEquals(posts.take(2), open.found(posts[2]).decision.related)
    }

    // Which bank was on

    @Test
    fun aBankSwitchedOnLaterIsNotInTheRowOfASharedApp() = test {
        val open = stocked()
        open.finance.update { it.linkPackage(wallet, BANK_APP) }
        open.switch(on())
        val early = open.record()
        open.switch(on(listOf(bank, wallet)))
        val late = open.record()
        open.drain()
        assertEquals(setOf(bank), open.found(early).decision.eligible)
        assertEquals(setOf(bank, wallet), open.found(late).decision.eligible)
    }

    // The points raised in review

    @Test
    fun offDuringAnOutageKeepsTheKnownBacklog() = test {
        val open = stocked()
        open.switch(on())
        val backlog = List(3) { open.record() }
        open.events.down = true
        open.switch(ProcessingSettings())
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        open.events.down = false
        // What was recorded between the Off and the recovery is not certain.
        val during = List(2) { open.record() }
        open.drain()
        assertEquals(
            backlog.associateWith { DecisionState.WAITING } + during.associateWith { DecisionState.UNCERTAIN },
            rows(),
        )
        val later = open.record()
        open.drain()
        assertNull(rows()[later])
    }

    @Test
    fun offDuringAnOutageAfterAColdStartLeavesTheBacklogUncertain() = test {
        val first = stocked()
        first.switch(on())
        val seen = first.record()
        first.drain()
        val backlog = List(2) { first.record() }
        val open = restart(first)
        open.events.down = true
        open.events.cold = true
        open.switch(ProcessingSettings())
        open.events.down = false
        open.drain()
        assertEquals(
            mapOf(seen to DecisionState.WAITING) + backlog.associateWith { DecisionState.UNCERTAIN },
            rows(),
        )
        open.switch(on())
        open.drain()
        assertEquals("On again changes no row", DecisionState.UNCERTAIN, rows()[backlog[0]])
    }

    @Test
    fun aCrashWhileSwitchingOnLeavesWhatFollowedUncertain() = test {
        val first = stocked()
        // Killed after the first commit, before the one that completes the switch.
        faults[commits + 1] = Fault.DIES_AFTERWARDS
        assertTrue(runCatching { first.switch(on()) }.exceptionOrNull() is Killed)
        val during = List(2) { first.record() }
        val open = restart(first)
        assertEquals(Walk.SWITCH_OPEN, open.processing.walk())
        open.drain()
        assertEquals(during.associateWith { DecisionState.UNCERTAIN }, rows())
        val next = open.record()
        open.drain()
        assertEquals(DecisionState.WAITING, rows()[next])
    }

    @Test
    fun removalsInAnUncertainRangeAreNotListedAndARepairedEventIsJudgedByItsSpan() = test {
        val open = stocked()
        faults[commits + 2] = Fault.FAILS_INSTEAD
        open.switch(on())
        val posted = open.record(event(key = "k"))
        val removed = open.record(event(key = "k", type = EventType.REMOVED))
        val summary = open.record(event(summary = true))
        open.drain()
        assertEquals(
            mapOf(posted to DecisionState.UNCERTAIN, removed to DecisionState.DONE, summary to DecisionState.DONE),
            rows(),
        )
        assertEquals(1, open.ready.counts[DecisionState.UNCERTAIN])

        val damaged = open.record()
        val repair = damageEvent(damaged)
        open.drain()
        assertEquals(DecisionState.PROBLEM, rows()[damaged])
        open.switch(ProcessingSettings())
        open.switch(on())
        open.drain()
        repair()
        assertTrue(open.processing.retryUnreadable())
        assertEquals(DecisionState.WAITING, rows()[damaged])
        val row = open.found(damaged)
        assertEquals(setOf(bank), row.decision.eligible)
        assertEquals(false, row.decision.marked)
        assertEquals(2L, row.revision)
    }

    @Test
    fun anUnreadableEventWithoutAnIdIsReadOnceItCanBe() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        val repair = damageEvent(id, loseId = true)
        open.drain()
        assertTrue(rows().isEmpty())
        assertTrue(open.processing.retryUnreadable())
        assertTrue(rows().isEmpty())
        repair()
        assertTrue(open.processing.retryUnreadable())
        assertEquals(mapOf(id to DecisionState.WAITING), rows())
    }

    @Test
    fun aDecisionThatCannotBeReadIsToldApartAndNeverOverwritten() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        assertEquals(DecisionLookup.Missing, open.processing.decision(id))
        decide(id)
        damageDecision(id)
        assertEquals(DecisionLookup.Unreadable, open.processing.decision(id))
        open.drain()
        assertEquals(DecisionLookup.Unreadable, open.processing.decision(id))
        assertEquals(mapOf(id to DecisionState.DONE), rows())
    }

    @Test
    fun anEventDecidedByHandKeepsItsRow() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        decide(id)
        open.drain()
        assertEquals(mapOf(id to DecisionState.DONE), rows())
        assertEquals(false, open.found(id).decision.byWalk)
    }

    // Damaged settings

    /** One event walked, two unread and one linked by hand, then the record breaks. */
    private suspend fun damaged(): Pair<Open, List<String>> {
        val open = stocked()
        open.switch(on())
        val walked = open.record()
        open.drain()
        val unread = List(2) { open.record() }
        val linked = open.record()
        decide(linked, Decision(position = open.events.position()))
        damageRecord()
        return restart(open) to listOf(walked) + unread + linked
    }

    @Test
    fun aDamagedRecordBlocksProcessingAndNotTheCatalog() = test {
        val (open, _) = damaged()
        assertEquals(ProcessingState.Damaged, open.processing.state.value)
        assertEquals(Walk.NOTHING, open.processing.walk())
        val before = recordRows()
        assertTrue(runCatching { open.switch(on()) }.exceptionOrNull() is DamagedProcessingException)
        open.finance.update { it.linkPackage(bank, "com.example.second") }
        assertEquals(before, recordRows())
    }

    /** Seals [json] as this version would, so that only what it says is unusual. */
    private fun seal(json: String, purpose: RecordPurpose, id: String) =
        RecordCipher(checkNotNull(keys.find())).encrypt(json.toByteArray(), purpose, id)

    /** A field this version does not know would be lost by the next change of the record, not of a row. */
    @Test
    fun ofWhatALaterVersionWroteADecisionIsReadAndTheRecordIsNot() = test {
        val open = stocked()
        open.switch(on())
        val id = UUID.randomUUID().toString()
        val decision = seal("""{"byWalk":true,"reasons":["NEW_CODE"],"later":1}""", RecordPurpose.DECISION, id)
        val record = seal("""{"later":1}""", RecordPurpose.PROCESSING, "1")
        database {
            it.execSQL("INSERT INTO event_decisions VALUES (?, 'TASK', 1, ?)", arrayOf<Any>(id, decision))
            it.execSQL("UPDATE processing SET payload = ?", arrayOf<Any>(record))
        }
        assertEquals(listOf("NEW_CODE"), open.found(id).decision.reasons)
        assertEquals(Walk.NOTHING, open.processing.walk())
        assertEquals("found while running", ProcessingState.Damaged, open.processing.state.value)
    }

    @Test
    fun aResetListsWhatFollowsTheNewestRowOfTheWalk() = test {
        val (first, ids) = damaged()
        val (walked, one, two, linked) = ids
        first.processing.resetToOff()
        assertEquals(ProcessingSettings(), first.ready.settings)
        assertEquals(false, first.ready.missed)
        val open = restart(first)
        val after = open.record()
        open.drain()
        val expected = mapOf(
            walked to DecisionState.WAITING,
            one to DecisionState.UNCERTAIN,
            two to DecisionState.UNCERTAIN,
            linked to DecisionState.DONE,
        )
        assertEquals(expected, rows())
        assertNull(rows()[after])
        open.switch(on())
        open.drain()
        assertEquals(expected, rows())
    }

    @Test
    fun anOlderRowServesWhenTheNewestCannotBeRead() = test {
        val open = stocked()
        open.switch(on())
        val older = open.record()
        open.drain()
        val newest = open.record()
        open.drain()
        val unread = open.record()
        damageDecision(newest)
        damageRecord()
        val again = restart(open)
        again.processing.resetToOff()
        again.drain()
        assertEquals(DecisionState.UNCERTAIN, rows()[unread])
        assertEquals(DecisionState.WAITING, rows()[older])
        assertEquals("never overwritten", DecisionState.WAITING, rows()[newest])
    }

    @Test
    fun aResetWithoutARowOfTheWalkListsNothingUntilAskedToLook() = test {
        val open = stocked()
        val early = open.record()
        open.record(event("com.example.chat"))
        open.switch(on())
        val later = open.record()
        damageRecord()
        val again = restart(open)
        again.processing.resetToOff()
        val afterwards = again.record()
        again.drain()
        assertTrue(again.ready.missed)
        assertTrue(rows().isEmpty())

        again.processing.lookForMissed()
        assertEquals(Walk.MORE, again.processing.walk(limit = 1))
        val resumed = restart(again)
        resumed.drain(limit = 1)
        assertEquals(mapOf(early to DecisionState.UNCERTAIN, later to DecisionState.UNCERTAIN), rows())
        assertNull(rows()[afterwards])
        assertEquals(false, resumed.ready.missed)
        assertEquals(false, resumed.found(early).decision.byWalk)
    }

    @Test
    fun missedEventsCanBeIgnored() = test {
        val open = stocked()
        open.switch(on())
        damageRecord()
        val again = restart(open)
        again.processing.resetToOff()
        again.processing.ignoreMissed()
        assertEquals(false, again.ready.missed)
    }

    @Test
    fun afterAResetAnOlderPostMayUpdateAnEarlierOne() = test {
        val open = stocked()
        open.switch(on())
        damageRecord()
        val again = restart(open)
        again.processing.resetToOff()
        again.switch(on())
        val older = again.record(event(time = RESET_TIME - 1))
        val newer = again.record(event(time = RESET_TIME + 1))
        again.drain()
        assertTrue(again.found(older).decision.marked)
        assertEquals(false, again.found(newer).decision.marked)
    }

    @Test
    fun aResetIsForDamagedSettingsOnlyAndNeedsAPosition() = test {
        val open = stocked()
        open.switch(on())
        val before = recordRows()
        open.processing.resetToOff()
        assertEquals(before, recordRows())
        damageRecord()
        val again = restart(open)
        again.events.down = true
        assertTrue(runCatching { again.processing.resetToOff() }.exceptionOrNull() is EventsUnavailableException)
        assertEquals(ProcessingState.Damaged, again.processing.state.value)
    }

    // Finance reset

    /** S24: the history stays, processing is Off, and nothing old comes back. */
    @Test
    fun aFinanceResetLeavesProcessingOff() = test {
        val open = stocked()
        open.switch(on())
        repeat(2) { open.record() }
        open.drain()
        open.finance.reset()
        assertEquals(ProcessingState.Ready(), open.processing.state.value)
        assertEquals(Walk.NOTHING, open.processing.walk())
        open.finance.update { it.addInstitution(bank, "Demo Bank", null).linkPackage(bank, BANK_APP) }
        open.switch(on())
        open.drain()
        assertTrue(rows().isEmpty())
    }

    // Keys

    /** Nothing but the record and one decision. */
    private suspend fun onlyNewTables() {
        val open = open()
        open.switch(ProcessingSettings(default = ProcessingMode.PREPARE))
        decide(UUID.randomUUID().toString())
        close(open)
        opened -= open
    }

    @Test
    fun aLostKeyIsReportedAndNeverReplaced() = test {
        onlyNewTables()
        keys.delete()
        val before = recordRows()
        val source = FlakyKeySource(keys)
        val open = open(source)
        open.processing.open()
        assertEquals(ProcessingState.Unavailable(StorageProblem.KEY_LOST), open.processing.state.value)
        assertEquals(Walk.UNAVAILABLE, open.processing.walk())
        assertTrue(runCatching { open.switch(ProcessingSettings()) }.isFailure)
        assertEquals(0, source.created)
        assertEquals(before, recordRows())
    }

    @Test
    fun aKeyThatFailsForAWhileOnlyDelays() = test {
        onlyNewTables()
        val source = FlakyKeySource(keys)
        source.failing = Int.MAX_VALUE
        val open = open(source)
        open.processing.open()
        assertEquals(ProcessingState.Unavailable(StorageProblem.KEYSTORE_UNAVAILABLE), open.processing.state.value)
        assertEquals(Walk.UNAVAILABLE, open.processing.walk())
        source.failing = 0
        open.finance.retry()
        assertEquals(Walk.NOTHING, open.processing.walk())
        assertEquals(1, open.ready.counts[DecisionState.DONE])
    }

    // Commits

    private class Outcome(val rows: Map<String, DecisionState>, val settings: ProcessingSettings)

    /**
     * Switches on and off around recorded events, including a catalog change. A kill at any commit is
     * followed by a restart of both stores and the same steps again.
     */
    private suspend fun scenario(faultAt: Int, fault: Fault): Pair<Outcome, List<String>> {
        var open = stocked()
        val start = commits
        faults[start + faultAt] = fault
        val ids = List(4) { event(if (it == 3) "com.example.second" else BANK_APP) }
        suspend fun step(block: suspend (Open) -> Unit) {
            try {
                block(open)
            } catch (_: Killed) {
                open = restart(open)
                block(open)
            } catch (_: SQLiteDiskIOException) {
                // The change failed and said so, so it is made again.
                block(open)
            }
        }
        // A walk that could not store its batch only says so; it is run again.
        suspend fun walk() = step {
            if (runCatching { it.drain() }.exceptionOrNull() is IllegalStateException) it.drain()
        }
        suspend fun append(event: CapturedEvent) {
            open.record(event)
        }
        step { it.switch(on()) }
        step { it.complete() }
        append(ids[0])
        walk()
        step { it.switch(on().copy(paused = true)) }
        step { it.complete() }
        append(ids[1])
        step { it.switch(on()) }
        step { it.complete() }
        append(ids[2])
        walk()
        step { open -> open.finance.update { it.linkPackage(bank, "com.example.second") } }
        step { it.complete() }
        append(ids[3])
        walk()
        return Outcome(rows(), open.ready.settings) to ids.map { it.id }
    }

    /** As the processor does until the switch is through. */
    private suspend fun Open.complete() {
        if (!processing.completeSwitch()) assertTrue(processing.completeSwitch())
    }

    private fun startOver() {
        runBlocking { opened.forEach { close(it) } }
        opened.clear()
        SQLiteDatabase.deleteDatabase(file)
        SQLiteDatabase.deleteDatabase(eventFile)
        faults.clear()
    }

    /** How many commits the scenario makes without a fault. */
    private suspend fun commitsOfTheScenario(): Int {
        val before = commits
        scenario(0, Fault.FAILS_INSTEAD)
        return commits - before - 1
    }

    private fun assertOutcome(at: String, outcome: Outcome, ids: List<String>) {
        assertEquals(at, on(), outcome.settings)
        for (i in listOf(0, 2, 3)) assertEquals("$at event $i", DecisionState.WAITING, outcome.rows[ids[i]])
        assertNull("$at paused event", outcome.rows[ids[1]])
    }

    @Test
    fun aKillAfterAnyCommitLosesAndRepeatsNothing() = test {
        val count = commitsOfTheScenario()
        assertTrue("switches, walks and a catalog change", count >= 10)
        for (at in 1..count) {
            startOver()
            val (outcome, ids) = scenario(at, Fault.DIES_AFTERWARDS)
            assertOutcome("commit $at", outcome, ids)
        }
    }

    @Test
    fun aCommitThatFailedAndArrivedCounts() = test {
        val count = commitsOfTheScenario()
        for (at in 1..count) {
            startOver()
            val (outcome, ids) = scenario(at, Fault.FAILS_AFTERWARDS)
            assertOutcome("commit $at", outcome, ids)
        }
    }

    @Test
    fun aCommitThatNeverArrivedIsMadeAgain() = test {
        val count = commitsOfTheScenario()
        for (at in 1..count) {
            startOver()
            val (outcome, ids) = scenario(at, Fault.FAILS_INSTEAD)
            assertOutcome("commit $at", outcome, ids)
        }
    }

    @Test
    fun aKillAfterARepairAResetOrASearchLosesNothing() = test {
        var open = stocked()
        open.switch(on())
        val id = open.record()
        val repair = damageEvent(id)
        open.drain()
        repair()

        suspend fun killed(block: suspend (Open) -> Unit) {
            faults[commits + 1] = Fault.DIES_AFTERWARDS
            assertTrue(runCatching { block(open) }.exceptionOrNull() is Killed)
            open = restart(open)
        }
        killed { it.processing.retryUnreadable() }
        assertEquals(mapOf(id to DecisionState.WAITING), rows())

        database { it.execSQL("DELETE FROM event_decisions") }
        damageRecord()
        open = restart(open)
        killed { it.processing.resetToOff() }
        assertTrue(open.ready.missed)
        killed { it.processing.lookForMissed() }
        killed { it.processing.walk() }
        open.drain()
        assertEquals(mapOf(id to DecisionState.UNCERTAIN), rows())
        assertEquals(false, open.ready.missed)
    }

    @Test
    fun anEventHistoryThatCannotBeReadOnlyDelaysTheWalk() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        val before = recordRows()
        open.events.down = true
        assertEquals(Walk.UNAVAILABLE, open.processing.walk())
        assertEquals(before, recordRows())
        open.events.down = false
        open.drain()
        assertEquals(mapOf(id to DecisionState.WAITING), rows())
    }

    @Test
    fun aWalkWhoseCommitFailsWritesNothingAndIsDoneAgain() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        val before = recordRows()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(Walk.UNAVAILABLE, open.processing.walk())
        assertEquals(before, recordRows())
        assertTrue(rows().isEmpty())
        open.drain()
        assertEquals(mapOf(id to DecisionState.WAITING), rows())
    }

    @Test
    fun aWalkWhoseCommitFailedButArrivedSucceeds() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        faults[commits + 1] = Fault.FAILS_AFTERWARDS
        assertEquals(Walk.NOTHING, open.processing.walk())
        assertEquals(mapOf(id to DecisionState.WAITING), rows())
        assertEquals(1, open.ready.counts[DecisionState.WAITING])
    }

    @Test
    fun aSwitchThatIsNotStoredChangesNothing() = test {
        val open = stocked()
        open.switch(on())
        val before = recordRows()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertTrue(runCatching { open.switch(on(listOf(bank, wallet))) }.isFailure)
        assertEquals(before, recordRows())
        assertEquals(on(), open.ready.settings)
    }

    @Test
    fun aRepairASearchAndAResetThatAreNotStoredCanBeRepeated() = test {
        val open = stocked()
        open.switch(on())
        val id = open.record()
        val repair = damageEvent(id)
        open.drain()
        repair()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(false, open.processing.retryUnreadable())
        assertEquals(DecisionState.PROBLEM, rows()[id])
        assertTrue(open.processing.retryUnreadable())
        assertEquals(DecisionState.WAITING, rows()[id])

        database { it.execSQL("DELETE FROM event_decisions") }
        damageRecord()
        val again = restart(open)
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertTrue(runCatching { again.processing.resetToOff() }.isFailure)
        assertEquals(ProcessingState.Damaged, again.processing.state.value)
        again.processing.resetToOff()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertTrue(runCatching { again.processing.lookForMissed() }.isFailure)
        again.processing.lookForMissed()
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(Walk.UNAVAILABLE, again.processing.walk())
        again.drain()
        assertEquals(mapOf(id to DecisionState.UNCERTAIN), rows())
    }

    // Concurrency

    /** The position after a switch is read with the lock held, so another switch cannot come between. */
    @Test
    fun aSwitchIsCompletedOnlyWithAPositionReadForIt() = test {
        val open = stocked()
        val read = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        open.events.afterPosition = {
            if (open.events.positions == 2) {
                read.complete(Unit)
                release.await()
            }
        }
        coroutineScope {
            val on = async(Dispatchers.Default) { open.switch(on()) }
            read.await()
            val off = async(Dispatchers.Default) { open.switch(ProcessingSettings()) }
            assertNull("waits for the first", withTimeoutOrNull(500) { off.await() })
            val between = open.record()
            release.complete(Unit)
            awaitAll(on, off)
            open.events.afterPosition = {}
            open.drain()
            // Recorded before the Off was stored, so the bank was on.
            assertEquals(mapOf(between to DecisionState.WAITING), rows())
        }
    }

    @Test
    fun eventsRecordedWhileABatchIsStoredAreReadNext() = test {
        val open = stocked()
        open.switch(on())
        val first = open.record()
        var late: String? = null
        beforeCommit = { if (late == null) late = runBlocking { open.record() } }
        open.processing.walk()
        beforeCommit = {}
        assertEquals(mapOf(first to DecisionState.WAITING), rows())
        open.drain()
        assertEquals(DecisionState.WAITING, rows()[late])
    }

    @Test
    fun twoWalkersGiveEachEventOneRow() = test {
        val open = stocked()
        open.switch(on())
        val ids = List(5) { open.record(event(key = "k")) }
        val both = CompletableDeferred<Unit>()
        var readers = 0
        open.events.afterRead = {
            if (++readers == 2) both.complete(Unit)
            both.await()
        }
        coroutineScope { List(2) { async(Dispatchers.Default) { open.processing.walk(3) } }.awaitAll() }
        open.events.afterRead = {}
        open.drain()
        assertEquals(ids.associateWith { DecisionState.WAITING }, rows())
        assertEquals("each post counted once", ids.take(4), open.found(ids[4]).decision.related)
    }

    // The check before anything is started

    @Test
    fun theOptInCheckNeedsNoKeyAndChangesNothing() = test {
        assertEquals(OptIn.NO, optIn(file))
        assertTrue(!file.exists())

        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 3 }
        assertEquals(OptIn.NO, optIn(file))
        database { assertEquals(3, it.version) }
        SQLiteDatabase.deleteDatabase(file)

        val open = stocked()
        assertEquals(OptIn.NO, optIn(file))
        open.switch(on())
        close(open)
        opened -= open
        keys.delete()
        assertEquals(OptIn.YES, optIn(file))
    }

    /** A kill in the middle of a commit leaves a journal that only a writer can roll back. */
    @Test
    fun theOptInCheckRollsBackWhatAKillLeft() = test {
        val open = stocked()
        open.switch(on())
        close(open)
        leaveAsKilledInACommit()

        assertEquals(OptIn.YES, optIn(file))

        database { assertEquals(FinanceDatabase.VERSION, it.version) }
        assertEquals("ok", database { it.strings("PRAGMA integrity_check") }.single())
    }

    @Test
    fun theOptInCheckUpgradesNothingWhereItRollsBack() = test {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 3 }
        leaveAsKilledInACommit()

        assertEquals(OptIn.NO, optIn(file))

        database { assertEquals(3, it.version) }
        assertTrue(database { it.strings("SELECT name FROM sqlite_master WHERE name = 'processing'") }.isEmpty())
    }

    /** The database and its journal as they are while a commit is under way, in place of the whole ones. */
    private fun leaveAsKilledInACommit() {
        val journal = File("${file.path}-journal")
        val torn = File("${file.path}-torn")
        val tornJournal = File("${file.path}-torn-journal")
        database { db ->
            db.disableWriteAheadLogging()
            db.execSQL("CREATE TABLE ballast (bytes BLOB)")
            db.rawQuery("PRAGMA cache_size = 1", null).use { it.moveToFirst() }
            db.beginTransaction()
            // More than the cache holds, so that pages reach the file before the commit.
            repeat(200) { db.execSQL("INSERT INTO ballast VALUES (randomblob(4000))") }
            file.copyTo(torn)
            journal.copyTo(tornJournal)
            db.endTransaction()
        }
        torn.copyTo(file, overwrite = true)
        tornJournal.copyTo(journal, overwrite = true)
        torn.delete()
        tornJournal.delete()
        assertThrows(SQLiteException::class.java) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) { }.use {
                DatabaseUtils.queryNumEntries(it, "sqlite_master")
            }
        }
    }

    @Test
    fun theOptInCheckDoesNotTakeALockedOrBrokenFileForNoRecord() = test {
        val open = stocked()
        close(open)
        opened -= open
        database {
            it.beginTransaction()
            it.execSQL("INSERT INTO processing VALUES (1, 1, x'00')")
            assertEquals(OptIn.UNKNOWN, runBlocking { optIn(file) })
            it.endTransaction()
        }
        file.writeBytes(ByteArray(4_096) { 1 })
        assertEquals(OptIn.UNKNOWN, optIn(file))
    }

    @Test
    fun aCatalogChangeWithoutARecordWritesNothingToTheNewTables() = test {
        val open = stocked()
        open.finance.update { it.linkPackage(bank, "com.example.second") }
        open.finance.update { it.setInstitutionArchived(bank, true) }
        assertTrue(recordRows().isEmpty())
        assertTrue(rows().isEmpty())
        assertEquals(0, open.events.positions)
    }

    private companion object {
        const val BANK_APP = "com.example.bank"
        const val WALLET_APP = "com.example.wallet"
        const val RESET_TIME = 5_000_000L
    }
}
