package skobkin.bankrobber.ui.finance.rules

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.finance.FinanceUiTest

/** An institution with one account, one recorded notification and a rule that reads it. */
abstract class RuleEditorUiTest : FinanceUiTest() {
    protected val institution = InstitutionId.random()
    protected val account = AccountId.random()

    protected val stored get() = (container.rules.state.value as RulesState.Ready).rules.map { it.rule }

    protected fun seedBank() = seed {
        it.addInstitution(institution, "Example Bank", null)
            .linkPackage(institution, APP)
            .account(account, institution, "Black", "RUB")
    }

    protected val rouble: CurrencyId get() = checkNotNull(catalog.currencyByCode("RUB")).id

    /** The reset between tests leaves the events, and those of others would be listed and compared too. */
    @Before
    @After
    fun removeEvents() = runBlocking { container.events.deleteAll() }

    protected fun record(text: String, id: String = UUID.randomUUID().toString()): String = runBlocking {
        container.events.append(event(id, text))
        id
    }

    protected fun cardPurchase() = Rule(
        id = RuleId.random(),
        name = "Card purchase",
        institutionId = institution,
        packageName = APP,
        purpose = Purpose.OPERATION,
        all = listOf(Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("Purchase"))),
        reads = listOf(
            Read(setOf(SourceField.TEXT), listOf(Option(Pattern(template = "Purchase {booked} at {merchant}. Balance {any}")))),
        ),
        values = Values(type = TransactionType.EXPENSE, account = account),
        currencyTokens = mapOf("\u20bd" to rouble),
    )

    protected fun save(rule: Rule): RuleId = runBlocking { container.rules.save(rule, null).rule.id }

    private fun event(id: String, text: String) = CapturedEvent(
        id = id,
        type = EventType.POSTED,
        capturedAt = 1_790_000_000_000,
        timezoneId = "UTC",
        utcOffsetSeconds = 0,
        packageName = APP,
        appLabel = "Example Bank",
        key = id,
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = false,
        channelId = null,
        flags = 0,
        category = null,
        postTime = 0,
        notificationWhen = 0,
        removalReason = null,
        template = null,
        text = NotificationText(title = "Example Bank", text = text),
        extras = emptyList(),
    )

    protected companion object {
        const val APP = "com.example.bank"
        const val PURCHASE = "Purchase 1 250,50 \u20bd at Coffee House. Balance 3 000 \u20bd"
    }
}
