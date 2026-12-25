package skobkin.bankrobber.storage

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import javax.crypto.AEADBadTagException
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class SqliteFinanceRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-finance-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val keys = KeystoreKeySource(name)
    private val eventFile = File(context.noBackupFilesDir, "$name-events.db")
    private val eventKeys = KeystoreKeySource("$name-events")
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val opened = mutableListOf<SqliteFinanceRepository>()

    private val institutionA = InstitutionId.random()
    private val institutionB = InstitutionId.random()
    private val currencyX = CurrencyId.random()
    private val currencyY = CurrencyId.random()
    private val accountA = AccountId.random()
    private val accountB = AccountId.random()
    private val cardA = CardId.random()
    private val cardB = CardId.random()

    @After
    fun cleanUp() {
        runBlocking { opened.forEach { it.close() } }
        scope.cancel()
        SQLiteDatabase.deleteDatabase(file)
        SQLiteDatabase.deleteDatabase(eventFile)
        keys.delete()
        eventKeys.delete()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private fun open(source: KeySource = keys) =
        SqliteFinanceRepository(context, file, source).also { opened += it }

    private suspend fun opened(source: KeySource = keys) = open(source).also { it.open() }

    private val SqliteFinanceRepository.ready get() = state.value as FinanceState.Ready

    private val SqliteFinanceRepository.problem get() = (state.value as? FinanceState.Unavailable)?.problem

    /** Institution A with an account and a card linked to it, B with an account and an unlinked card. */
    private fun sample(catalog: FinanceCatalog) = catalog
        .addInstitution(institutionA, "Example Bank", "opened in spring")
        .addInstitution(institutionB, "Example Wallet", null)
        .linkPackage(institutionA, "com.example.bank")
        .addCustomCurrency(currencyX, CurrencyDetails("POINTS", "Bonus points", "pts", 0))
        .addCustomCurrency(currencyY, CurrencyDetails("MILES", "Air miles", null, 3))
        .addAccount(
            accountA,
            institutionA,
            AccountDetails("Everyday money", currencyX, listOf("*9876543210123"), "half \uD83D"),
        )
        .addAccount(accountB, institutionB, AccountDetails("Savings jar", currencyY))
        .addCard(cardA, institutionA, CardDetails("Blue plastic", "0042", setOf(accountA), listOf("Blue one")))
        .addCard(cardB, institutionB, CardDetails("Virtual card"))

    /** A stored sample, read back by a repository that is closed again. */
    private suspend fun stored(): FinanceCatalog {
        val repository = open()
        repository.update(::sample)
        return repository.ready.catalog.also { repository.close() }
    }

    private fun <T> database(block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    /**
     * Changes the database as the app never could: without foreign keys, so that one is violated.
     * Returns the table that each violated key refers to.
     */
    private fun violate(vararg statements: String): List<String> = database { db ->
        db.setForeignKeyConstraintsEnabled(false)
        statements.forEach(db::execSQL)
        db.rawQuery("PRAGMA foreign_key_check", null).use {
            buildList { while (it.moveToNext()) add(it.getString(2)) }.sorted()
        }.also { assertTrue("nothing is violated", it.isNotEmpty()) }
    }

    private fun link(card: CardId, account: AccountId, institution: InstitutionId) =
        "INSERT INTO card_accounts (card_id, account_id, institution_id) " +
            "VALUES ('${card.value}', '${account.value}', '${institution.value}')"

    /** Every row of every table, in a comparable form. */
    private fun rows(): List<String> = database { db ->
        listOf("institutions", "currencies", "accounts", "cards", "card_accounts").flatMap { table ->
            db.rawQuery("SELECT * FROM $table ORDER BY 1, 2", null).use {
                buildList {
                    while (it.moveToNext()) {
                        add(
                            (0 until it.columnCount).joinToString("|", "$table:") { column ->
                                if (it.getColumnName(column) == "payload") {
                                    it.getBlob(column).contentToString()
                                } else {
                                    it.getString(column)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    private fun payload(table: String, id: String): ByteArray = database { db ->
        db.rawQuery("SELECT payload FROM $table WHERE id = ?", arrayOf(id)).use {
            check(it.moveToFirst())
            it.getBlob(0)
        }
    }

    private fun setPayload(table: String, id: String, payload: ByteArray) = database { db ->
        db.execSQL("UPDATE $table SET payload = ? WHERE id = ?", arrayOf<Any>(payload, id))
    }

    private fun damage(table: String, id: String) {
        val blob = payload(table, id)
        blob[blob.size - 1] = (blob.last().toInt() xor 1).toByte()
        setPayload(table, id, blob)
    }

    /** Puts [json] where the payload of a row was, sealed as the repository would. */
    private fun reseal(table: String, id: String, purpose: RecordPurpose, json: String) =
        setPayload(table, id, RecordCipher(keys.find()!!).encrypt(json.toByteArray(), purpose, id))

    @Test
    fun startsEmptyWithoutCreatingAKey() = test {
        val repository = open()
        assertEquals(FinanceState.Loading, repository.state.value)
        assertTrue("constructing must not touch the disk", !file.exists())
        repository.open()
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
        repository.update { it }
        assertNull(keys.find())
    }

    @Test
    fun survivesANewInstance() = test {
        val expected = sample(FinanceCatalog())
        assertEquals(expected, stored())
        val second = opened()
        assertEquals(FinanceState.Ready(expected), second.state.value)
        assertEquals("half \uD83D", second.ready.catalog.accounts.getValue(accountA).notes)
    }

    @Test
    fun updateOpensTheStorageItself() = test {
        stored()
        val second = open()
        second.update { it.editInstitution(institutionA, "Renamed", null) }
        assertEquals("Renamed", second.ready.catalog.institutions.getValue(institutionA).name)
        assertEquals(4, second.ready.catalog.run { accounts.size + cards.size })
    }

    @Test
    fun changesAndDeletionsAreStored() = test {
        stored()
        val repository = opened()
        // Every kind of write at once: a new currency in use, the old one gone, links moved.
        val currencyZ = CurrencyId.random()
        val account = AccountId.random()
        repository.update {
            it.addCustomCurrency(currencyZ, CurrencyDetails("STARS", "Stars", null, 0))
                .editAccount(accountA, AccountDetails("Moved", currencyZ))
                .deleteCurrency(currencyX)
                .addAccount(account, institutionA, AccountDetails("Second", currencyZ))
                .editCard(cardA, CardDetails("Blue plastic", "0042", setOf(account)))
                .deleteCard(cardB)
                .deleteAccount(accountB)
                .deleteInstitution(institutionB)
                .deleteCurrency(currencyY)
        }
        val expected = repository.ready.catalog
        repository.update { it.setInstitutionArchived(institutionA, true) }
        repository.update { it.setInstitutionArchived(institutionA, false) }
        repository.close()
        assertEquals(FinanceState.Ready(expected), opened().state.value)
    }

    @Test
    fun deletingALinkedCardRemovesItsLinks() = test {
        val all = stored()
        val repository = opened()
        repository.update { it.deleteCard(cardA) }
        repository.close()
        assertTrue(rows().none { it.startsWith("card_accounts:") })
        assertEquals(FinanceState.Ready(all.deleteCard(cardA)), opened().state.value)
    }

    @Test
    fun aLinkedCardAndItsAccountCanBeDeletedTogether() = test {
        stored()
        val repository = opened()
        repository.update {
            it.deleteCard(cardA)
                .deleteAccount(accountA)
                .deleteCurrency(currencyX)
                .deleteInstitution(institutionA)
        }
        val expected = repository.state.value
        repository.close()
        assertTrue(rows().none { it.startsWith("card_accounts:") })
        assertEquals(expected, opened().state.value)
    }

    @Test
    fun anAccountCanBeUnlinkedAndDeletedInOneChange() = test {
        stored()
        val repository = opened()
        repository.update {
            it.editCard(cardA, CardDetails("Blue plastic", "0042")).deleteAccount(accountA)
        }
        val expected = repository.state.value
        repository.close()
        assertTrue(rows().none { it.startsWith("card_accounts:") })
        assertEquals(expected, opened().state.value)
    }

    @Test
    fun anEntityUnderAnotherIdIsNotStored() = test {
        stored()
        val repository = opened()
        val state = repository.state.value
        val before = rows()
        val error = runCatching {
            repository.update {
                val institution = it.institutions.getValue(institutionA)
                it.copy(institutions = it.institutions + (InstitutionId.random() to institution))
            }
        }.exceptionOrNull()
        assertTrue("$error", error is IllegalArgumentException)
        assertEquals(state, repository.state.value)
        assertEquals(before, rows())
    }

    @Test
    fun storedPayloadsAreBoundToTypeAndId() = test {
        stored()
        val cipher = RecordCipher(keys.find()!!)
        val records = listOf(
            Triple("institutions", RecordPurpose.INSTITUTION, institutionA.value),
            Triple("currencies", RecordPurpose.CURRENCY, currencyX.value),
            Triple("accounts", RecordPurpose.ACCOUNT, accountA.value),
            Triple("cards", RecordPurpose.CARD, cardA.value),
        )
        for ((table, purpose, id) in records) {
            val blob = payload(table, id)
            cipher.decrypt(blob, purpose, id)
            for (other in RecordPurpose.entries - purpose) {
                assertThrows(AEADBadTagException::class.java) { cipher.decrypt(blob, other, id) }
            }
            for (other in listOf(institutionB.value, "")) {
                assertThrows(AEADBadTagException::class.java) { cipher.decrypt(blob, purpose, other) }
            }
        }
    }

    @Test
    fun databaseFilesContainNoPlaintext() = test {
        stored()
        val repository = opened()
        repository.update { it.editInstitution(institutionB, "Example Wallet Plus", "second note") }
        repository.close()
        val markers = listOf(
            "Example Bank", "opened in spring", "Example Wallet", "second note", "com.example.bank",
            "POINTS", "Bonus points", "MILES", "Everyday money", "*9876543210123", "Savings jar",
            "Blue plastic", "Blue one", "0042", "Virtual card",
        )
        // The IDs are in the clear and may by chance contain four digits of their own.
        val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        val files = context.noBackupFilesDir.listFiles()!!.filter { it.name.startsWith(file.name) }
        assertTrue(files.isNotEmpty())
        for (stored in files) {
            val content = stored.readBytes().toString(Charsets.ISO_8859_1).replace(uuid, "")
            for (marker in markers) {
                for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
                    val bytes = marker.toByteArray(charset).toString(Charsets.ISO_8859_1)
                    assertTrue("$marker as $charset in ${stored.name}", bytes !in content)
                }
            }
        }
    }

    @Test
    fun payloadsSwappedBetweenAccountsDoNotDecrypt() = test {
        stored()
        val first = payload("accounts", accountA.value)
        setPayload("accounts", accountA.value, payload("accounts", accountB.value))
        setPayload("accounts", accountB.value, first)
        val state = opened().ready
        assertTrue(state.catalog.accounts.isEmpty())
        // Both accounts and the card linked to one of them.
        assertEquals(3, state.unreadable)
        assertEquals(setOf(cardB), state.catalog.cards.keys)
    }

    @Test
    fun payloadsSwappedBetweenAnAccountAndACardDoNotDecrypt() = test {
        stored()
        val account = payload("accounts", accountB.value)
        setPayload("accounts", accountB.value, payload("cards", cardB.value))
        setPayload("cards", cardB.value, account)
        val state = opened().ready
        assertEquals(setOf(accountA), state.catalog.accounts.keys)
        assertEquals(setOf(cardA), state.catalog.cards.keys)
        assertEquals(2, state.unreadable)
    }

    private suspend fun assertReadOnly(expected: FinanceCatalog, unreadable: Int) {
        val before = rows()
        val repository = opened()
        assertEquals(FinanceState.Ready(expected, unreadable), repository.state.value)
        assertTrue(repository.ready.readOnly)
        var ran = false
        val error = runCatching {
            repository.update {
                ran = true
                it.addInstitution(InstitutionId.random(), "New", null)
            }
        }.exceptionOrNull()
        assertTrue("$error", error is ReadOnlyCatalogException)
        assertTrue(!ran)
        repository.retry()
        assertEquals(unreadable, repository.ready.unreadable)
        repository.close()
        assertEquals(before, rows())
    }

    @Test
    fun aDamagedInstitutionHidesWhatIsInIt() = test {
        val all = stored()
        damage("institutions", institutionA.value)
        val expected = all.copy(
            institutions = all.institutions - institutionA,
            accounts = all.accounts - accountA,
            cards = all.cards - cardA,
        )
        assertReadOnly(expected, 3)
    }

    @Test
    fun aDamagedCurrencyHidesItsAccountsAndTheirCards() = test {
        val all = stored()
        damage("currencies", currencyX.value)
        val expected = all.copy(
            currencies = all.currencies - currencyX,
            accounts = all.accounts - accountA,
            cards = all.cards - cardA,
        )
        assertReadOnly(expected, 3)
    }

    @Test
    fun aDamagedAccountHidesTheCardsLinkedToIt() = test {
        val all = stored()
        damage("accounts", accountA.value)
        assertReadOnly(all.copy(accounts = all.accounts - accountA, cards = all.cards - cardA), 2)
    }

    @Test
    fun aDamagedCardHidesOnlyItself() = test {
        val all = stored()
        damage("cards", cardA.value)
        assertReadOnly(all.copy(cards = all.cards - cardA), 1)
    }

    @Test
    fun anOversizedPayloadHidesOnlyItsRecord() = test {
        val all = stored()
        // More than the window through which Android reads a row.
        setPayload("cards", cardB.value, ByteArray(3 * 1024 * 1024))
        val repository = opened()
        assertEquals(FinanceState.Ready(all.copy(cards = all.cards - cardB), 1), repository.state.value)
    }

    @Test
    fun aFieldThisVersionDoesNotKnowMakesTheRecordUnreadable() = test {
        val all = stored()
        val json = """{"id":"${institutionB.value}","name":"Example Wallet","newer":1}"""
        reseal("institutions", institutionB.value, RecordPurpose.INSTITUTION, json)
        val expected = all.copy(
            institutions = all.institutions - institutionB,
            accounts = all.accounts - accountB,
            cards = all.cards - cardB,
        )
        assertReadOnly(expected, 3)
    }

    @Test
    fun aPayloadThatDoesNotParseOrNamesAnotherRowIsUnreadable() = test {
        val all = stored()
        reseal("cards", cardA.value, RecordPurpose.CARD, "Blue plastic")
        val other = """{"id":"${CardId.random().value}","institutionId":"${institutionB.value}","name":"Other"}"""
        reseal("cards", cardB.value, RecordPurpose.CARD, other)
        assertReadOnly(all.copy(cards = emptyMap()), 2)
    }

    @Test
    fun clearColumnsThatDisagreeMakeTheRecordUnreadable() = test {
        val all = stored()
        database {
            it.execSQL("UPDATE accounts SET currency_id = '${currencyX.value}' WHERE id = '${accountB.value}'")
        }
        assertReadOnly(all.copy(accounts = all.accounts - accountB), 1)
    }

    @Test
    fun aLinkRemovedBehindTheAppsBackMakesTheCardUnreadable() = test {
        val all = stored()
        database { it.execSQL("DELETE FROM card_accounts") }
        assertReadOnly(all.copy(cards = all.cards - cardA), 1)
    }

    @Test
    fun aLinkedCardRemovedBehindTheAppsBackIsReported() = test {
        val all = stored()
        violate("DELETE FROM cards WHERE id = '${cardA.value}'")
        assertReadOnly(all.copy(cards = all.cards - cardA), 1)
    }

    @Test
    fun linksOfACardThatIsNotStoredCountOnce() = test {
        val all = stored()
        val missing = CardId.random()
        violate(link(missing, accountA, institutionA), link(missing, accountB, institutionB))
        assertReadOnly(all, 1)
        violate(link(CardId.random(), accountA, institutionA))
        assertReadOnly(all, 2)
    }

    @Test
    fun anAccountWithoutItsInstitutionIsUnreadable() = test {
        stored()
        val repository = opened()
        repository.update { it.deleteCard(cardB) }
        val all = repository.ready.catalog
        repository.close()
        violate("DELETE FROM institutions WHERE id = '${institutionB.value}'")
        val expected = all.copy(
            institutions = all.institutions - institutionB,
            accounts = all.accounts - accountB,
        )
        assertReadOnly(expected, 1)
    }

    @Test
    fun aCardWithoutItsInstitutionIsUnreadable() = test {
        stored()
        val repository = opened()
        repository.update { it.deleteAccount(accountB) }
        val all = repository.ready.catalog
        repository.close()
        violate("DELETE FROM institutions WHERE id = '${institutionB.value}'")
        val expected = all.copy(institutions = all.institutions - institutionB, cards = all.cards - cardB)
        assertReadOnly(expected, 1)
    }

    @Test
    fun anAccountWithoutItsCurrencyIsUnreadable() = test {
        val all = stored()
        violate("DELETE FROM currencies WHERE id = '${currencyY.value}'")
        val expected = all.copy(currencies = all.currencies - currencyY, accounts = all.accounts - accountB)
        assertReadOnly(expected, 1)
    }

    @Test
    fun aLinkToAnAccountThatIsNotStoredMakesOnlyItsCardUnreadable() = test {
        val all = stored()
        violate(link(cardB, AccountId.random(), institutionB))
        assertReadOnly(all.copy(cards = all.cards - cardB), 1)
    }

    @Test
    fun aLinkNamingAnotherInstitutionThanBothEndsMakesItsCardUnreadable() = test {
        val all = stored()
        // Card and account share an institution, so both keys of the link break at once.
        val broken = violate("UPDATE card_accounts SET institution_id = '${institutionB.value}'")
        assertEquals(listOf("accounts", "cards"), broken)
        assertReadOnly(all.copy(cards = all.cards - cardA), 1)
    }

    @Test
    fun aLinkAtOddsWithItsCardOnlyMakesTheCardUnreadable() = test {
        val all = stored()
        assertEquals(listOf("cards"), violate(link(cardA, accountB, institutionB)))
        assertReadOnly(all.copy(cards = all.cards - cardA), 1)
    }

    @Test
    fun aLinkAtOddsWithItsAccountOnlyMakesTheCardUnreadable() = test {
        val all = stored()
        assertEquals(listOf("accounts"), violate(link(cardA, accountB, institutionA)))
        assertReadOnly(all.copy(cards = all.cards - cardA), 1)
    }

    @Test
    fun linksWithoutAnyEntityMakeAnEmptyCatalogReadOnlyUntilReset() = test {
        stored()
        keys.delete()
        violate(
            "DELETE FROM cards",
            "DELETE FROM accounts",
            "DELETE FROM institutions",
            "DELETE FROM currencies",
        )
        assertReadOnly(FinanceCatalog(), 1)
        assertNull(keys.find())

        val repository = opened()
        repository.reset()
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
        repository.update(::sample)
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
    }

    @Test
    fun aRowThatVanishedRollsTheWholeChangeBack() = test {
        stored()
        val repository = opened()
        database { it.execSQL("DELETE FROM cards WHERE id = '${cardB.value}'") }
        val error = runCatching {
            repository.update { it.editInstitution(institutionA, "Renamed", null).deleteCard(cardB) }
        }.exceptionOrNull()
        assertTrue("$error", error is IllegalStateException)
        // Read again, so the state tells what is stored.
        assertEquals("Example Bank", repository.ready.catalog.institutions.getValue(institutionA).name)
        assertTrue(cardB !in repository.ready.catalog.cards)
        assertEquals(0, repository.ready.unreadable)
    }

    @Test
    fun concurrentAdditionsAllSurvive() = test {
        stored()
        val repository = opened()
        val ids = List(50) { AccountId.random() }
        coroutineScope {
            ids.map { id ->
                async(Dispatchers.Default) {
                    repository.update {
                        it.addAccount(id, institutionA, AccountDetails("Account", currencyX))
                    }
                }
            }.awaitAll()
        }
        assertTrue(repository.ready.catalog.accounts.keys.containsAll(ids))
        repository.close()
        assertEquals(52, opened().ready.catalog.accounts.size)
    }

    @Test
    fun concurrentEditsOfDifferentFieldsBothSurvive() = test {
        stored()
        val repository = opened()
        coroutineScope {
            listOf(
                async(Dispatchers.Default) {
                    repository.update { it.editInstitution(institutionB, "Renamed", null) }
                },
                async(Dispatchers.Default) {
                    repository.update { it.linkPackage(institutionB, "com.example.wallet") }
                },
                async(Dispatchers.Default) {
                    repository.update { it.setInstitutionArchived(institutionB, true) }
                },
            ).awaitAll()
        }
        repository.close()
        val institution = opened().ready.catalog.institutions.getValue(institutionB)
        assertEquals("Renamed", institution.name)
        assertEquals(setOf("com.example.wallet"), institution.packages)
        assertTrue(institution.archived)
    }

    @Test
    fun aTransformThatThrowsChangesNothing() = test {
        stored()
        val repository = opened()
        val state = repository.state.value
        val before = rows()
        val failure = UnsupportedOperationException()
        val error = runCatching { repository.update { throw failure } }.exceptionOrNull()
        assertTrue("$error", error is UnsupportedOperationException)
        assertSame(state, repository.state.value)
        assertEquals(before, rows())
    }

    @Test
    fun aFailureInTheMiddleOfAWriteChangesNothing() = test {
        stored()
        val flaky = FlakyKeySource(keys)
        val repository = opened(flaky)
        val catalog = repository.ready.catalog
        val before = rows()
        database {
            it.execSQL("CREATE TRIGGER no_cards BEFORE INSERT ON cards BEGIN SELECT RAISE(ABORT, 'no'); END")
        }
        val institution = InstitutionId.random()
        val currency = CurrencyId.random()
        val account = AccountId.random()
        val change = { old: FinanceCatalog ->
            old.addInstitution(institution, "Third", null)
                .addCustomCurrency(currency, CurrencyDetails("STARS", "Stars", null, 0))
                .addAccount(account, institution, AccountDetails("New", currency))
                .addCard(CardId.random(), institution, CardDetails("New", accountIds = setOf(account)))
                .deleteCard(cardB)
        }
        // Unconfined, so that even a state that is replaced at once is seen.
        val seen = CopyOnWriteArrayList<FinanceState>()
        val collector = scope.launch(Dispatchers.Unconfined) { repository.state.collect { seen += it } }
        flaky.lookups = 0
        assertTrue(runCatching { repository.update(change) }.isFailure)
        collector.cancel()
        assertEquals("nothing is published before the commit", listOf(FinanceState.Ready(catalog)), seen.toList())
        assertEquals("the key is looked up again to read everything again", 1, flaky.lookups)
        assertEquals(FinanceState.Ready(catalog), repository.state.value)
        assertEquals(before, rows())

        database { it.execSQL("DROP TRIGGER no_cards") }
        repository.update(change)
        assertEquals(3, repository.ready.catalog.accounts.size)
        val expected = repository.state.value
        repository.close()
        assertEquals(expected, opened().state.value)
    }

    @Test
    fun aFullDiskIsReportedAsNotWritable() = test {
        stored()
        val repository = opened()
        val state = repository.state.value
        val before = rows()
        // With the highest number taken, AUTOINCREMENT fails like a full disk. That happens while links
        // are deleted, where SQLite answers it by rolling back the whole transaction by itself.
        database {
            it.execSQL("CREATE TABLE used_up (n INTEGER PRIMARY KEY AUTOINCREMENT, x)")
            it.execSQL("INSERT INTO used_up VALUES (${Long.MAX_VALUE}, 0)")
            it.execSQL(
                "CREATE TRIGGER no_space BEFORE DELETE ON card_accounts " +
                    "BEGIN INSERT INTO used_up (x) VALUES (0); END",
            )
        }
        val error = runCatching { repository.update { it.deleteCard(cardA) } }.exceptionOrNull()
        assertTrue("$error", error is NotWritableException)
        assertTrue("${error?.cause}", error?.cause is SQLiteFullException)
        assertEquals(state, repository.state.value)
        assertEquals(before, rows())

        database { it.execSQL("DROP TRIGGER no_space") }
        repository.update { it.deleteCard(cardA) }
        assertTrue(cardA !in repository.ready.catalog.cards)
    }

    @Test
    fun aFailedCommitIsReported() = test {
        stored()
        val repository = opened()
        val state = repository.state.value
        val before = rows()
        // Every statement works; only the commit finds the row without its parent.
        database {
            it.execSQL("CREATE TABLE parents (id INTEGER PRIMARY KEY)")
            it.execSQL("CREATE TABLE orphans (id REFERENCES parents(id) DEFERRABLE INITIALLY DEFERRED)")
            it.execSQL("CREATE TRIGGER late AFTER DELETE ON cards BEGIN INSERT INTO orphans VALUES (1); END")
        }
        val error = runCatching { repository.update { it.deleteCard(cardB) } }.exceptionOrNull()
        assertTrue("$error", error is SQLiteConstraintException)
        assertEquals(state, repository.state.value)
        assertEquals(before, rows())
    }

    @Test
    fun cancellingTheCallerDoesNotLoseAnAcceptedChange() = test {
        stored()
        val repository = opened()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = scope.async {
            repository.update {
                started.countDown()
                release.await()
                it.editInstitution(institutionB, "Renamed first", null)
            }
        }
        started.await()
        // Accepted, but waiting for its turn when the caller goes away.
        val second = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.update { it.editInstitution(institutionA, "Renamed", null) }
        }
        second.cancel()
        release.countDown()
        first.await()
        second.join()
        assertEquals("Renamed", repository.ready.catalog.institutions.getValue(institutionA).name)
        repository.close()
        assertEquals("Renamed", opened().ready.catalog.institutions.getValue(institutionA).name)
    }

    @Test
    fun aMissingKeyWithRecordsIsReportedAndNeverReplaced() = test {
        stored()
        keys.delete()
        val before = rows()
        val flaky = FlakyKeySource(keys)
        val repository = opened(flaky)
        assertEquals(StorageProblem.KEY_LOST, repository.problem)
        assertEquals(3, flaky.lookups)
        val error = runCatching { repository.update { FinanceCatalog() } }.exceptionOrNull()
        assertTrue("$error", error is KeyLostException)
        repository.retry()
        assertEquals(StorageProblem.KEY_LOST, repository.problem)
        assertEquals(0, flaky.created)
        assertNull(keys.find())
        repository.close()
        assertEquals(before, rows())
    }

    @Test
    fun aKeyMissingOnceIsRetried() = test {
        val all = stored()
        val flaky = FlakyKeySource(keys)
        flaky.missing = 2
        assertEquals(FinanceState.Ready(all), opened(flaky).state.value)
    }

    @Test
    fun aFailingKeySourceRecoversThroughRetry() = test {
        val all = stored()
        val flaky = FlakyKeySource(keys)
        flaky.failing = Int.MAX_VALUE
        val repository = opened(flaky)
        assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, repository.problem)
        val error = runCatching { repository.update { it } }.exceptionOrNull()
        assertTrue("$error", error is KeystoreUnavailableException)

        flaky.failing = 0
        repository.retry()
        assertEquals(FinanceState.Ready(all), repository.state.value)
        assertEquals(0, flaky.created)
    }

    @Test
    fun aKeyThatFailsInUseIsNotCountedAsABadRecord() = test {
        stored()
        // Found, but unusable: no AES key has this length.
        val unusable = object : KeySource by keys {
            override fun find() = javax.crypto.spec.SecretKeySpec(ByteArray(7), "AES")
        }
        assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, opened(unusable).problem)
    }

    /** Nothing is stored, so a key that does not work is replaced by the first save. */
    private suspend fun assertSaveReplacesTheKey(source: FlakyKeySource) {
        val repository = opened(source)
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
        assertEquals("opening creates no key", 0, source.created)
        repository.update(::sample)
        assertEquals(1, source.created)
        val expected = FinanceState.Ready(sample(FinanceCatalog()))
        assertEquals(expected, repository.state.value)
        repository.close()
        assertEquals(expected, opened().state.value)
    }

    @Test
    fun anUnusableKeyIsReplacedWhileNothingIsStored() = test {
        keys.create()
        assertSaveReplacesTheKey(FlakyKeySource(keys).apply { unusable = true })
    }

    @Test
    fun aKeyThatCannotBeLookedUpIsReplacedWhileNothingIsStored() = test {
        keys.create()
        assertSaveReplacesTheKey(FlakyKeySource(keys).apply { failing = Int.MAX_VALUE })
    }

    @Test
    fun aKeyThatFailsHalfwayThroughASaveLeavesNothingSealedWithIt() = test {
        val probe = BreakableKey()
        RecordCipher(probe).encrypt(ByteArray(1), RecordPurpose.CARD, "")
        // Good for one record of the several.
        val old = BreakableKey().apply { readsLeft = probe.reads }
        var created = 0
        val source = object : KeySource by keys {
            override fun find(): SecretKey = if (created == 0) old else keys.find()!!

            override fun create(): SecretKey = keys.create().also { created++ }
        }
        val repository = opened(source)
        repository.update(::sample)
        assertEquals(1, created)
        repository.close()
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), opened().state.value)
    }

    @Test
    fun anUnusableKeyWithRecordsIsNeverReplaced() = test {
        val all = stored()
        val before = rows()
        val flaky = FlakyKeySource(keys).apply { unusable = true }
        val repository = opened(flaky)
        assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, repository.problem)
        val error = runCatching { repository.update { FinanceCatalog() } }.exceptionOrNull()
        assertTrue("$error", error is KeystoreUnavailableException)
        assertEquals(0, flaky.created)
        assertEquals(before, rows())

        flaky.unusable = false
        repository.retry()
        assertEquals(FinanceState.Ready(all), repository.state.value)
    }

    @Test
    fun aReplacementThatFailsStoresNothing() = test {
        keys.create()
        val flaky = FlakyKeySource(keys).apply {
            unusable = true
            createFails = true
        }
        val repository = opened(flaky)
        suspend fun assertSaveFails() {
            val error = runCatching { repository.update(::sample) }.exceptionOrNull()
            assertTrue("$error", error is KeystoreUnavailableException)
            assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
            assertEquals(emptyList<String>(), rows())
        }
        assertSaveFails()

        flaky.createFails = false
        flaky.createsUnusable = true
        flaky.created = 0
        assertSaveFails()
        assertEquals("replaced once per save", 1, flaky.created)

        flaky.createsUnusable = false
        repository.update(::sample)
        repository.close()
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), opened().state.value)
    }

    /** Stores [content], then lets the key stop working in a repository that is open: [change] must fail. */
    private suspend fun assertKeptWhenItStartsFailing(
        content: (FinanceCatalog) -> FinanceCatalog,
        change: (FinanceCatalog) -> FinanceCatalog,
    ) {
        // Held by the repository once it is open, so it is the key itself that has to stop working.
        val key = BreakableKey()
        var created = 0
        val source = object : KeySource by keys {
            override fun find(): SecretKey = key

            override fun create(): SecretKey = keys.create().also { created++ }
        }
        val first = open(source)
        first.update(content)
        first.close()
        val repository = opened(source)
        assertEquals(FinanceState.Ready(content(FinanceCatalog())), repository.state.value)
        val before = rows()

        key.readsLeft = 0
        val error = runCatching { repository.update(change) }.exceptionOrNull()
        assertTrue("$error", error is KeystoreUnavailableException)
        assertEquals(0, created)
        assertEquals(before, rows())
        repository.close()
    }

    @Test
    fun aKeyThatStartsFailingAfterOpeningIsNotReplaced() = test {
        assertKeptWhenItStartsFailing(::sample) { it.editInstitution(institutionA, "Renamed", null) }
    }

    @Test
    fun aSingleStoredCurrencyKeepsItsKey() = test {
        assertKeptWhenItStartsFailing(
            { it.addCustomCurrency(currencyX, CurrencyDetails("POINTS", "Bonus points", "pts", 0)) },
            { it.addInstitution(institutionA, "Example Bank", null) },
        )
    }

    @Test
    fun aSingleStoredInstitutionKeepsItsKey() = test {
        assertKeptWhenItStartsFailing(
            { it.addInstitution(institutionA, "Example Bank", null) },
            { it.editInstitution(institutionA, "Renamed", null) },
        )
    }

    @Test
    fun aDatabaseThatCannotBeOpenedIsReportedAsUnreadable() = test {
        val all = stored()
        val repository = open()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { other ->
            // Exclusive: nobody else can even read the file.
            other.beginTransaction()
            try {
                repository.open()
                assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
                assertTrue(runCatching { repository.update { it } }.isFailure)
            } finally {
                other.endTransaction()
            }
        }
        repository.retry()
        assertEquals(FinanceState.Ready(all), repository.state.value)
    }

    /** A software key that stops working after [readsLeft] uses of its bytes. */
    private class BreakableKey : SecretKey {
        var readsLeft = Int.MAX_VALUE
        var reads = 0
        private val bytes = ByteArray(32) { it.toByte() }

        override fun getAlgorithm() = "AES"

        override fun getFormat() = "RAW"

        override fun getEncoded(): ByteArray {
            reads++
            return if (readsLeft-- > 0) bytes.clone() else ByteArray(7)
        }
    }

    @Test
    fun aCorruptFileIsLeftAsItIs() = test {
        val garbage = ByteArray(8192) { (it % 251).toByte() }
        file.writeBytes(garbage)
        val repository = opened()
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
        assertTrue(runCatching { repository.update(::sample) }.isFailure)
        repository.retry()
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
        repository.close()
        assertArrayEquals(garbage, file.readBytes())
        assertNull(keys.find())
    }

    /** [repair] lets the key source work again, once the reset is over. */
    private suspend fun assertResets(repository: SqliteFinanceRepository, repair: () -> Unit = {}) {
        assertNotNull("there must be a key to delete", keys.find())
        repository.reset()
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
        assertNull(keys.find())
        repair()
        repository.update(::sample)
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
    }

    @Test
    fun resetRecoversFromEveryProblemAndLeavesTheEventsAlone() = test {
        val events = events()
        val event = event()
        events.append(event)

        stored()
        // The key is only hidden, so that its deletion by the reset shows.
        val hiding = FlakyKeySource(keys)
        hiding.missing = Int.MAX_VALUE
        val lost = opened(hiding)
        assertEquals(StorageProblem.KEY_LOST, lost.problem)
        assertResets(lost) { hiding.missing = 0 }
        lost.close()

        // Each leg leaves a stored sample and its key for the next one.
        val flaky = FlakyKeySource(keys)
        flaky.failing = Int.MAX_VALUE
        val failing = opened(flaky)
        assertEquals(StorageProblem.KEYSTORE_UNAVAILABLE, failing.problem)
        assertResets(failing) { flaky.failing = 0 }
        failing.close()

        damage("institutions", institutionA.value)
        val readOnly = opened()
        assertTrue(readOnly.ready.readOnly)
        assertResets(readOnly)
        readOnly.close()

        file.writeBytes(ByteArray(8192) { (it % 251).toByte() })
        val corrupt = opened()
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, corrupt.problem)
        assertResets(corrupt)

        assertNotNull(eventKeys.find())
        events.close()
        assertEquals(listOf(event), events().history.first { !it.loading }.events.map { it.event })
    }

    @Test
    fun clearingTheHistoryLeavesTheCatalogReadable() = test {
        val all = stored()
        val events = events()
        events.append(event())
        events.deleteAll()
        events.close()
        assertEquals(FinanceState.Ready(all), opened().state.value)
    }

    @Test
    fun brokenFinanceStorageDoesNotStopRecording() = test {
        file.writeBytes(ByteArray(8192) { (it % 251).toByte() })
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, opened().problem)
        val events = events()
        val event = event()
        events.append(event)
        assertEquals(listOf(event), events.history.first { !it.loading }.events.map { it.event })
        assertNull(events.status.value.problem)
        events.close()
    }

    private fun events() = SqliteEventRepository(context, scope, eventFile, eventKeys)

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
}
