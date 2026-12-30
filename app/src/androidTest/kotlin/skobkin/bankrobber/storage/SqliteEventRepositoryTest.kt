package skobkin.bankrobber.storage

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class SqliteEventRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-events-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val keys = KeystoreKeySource(name)
    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    private fun open(source: KeySource = keys) = SqliteEventRepository(context, scope, file, source)

    /** A repository over one stored event that has no cipher cached, so the next write looks it up. */
    private suspend fun openWithoutCipher(flaky: FlakyKeySource): SqliteEventRepository {
        val first = open()
        first.append(event(1))
        first.close()
        flaky.failing = Int.MAX_VALUE
        val repository = open(flaky)
        assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, repository.opened().problem)
        flaky.failing = 0
        flaky.lookups = 0
        return repository
    }

    @After
    fun cleanUp() {
        scope.cancel()
        SQLiteDatabase.deleteDatabase(file)
        keys.delete()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(15_000) { block() } }

    private fun event(
        capturedAt: Long = 1_000,
        title: String? = "title",
        key: String = "0|pkg|1|null|1",
        packageName: String = "com.example.marker",
    ) = CapturedEvent(
        id = UUID.randomUUID().toString(),
        type = EventType.POSTED,
        capturedAt = capturedAt,
        timezoneId = "Europe/Moscow",
        utcOffsetSeconds = 10_800,
        packageName = packageName,
        appLabel = "Label",
        key = key,
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = false,
        channelId = "c",
        flags = 0,
        category = null,
        postTime = capturedAt,
        notificationWhen = capturedAt,
        removalReason = null,
        template = null,
        text = NotificationText(title = title, text = ""),
        extras = emptyList(),
    )

    private suspend fun SqliteEventRepository.loaded(condition: (HistorySnapshot) -> Boolean = { true }) =
        history.first { !it.loading && condition(it) }

    private suspend fun SqliteEventRepository.opened() = status.first { it.initialized }

    @Test
    fun startsEmptyWithoutCreatingAKey() = test {
        val repository = open()
        assertEquals(StorageStatus(initialized = true), repository.opened())
        assertTrue(repository.loaded().events.isEmpty())
        assertNull(keys.find())
    }

    @Test
    fun survivesANewInstance() = test {
        val first = open()
        val older = event(1_000, "half \uD83D")
        val newer = event(2_000)
        first.append(older)
        first.append(newer)
        first.setComment(older.id, "note\u00a0\n")
        first.close()

        val second = open()
        assertEquals(StorageStatus(true, 2, 2_000, null), second.opened())
        val events = second.loaded().events
        assertEquals(listOf(newer, older), events.map { it.event })
        assertEquals(listOf(null, "note\u00a0\n"), events.map { it.comment })
    }

    @Test
    fun keepsIdenticalContentSameKeyAndSameMillisecond() = test {
        val repository = open()
        val events = List(3) { event(capturedAt = 7, title = "same", key = "same") }
        events.forEach { repository.append(it) }
        val stored = repository.loaded { it.events.size == 3 }.events
        assertEquals(events.reversed().map { it.id }, stored.map { it.event.id })
        assertEquals(3L, repository.status.value.eventCount)
    }

    @Test
    fun concurrentAppendsDuringTheInitialLoadAreAllKept() = test {
        val first = open()
        val old = List(50) { event(it.toLong()) }
        old.forEach { first.append(it) }
        first.close()

        val second = open()
        val added = List(40) { event(1_000L + it) }
        val doomed = old.first()
        val expected = (old - doomed + added).map { it.id }.toSet()
        coroutineScope {
            val reader = async {
                second.loaded { snapshot -> snapshot.events.map { it.event.id }.toSet() == expected }
            }
            val writes = added.map { async(Dispatchers.Default) { second.append(it) } }
            val removal = async { second.delete(doomed.id) }
            (writes + removal).awaitAll()
            assertEquals(89, reader.await().events.size)
        }
        assertEquals(89L, second.status.value.eventCount)
    }

    @Test
    fun historyFollowsCommentsAndDeletes() = test {
        val repository = open()
        val one = event(1)
        val two = event(2)
        repository.append(one)
        coroutineScope {
            val seen = async { repository.loaded { it.events.size == 2 } }
            repository.append(two)
            seen.await()
        }
        repository.setComment(one.id, "")
        assertEquals("", repository.loaded { it.events.last().comment != null }.events.last().comment)
        repository.setComment(one.id, null)
        assertNull(repository.loaded { it.events.last().comment == null }.events.last().comment)
        repository.delete(two.id)
        assertEquals(listOf(one), repository.loaded { it.events.size == 1 }.events.map { it.event })
        assertEquals(StorageStatus(true, 1, 1, null), repository.status.value)
        assertTrue(runCatching { repository.setComment(two.id, "x") }.exceptionOrNull() is NoSuchElementException)
        repository.deleteAll()
        assertTrue(repository.loaded { it.events.isEmpty() }.events.isEmpty())
        assertEquals(StorageStatus(initialized = true), repository.status.value)
    }

    @Test
    fun lostKeyBlocksWritingUntilEverythingIsCleared() = test {
        val first = open()
        val kept = event()
        first.append(kept)
        first.close()
        keys.delete()

        val second = open()
        assertEquals(StorageProblem.KEY_LOST, second.opened().problem)
        assertTrue(runCatching { second.append(event()) }.exceptionOrNull() is KeyLostException)
        assertTrue(runCatching { second.setComment(kept.id, "x") }.isFailure)
        assertNull("no key may be created", keys.find())
        val snapshot = second.loaded()
        assertEquals(1, snapshot.unreadableCount)
        assertEquals(1L, second.status.value.eventCount)

        second.deleteAll()
        assertEquals(StorageStatus(initialized = true), second.status.value)
        second.append(event())
        assertEquals(0, second.loaded { it.events.size == 1 }.unreadableCount)
    }

    @Test
    fun missingKeyOnceIsRetried() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        flaky.missing = 1
        repository.append(event(2))
        assertEquals(StorageStatus(true, 2, 2, null), repository.status.value)
        assertEquals(2, repository.loaded { it.events.size == 2 }.events.size)
        assertEquals(0, flaky.created)
    }

    @Test
    fun keystoreErrorOnceIsRetried() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        flaky.failing = 1
        repository.append(event(2))
        assertEquals(StorageStatus(true, 2, 2, null), repository.status.value)
    }

    @Test
    fun lookupsFailingDuringOpenAreRetried() = test {
        val first = open()
        first.append(event(1))
        first.close()
        val flaky = FlakyKeySource(keys)
        flaky.missing = 2
        val repository = open(flaky)
        assertEquals(StorageStatus(true, 1, 1, null), repository.opened())
        assertEquals(1, repository.loaded().events.size)
    }

    @Test
    fun lastingKeystoreFailureIsReportedAndRetryRecovers() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        flaky.failing = Int.MAX_VALUE
        val error = runCatching { repository.append(event(2)) }.exceptionOrNull()
        assertTrue(error is KeystoreUnavailableException)
        assertEquals("one lookup per attempt", 3, flaky.lookups)
        assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, repository.status.value.problem)
        assertEquals(1, repository.loaded().unreadableCount)

        flaky.failing = 0
        repository.retry()
        assertEquals(StorageStatus(true, 1, 1, null), repository.status.value)
        assertEquals(1, repository.loaded { it.events.size == 1 }.events.size)
        assertEquals(0, flaky.created)
    }

    @Test
    fun keyMissingOnEveryAttemptIsLostButNeverReplaced() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        flaky.missing = Int.MAX_VALUE
        assertTrue(runCatching { repository.append(event(2)) }.exceptionOrNull() is KeyLostException)
        assertEquals(3, flaky.lookups)
        assertEquals(StorageProblem.KEY_LOST, repository.status.value.problem)
        assertEquals(0, flaky.created)

        flaky.missing = 0
        repository.retry()
        assertEquals(StorageStatus(true, 1, 1, null), repository.status.value)
    }

    @Test
    fun historyHiddenByAKeystoreFailureReturnsWithTheNextEvent() = test {
        historyReturnsWithTheNextEvent({ failing = Int.MAX_VALUE }, { failing = 0 })
    }

    @Test
    fun historyHiddenByAMissingKeyReturnsWithTheNextEvent() = test {
        historyReturnsWithTheNextEvent({ missing = Int.MAX_VALUE }, { missing = 0 })
    }

    private suspend fun historyReturnsWithTheNextEvent(
        breakKey: FlakyKeySource.() -> Unit,
        repairKey: FlakyKeySource.() -> Unit,
    ) = coroutineScope {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        flaky.breakKey()
        // Stays subscribed, as an open screen does.
        val collector = launch { repository.history.collect {} }
        assertEquals(
            HistorySnapshot(unreadableCount = 1, loading = false, stopped = true),
            repository.loaded(),
        )

        flaky.repairKey()
        repository.append(event(2))
        assertEquals(2, repository.loaded { it.unreadableCount == 0 }.events.size)
        assertEquals(StorageStatus(true, 2, 2, null), repository.status.value)
        collector.cancel()
    }

    @Test
    fun problemThatIsOverIsNotReportedAboveTheHistory() = test {
        val repository = openWithoutCipher(FlakyKeySource(keys))
        assertEquals(1, repository.loaded().events.size)
        assertNull(repository.status.value.problem)
    }

    @Test
    fun problemThatEndsDuringTheLoadIsNotReportedAboveTheHistory() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        // Enough to fail the check before the load, but not the load itself.
        flaky.failing = 3
        assertEquals(1, repository.loaded().events.size)
        repository.status.first { it.problem == null }
    }

    @Test
    fun retryDuringAnOutageKeepsTheLoadedHistory() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        coroutineScope {
            val collector = launch { repository.history.collect {} }
            assertEquals(1, repository.loaded().events.size)
            flaky.missing = Int.MAX_VALUE
            repository.retry()
            assertEquals(StorageProblem.KEY_LOST, repository.status.value.problem)
            assertNull(withTimeoutOrNull(1_000) { repository.history.first { it.events.isEmpty() } })
            collector.cancel()
        }
    }

    @Test
    fun retryDuringAnOutageKeepsAPartlyLoadedHistory() = test {
        val first = open()
        repeat(20) { first.append(event(it.toLong())) }
        first.close()
        val flaky = FlakyKeySource(keys)
        // Adds one more: 21 records, more than one chunk of the load.
        val repository = openWithoutCipher(flaky)
        coroutineScope {
            // Enough to fail the check before the load and the first record, but not the rest.
            flaky.failing = 6
            val collector = launch { repository.history.collect {} }
            val partial = repository.loaded()
            assertEquals(20, partial.events.size)
            assertEquals(1, partial.unreadableCount)
            assertTrue(partial.stopped)

            flaky.failing = Int.MAX_VALUE
            repository.retry()
            assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, repository.status.value.problem)
            assertNull(withTimeoutOrNull(1_000) { repository.history.first { it != partial } })
            collector.cancel()
        }
    }

    @Test
    fun retryReportsThatWritingStillFails() = test {
        val repository = openWithoutCipher(FlakyKeySource(keys))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { other ->
            // Leaves the database readable for everybody else, but not writable.
            other.beginTransactionNonExclusive()
            repository.retry()
            assertEquals(StorageStatus(true, 1, 1, StorageProblem.NOT_WRITABLE), repository.status.value)
            other.endTransaction()
        }
        repository.retry()
        assertEquals(StorageStatus(true, 1, 1, null), repository.status.value)
    }

    @Test
    fun retryReportsThatTheKeystoreStillFailsBeforeTheFirstRecord() = test {
        val flaky = FlakyKeySource(keys)
        val repository = open(flaky)
        flaky.failing = Int.MAX_VALUE
        assertTrue(runCatching { repository.append(event()) }.isFailure)
        // There is no record yet that would need the key for reading.
        repository.retry()
        assertEquals(StorageStatus(true, 0, null, StorageProblem.KEYSTORE_UNAVAILABLE), repository.status.value)

        flaky.failing = 0
        repository.retry()
        assertEquals(StorageStatus(true, 0, null, null), repository.status.value)
    }

    @Test
    fun appendingAStoredEventAgainChangesNothing() = test {
        val repository = open()
        val one = event()
        repository.append(one)
        repository.setComment(one.id, "kept")
        assertEquals("kept", repository.loaded { it.events.singleOrNull()?.comment != null }.events.single().comment)
        repository.append(one)
        assertEquals(1L, repository.status.value.eventCount)
        assertEquals("kept", repository.loaded().events.single().comment)
    }

    @Test
    fun everyDeletionIsReported() = test {
        var reported = 0
        val repository = SqliteEventRepository(context, scope, file, keys, onDeleted = { reported++ })
        val event = event()
        repository.append(event)
        assertEquals(0, reported)

        repository.delete(event.id)
        repository.deleteAll()

        assertEquals(2, reported)
        repository.close()
    }

    @Test
    fun deleteKeepsTheNewestTimeRight() = test {
        val repository = open()
        val events = List(3) { event(it + 1L) }
        events.forEach { repository.append(it) }
        repository.loaded { it.events.size == 3 }
        repository.delete(events[0].id)
        assertEquals(StorageStatus(true, 2, 3, null), repository.status.value)
        repository.delete(events[2].id)
        assertEquals(StorageStatus(true, 1, 2, null), repository.status.value)
    }

    @Test
    fun lastEventIsTheOneSavedLastAlsoAfterTheClockWasSetBack() = test {
        val repository = open()
        repository.append(event(2_000))
        repository.append(event(1_000))
        assertEquals(StorageStatus(true, 2, 1_000, null), repository.status.value)
        repository.close()
        assertEquals(StorageStatus(true, 2, 1_000, null), open().opened())
    }

    @Test
    fun numbersAreNotReusedAfterClearing() = test {
        val repository = open()
        repository.append(event(1))
        val before = repository.loaded().events.single().seq
        repository.deleteAll()
        repository.append(event(2))
        val after = repository.loaded { it.events.singleOrNull()?.event?.capturedAt == 2L }.events.single().seq
        assertTrue("$after after $before", after > before)
    }

    @Test
    fun replacedKeyLeavesRecordsCountedAndKept() = test {
        val first = open()
        first.append(event())
        first.close()
        keys.create()

        val second = open()
        val snapshot = second.loaded()
        assertEquals(1, snapshot.unreadableCount)
        assertTrue(snapshot.events.isEmpty())
        assertEquals(1L, second.status.value.eventCount)
        assertNull("a wrong key must read as a bad record", second.status.value.problem)
    }

    @Test
    fun databaseFilesContainNoPlaintext() = test {
        val repository = open()
        val one = event(title = "SECRET-TITLE-MARKER")
        repository.append(one)
        repository.setComment(one.id, "SECRET-COMMENT-MARKER")
        repository.close()
        val files = context.noBackupFilesDir.listFiles()!!.filter { it.name.startsWith(file.name) }
        assertTrue(files.isNotEmpty())
        for (stored in files) {
            val content = stored.readBytes().toString(Charsets.ISO_8859_1)
            for (marker in listOf("SECRET-TITLE", "SECRET-COMMENT", "com.example.marker", "Europe/Moscow")) {
                assertTrue("$marker in ${stored.name}", marker !in content)
            }
        }
    }

    @Test
    fun findsOneStoredEventWithItsCommentAndTellsAMissingOne() = test {
        val repository = open()
        val one = event()
        repository.append(one)
        repository.setComment(one.id, "kept")
        repository.close()

        val second = open()
        val found = second.find(one.id) as EventLookup.Found
        assertEquals(one to "kept", found.event.event to found.event.comment)
        assertEquals(EventLookup.Missing, second.find(UUID.randomUUID().toString()))
        second.delete(one.id)
        assertEquals(EventLookup.Missing, second.find(one.id))
    }

    @Test
    fun findTellsADamagedRecordApart() = test {
        val first = open()
        val one = event()
        first.append(one)
        first.close()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE events SET payload = x'00'")
        }
        val repository = open()
        repository.opened()
        assertEquals(EventLookup.Unreadable, repository.find(one.id))
        assertNull(repository.status.value.problem)
    }

    @Test
    fun findWithoutAKeyIsUnavailableAndCreatesNoneAndChangesNoHealth() = test {
        val first = open()
        val one = event()
        first.append(one)
        first.close()

        val flaky = FlakyKeySource(keys)
        val second = open(flaky)
        val healthy = second.opened()
        // Retry drops the cipher, and a failing key cannot give a new one.
        flaky.failing = Int.MAX_VALUE
        second.retry()
        val failing = second.status.value
        assertEquals(EventLookup.Unavailable, second.find(one.id))
        assertEquals(failing, second.status.value)
        flaky.failing = 0
        second.retry()
        flaky.missing = Int.MAX_VALUE
        second.retry()
        val lost = second.status.value
        assertEquals(EventLookup.Unavailable, second.find(one.id))
        assertEquals(lost, second.status.value)
        assertEquals(0, flaky.created)
        assertEquals(healthy.eventCount, second.status.value.eventCount)
    }

    @Test
    fun findOfACorruptDatabaseIsUnavailableAndLeavesItAsItIs() = test {
        val garbage = ByteArray(8192) { (it % 251).toByte() }
        file.writeBytes(garbage)
        val repository = open()
        repository.opened()
        assertEquals(EventLookup.Unavailable, repository.find(UUID.randomUUID().toString()))
        assertArrayEquals(garbage, file.readBytes())
        assertNull(keys.find())
    }

    @Test
    fun corruptDatabaseIsPreservedUntilCleared() = test {
        val garbage = ByteArray(8192) { (it % 251).toByte() }
        file.writeBytes(garbage)
        val repository = open()
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.opened().problem)
        assertTrue(runCatching { repository.append(event()) }.isFailure)
        repository.retry()

        coroutineScope {
            var latest = HistorySnapshot()
            // Stays subscribed, so that recovery has to reach an existing collector.
            val collector = launch { repository.history.collect { latest = it } }
            assertNull(
                "an unreadable database must not look like a complete history",
                withTimeoutOrNull(1_000) { repository.history.first { !it.loading } },
            )
            assertEquals(HistorySnapshot(loading = true, stopped = true), latest)
            assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.status.value.problem)
            assertArrayEquals(garbage, file.readBytes())

            repository.deleteAll()
            assertTrue(repository.loaded().events.isEmpty())
            val added = event()
            repository.append(added)
            assertEquals(listOf(added), repository.loaded { it.events.isNotEmpty() }.events.map { it.event })
            assertEquals(StorageStatus(true, 1, 1_000, null), repository.status.value)
            collector.cancel()
        }
    }

    private fun <T> database(block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    private fun tables() = database { db ->
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
    }

    private suspend fun SqliteEventRepository.batch(position: EventPosition? = null, limit: Int = 16) =
        after(position, limit) as EventRead.Batch

    private fun EventRead.Batch.events() = rows.map { (it as EventRow.Readable).stored.event }

    @Test
    fun thePositionGrowsWithEveryRecordAndStaysAfterADelete() = test {
        val repository = open()
        val start = checkNotNull(repository.position())
        val one = event(1)
        repository.append(one)
        val first = checkNotNull(repository.position())
        assertEquals(start.lifetime, first.lifetime)
        assertTrue(first.seq > start.seq)
        repository.delete(one.id)
        assertEquals(first, repository.position())
        repository.close()
        assertEquals(first, open().position())
    }

    @Test
    fun aLifetimeIsMadeByTheFirstReadAndEndsWithDeleteAll() = test {
        val repository = open()
        repository.append(event(1))
        repository.close()
        assertTrue("lifetime" !in tables())

        val read = checkNotNull(open().position())
        assertTrue("lifetime" in tables())
        assertEquals("the version 0.4.0 opens", 1, database { it.version })
        val again = open()
        assertEquals(read, again.position())

        again.deleteAll()
        val next = checkNotNull(again.position())
        assertTrue(next.lifetime != read.lifetime)
    }

    @Test
    fun theLastKnownPositionNeedsTheLifetimeToHaveBeenRead() = test {
        val repository = open()
        repository.append(event(1))
        assertNull(repository.lastKnown())
        val read = checkNotNull(repository.position())
        assertEquals(read, repository.lastKnown())
        repository.append(event(2))
        val appended = checkNotNull(repository.lastKnown())
        assertTrue(appended.seq > read.seq)
        assertEquals(appended, repository.position())
        repository.close()

        val second = open()
        assertNull(second.lastKnown())
        val batch = second.batch()
        assertEquals(batch.end, second.lastKnown())
        second.deleteAll()
        assertNull(second.lastKnown())
        second.append(event(3))
        assertNull(second.lastKnown())
    }

    @Test
    fun rowsAreReadInInsertionOrderFromAPosition() = test {
        val repository = open()
        val empty = repository.batch()
        assertEquals(EventRead.Batch(emptyList(), EventPosition(empty.end.lifetime, 0), false), empty)
        val events = List(5) { event(100L - it) }
        events.forEach { repository.append(it) }
        repository.setComment(events[0].id, "note")

        val first = repository.batch(limit = 2)
        assertEquals(events.subList(0, 2), first.events())
        assertEquals("note", (first.rows.first() as EventRow.Readable).stored.comment)
        assertEquals(first.rows.last().seq, first.end.seq)
        assertTrue(first.more)
        val rest = repository.batch(first.end, 3)
        assertEquals(events.subList(2, 5), rest.events())
        assertTrue(!rest.more)
        assertEquals(EventRead.Batch(emptyList(), rest.end, false), repository.batch(rest.end))
        assertEquals(rest.end, repository.position())
    }

    @Test
    fun aPositionOfAnotherDatabaseIsToldApart() = test {
        val repository = open()
        repository.append(event(1))
        val old = checkNotNull(repository.position())
        repository.deleteAll()
        repository.append(event(2))
        val read = repository.after(old, 16)
        assertEquals(EventRead.OtherLifetime(checkNotNull(repository.position()).lifetime), read)
    }

    @Test
    fun aRowThatCannotBeReadIsListedWithoutItsContent() = test {
        val repository = open()
        val events = List(3) { event(it.toLong()) }
        events.forEach { repository.append(it) }
        database {
            it.execSQL("UPDATE events SET payload = x'00' WHERE uuid = '${events[0].id}'")
            // Larger than what a cursor can hold, so the row cannot even be fetched.
            it.execSQL("UPDATE events SET payload = zeroblob(3000000) WHERE uuid = '${events[1].id}'")
        }
        val rows = repository.batch().rows
        assertEquals(events.take(2).map { it.id }, rows.take(2).map { (it as EventRow.Unreadable).id })
        assertEquals(events[2], (rows[2] as EventRow.Readable).stored.event)
        assertTrue("title" !in rows.toString() && "com.example" !in rows.toString())
        assertEquals(true, repository.exists(events[1].id))
    }

    @Test
    fun aRowThatReadsAsNullHasNoId() = test {
        val first = open()
        first.append(event(1))
        first.close()
        zeroFirstRecordHeader(file, "events")
        val row = open().batch().rows.single()
        assertNull((row as EventRow.Unreadable).id)
    }

    @Test
    fun aFailingKeyIsNotAnUnreadableRow() = test {
        val flaky = FlakyKeySource(keys)
        val repository = openWithoutCipher(flaky)
        val status = repository.status.value
        flaky.failing = Int.MAX_VALUE
        assertEquals(EventRead.Unavailable, repository.after(null, 16))
        flaky.failing = 0
        flaky.missing = Int.MAX_VALUE
        assertEquals(EventRead.Unavailable, repository.after(null, 16))
        assertEquals("reading leaves the status alone", status, repository.status.value)
        flaky.missing = 0
        assertEquals(1, repository.batch().rows.size)
    }

    @Test
    fun aRowWithAColumnOfAnotherTypeIsUnreadable() = test {
        val repository = open()
        repository.append(event(1))
        repository.append(event(2))
        database { it.execSQL("UPDATE events SET uuid = x'00' WHERE seq = (SELECT MIN(seq) FROM events)") }
        val rows = repository.batch().rows
        assertNull((rows[0] as EventRow.Unreadable).id)
        assertTrue(rows[1] is EventRow.Readable)
    }

    @Test
    fun anErrorThatIsNotAboutTheRowIsNotAnUnreadableRow() = test {
        val repository = openLosingTheColumn()
        assertEquals(EventRead.Unavailable, repository.after(null, 16))
        database { it.execSQL("ALTER TABLE events RENAME COLUMN moved TO payload") }
        assertTrue(repository.batch().rows.single() is EventRow.Readable)
    }

    @Test
    fun anErrorThatIsNotAboutTheRowIsNotAnUnreadableEvent() = test {
        val repository = openLosingTheColumn()
        val id = database { DatabaseUtils.stringForQuery(it, "SELECT uuid FROM events", null) }
        assertEquals(EventLookup.Unavailable, repository.find(id))
        database { it.execSQL("ALTER TABLE events RENAME COLUMN moved TO payload") }
        assertTrue(repository.find(id) is EventLookup.Found)
    }

    /**
     * One event, whose column is taken away between finding the row and fetching it, which the lookup of
     * the key comes between. That fails as an error of the disk would: not because of this row.
     */
    private suspend fun openLosingTheColumn(): SqliteEventRepository {
        var beforeLookup = {}
        val hooked = object : KeySource by keys {
            override fun find(): SecretKey? {
                beforeLookup()
                return keys.find()
            }
        }
        val repository = openWithoutCipher(FlakyKeySource(hooked))
        beforeLookup = {
            beforeLookup = {}
            database { it.execSQL("ALTER TABLE events RENAME COLUMN payload TO moved") }
        }
        return repository
    }

    /** A key in memory that tells of every use, which is once for each record that is decrypted. */
    private class WatchedKey(private val used: () -> Unit) : SecretKey, KeySource {
        override fun getAlgorithm() = "AES"

        override fun getFormat() = "RAW"

        override fun getEncoded(): ByteArray {
            used()
            return ByteArray(32)
        }

        override fun find(): SecretKey = this

        override fun create(): SecretKey = this

        override fun delete() = Unit
    }

    @Test
    fun readingDuringAHistoryLoadNeitherRestartsNorCutsIt() = test {
        val uses = AtomicInteger()
        var stopAt = 0
        val stopped = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val key = WatchedKey {
            if (uses.incrementAndGet() == stopAt) {
                stopped.complete(Unit)
                resume.await(10, TimeUnit.SECONDS)
            }
        }
        // Unconfined, so that a read is waiting for the lock as soon as it is called.
        val repository = SqliteEventRepository(context, scope, file, key, Dispatchers.Unconfined)
        repeat(40) { repository.append(event(it.toLong())) }
        // In the middle of the second chunk of the load, which holds the lock.
        stopAt = uses.get() + 20

        coroutineScope {
            val seen = mutableListOf<HistorySnapshot>()
            val collector = launch(Dispatchers.Default) {
                repository.history.collect { synchronized(seen) { seen += it } }
            }
            stopped.await()
            val read = async(Dispatchers.Unconfined) { repository.batch(limit = 3) to uses.get() }
            val position = async(Dispatchers.Unconfined) { repository.position() }
            resume.countDown()

            val (batch, usesAfterTheRead) = read.await()
            assertEquals(3, batch.rows.size)
            assertTrue("the load was still going", usesAfterTheRead < stopAt - 20 + 40 + 3)
            assertNotNull(position.await())
            assertEquals(40, repository.loaded().events.size)
            collector.cancel()
            collector.join()
            val sizes = seen.map { it.events.size }
            assertEquals("never started over", sizes.sorted(), sizes)
            assertTrue(seen.none { it.stopped })
        }
    }

    @Test
    fun existenceAndPositionNeedNoKey() = test {
        val first = open()
        val kept = event()
        first.append(kept)
        first.close()
        keys.delete()
        val second = open()
        assertEquals(true, second.exists(kept.id))
        assertEquals(false, second.exists(UUID.randomUUID().toString()))
        val others = List(80) { UUID.randomUUID().toString() }
        assertEquals(setOf(kept.id), second.existing((others + kept.id).toSet()))
        assertEquals(emptySet<String>(), second.existing(emptySet()))
        assertNotNull(second.position())
        assertEquals(EventRead.Unavailable, second.after(null, 16))
        assertNull("no key may be created", keys.find())
    }

    @Test
    fun anUnreadableDatabaseIsUnavailableToEveryRead() = test {
        file.writeBytes(ByteArray(8192) { (it % 251).toByte() })
        val repository = open()
        val status = repository.opened()
        assertNull(repository.position())
        assertNull(repository.lastKnown())
        assertNull(repository.exists(UUID.randomUUID().toString()))
        assertNull(repository.existing(setOf(UUID.randomUUID().toString())))
        assertEquals(EventRead.Unavailable, repository.after(null, 16))
        assertEquals(status, repository.status.value)
    }
}
