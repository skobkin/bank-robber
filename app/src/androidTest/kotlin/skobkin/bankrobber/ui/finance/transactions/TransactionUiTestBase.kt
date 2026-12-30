package skobkin.bankrobber.ui.finance.transactions

import android.database.sqlite.SQLiteDatabase
import android.os.ParcelFileDescriptor
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.Money
import skobkin.bankrobber.finance.formatMoney
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.storage.NewEvidence
import skobkin.bankrobber.storage.TransactionEdit
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.ui.finance.FinanceUiTest
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** A bank with a tenge account, and transactions and notifications stored as the app stores them. */
@OptIn(ExperimentalTestApi::class)
abstract class TransactionUiTestBase : FinanceUiTest() {
    protected val institution = InstitutionId.random()
    protected val tenge = AccountId.random()

    @Before
    fun prepare() {
        runBlocking { container.events.deleteAll() }
        seed {
            it.addInstitution(institution, "Example Bank", null)
                .account(tenge, institution, "Everyday", "KZT")
                .useTemplate(checkNotNull(IsoCurrencies.find("AMD")), CurrencyId.random())
        }
    }

    @After
    fun removeEvents() = runBlocking { container.events.deleteAll() }

    /** The commands that put back what a test has changed of how the device displays. */
    private val displayBefore = mutableListOf<String>()

    @After
    fun restoreDisplay() = displayBefore.forEach { shell(it) }

    /** The largest common font size. */
    protected fun useLargeFont() {
        val before = shell("settings get system font_scale")
        displayBefore +=
            if (before == "null") "settings delete system font_scale" else "settings put system font_scale $before"
        shell("settings put system font_scale 2.0")
        awaitThat { rule.activity.resources.configuration.fontScale == 2f }
    }

    protected fun useDarkTheme() {
        displayBefore += "cmd uimode night " + shell("cmd uimode night").substringAfter(": ")
        shell("cmd uimode night yes")
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString().trim() }
    }

    private fun currency(code: String) = checkNotNull(catalog.currencyByCode(code))

    protected fun money(amount: String, code: String) = PartialMoney(BigDecimal(amount), currency(code).id)

    private val locale get() = rule.activity.resources.configuration.locales[0]

    /** The amount as the screens show it. */
    protected fun shown(amount: String, code: String): String = formatMoney(
        Money.of(BigDecimal(amount), currency(code).id),
        currency(code),
        locale,
    )

    /** The amount as an amount field writes it: without groups, with the separator of the device's language. */
    protected fun plain(amount: String): String = amount.replace('.', decimalSeparator(locale))

    /** How the date picker names a day, in the language of the device. */
    @OptIn(ExperimentalMaterial3Api::class)
    protected fun pickerDay(day: LocalDate): String = checkNotNull(
        DatePickerDefaults.dateFormatter()
            .formatDate(day.toEpochDay() * 86_400_000, locale, forContentDescription = true),
    )

    /** 10 072,38 KZT debited for something that cost 7 620 AMD. */
    protected fun purchase(account: AccountId? = tenge) = Transaction(
        id = TransactionId.random(),
        type = TransactionType.EXPENSE,
        occurrence = Occurrence(1_780_000_000_000, 14_400, "Asia/Yerevan"),
        createdAt = 0,
        editedAt = 0,
        review = Review.DRAFT,
        primary = Side(account, null, money("10072.38", "KZT")),
        original = money("7620", "AMD"),
        merchant = MERCHANT,
    )

    protected fun store(
        transaction: Transaction,
        saveAs: SaveAs = SaveAs.NEEDS_REVIEW,
        events: Set<String> = emptySet(),
        base: Long? = null,
    ): StoredTransaction = runBlocking {
        // Beside whatever rests on the notification already.
        val evidence = events.map { event ->
            NewEvidence(event, container.transactions.ofEvent(event).map { it.id }.toSet())
        }
        container.transactions.save(TransactionEdit(transaction, base, saveAs, evidence = evidence.toSet()))
    }

    protected fun find(transaction: Transaction) = runBlocking { container.transactions.find(transaction.id) }

    protected fun stored(transaction: Transaction) = (find(transaction) as TransactionLookup.Found).stored.transaction

    protected fun record(title: String = TITLE): String {
        val id = UUID.randomUUID().toString()
        runBlocking {
            container.events.append(
                CapturedEvent(
                    id = id,
                    type = EventType.POSTED,
                    capturedAt = 1_780_000_000_000,
                    timezoneId = "Asia/Yerevan",
                    utcOffsetSeconds = 14_400,
                    packageName = "com.example.bank",
                    appLabel = "Example Bank",
                    key = "key",
                    notificationId = 1,
                    tag = null,
                    groupKey = null,
                    group = null,
                    isGroupSummary = false,
                    channelId = null,
                    flags = 0,
                    category = null,
                    postTime = 1_780_000_000_000,
                    notificationWhen = 0,
                    removalReason = null,
                    template = null,
                    text = NotificationText(title = title, text = TEXT),
                    extras = emptyList(),
                ),
            )
        }
        return id
    }

    protected fun openTransactions() = tap("Transactions")

    /** The row of the list, which reads as one item. */
    protected fun row(text: String = MERCHANT) = hasText(text) and hasClickAction() and !hasAnyAncestor(isDialog())

    protected fun awaitPart(text: String) = await(hasText(text, substring = true))

    /** Changes the last byte of a payload, so that it no longer authenticates. */
    protected fun damage(table: String, id: String) = changeDatabase { db ->
        val payload = db.rawQuery("SELECT payload FROM $table WHERE id = ?", arrayOf(id)).use {
            check(it.moveToFirst())
            it.getBlob(0)
        }
        payload[payload.lastIndex] = (payload.last().toInt() xor 1).toByte()
        db.execSQL("UPDATE $table SET payload = ? WHERE id = ?", arrayOf<Any>(payload, id))
    }

    /** The app cannot write such a kind, but storage can turn one into it. */
    protected fun damage(relation: Relation) = changeDatabase { db ->
        db.execSQL("PRAGMA ignore_check_constraints = 1")
        val pair = arrayOf(relation.from.value, relation.to.value)
        db.execSQL("UPDATE transaction_relations SET kind = 'FEF' WHERE from_id = ? AND to_id = ?", pair)
    }

    /** Changes the file behind the back of the app and has it read again. */
    protected fun changeDatabase(change: (SQLiteDatabase) -> Unit) = runBlocking {
        val finance = container.finance as SqliteFinanceRepository
        finance.close()
        val file = File(app.noBackupFilesDir, "finance.db")
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(change)
        finance.retry()
    }

    protected companion object {
        const val MERCHANT = "Example Market"
        const val TITLE = "Synthetic payment"
        const val TEXT = "Card purchase\nsynthetic second line"
    }
}
