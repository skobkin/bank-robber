package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import java.util.UUID

/** A small synthetic bank: Example Bank in roubles and drams, and whatever a test adds. */
object Bank {
    val rub = CurrencyId("21000000-0000-0000-0000-000000000001")
    val amd = CurrencyId("21000000-0000-0000-0000-000000000002")
    val usd = CurrencyId("21000000-0000-0000-0000-000000000003")
    val kzt = CurrencyId("21000000-0000-0000-0000-000000000004")
    val id = InstitutionId("11000000-0000-0000-0000-000000000001")
    val other = InstitutionId("11000000-0000-0000-0000-000000000002")
    val black = AccountId("31000000-0000-0000-0000-000000000001")
    val blackCard = AccountId("31000000-0000-0000-0000-000000000002")
    val dram = AccountId("31000000-0000-0000-0000-000000000003")
    val gold = AccountId("31000000-0000-0000-0000-000000000004")
    val elsewhere = AccountId("31000000-0000-0000-0000-000000000005")
    val mir = CardId("41000000-0000-0000-0000-000000000001")
    val subs = CardId("41000000-0000-0000-0000-000000000002")
    val flex = CardId("41000000-0000-0000-0000-000000000003")
    const val APP = "com.example.bank"

    val catalog = FinanceCatalog(
        institutions = listOf(
            Institution(id, "Example Bank", packages = setOf(APP)),
            Institution(other, "Other Bank"),
        ).associateBy { it.id },
        accounts = listOf(
            Account(black, id, "Black", rub),
            Account(blackCard, id, "Black Card", rub),
            Account(dram, id, "Dram", amd),
            Account(gold, id, "Gold", kzt),
            Account(elsewhere, other, "Elsewhere", rub),
        ).associateBy { it.id },
        cards = listOf(
            Card(mir, id, "MIR", lastFour = "0007", accountIds = setOf(black)),
            Card(subs, id, "Subscriptions", listOf("subs"), "0007", setOf(black)),
            Card(flex, id, "Flex", listOf("flex"), accountIds = setOf(black, dram)),
        ).associateBy { it.id },
        currencies = listOf(
            Currency(rub, "RUB", "Ruble", precision = 2),
            Currency(amd, "AMD", "Dram", precision = 2),
            Currency(usd, "USD", "Dollar", precision = 2),
            Currency(kzt, "KZT", "Tenge", precision = 2),
        ).associateBy { it.id },
    )

    val BODY = setOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)

    fun ruleId(number: Int) = RuleId("61000000-0000-0000-0000-%012d".format(java.util.Locale.ROOT, number))

    fun contains(text: String, fields: Set<SourceField> = BODY) =
        Condition(fields, ConditionTest.CONTAINS, listOf(text))

    fun template(text: String, onlyBookedIn: CurrencyId? = null) = Option(Pattern(template = text), onlyBookedIn)

    fun regex(text: String) = Option(Pattern(regex = text))

    fun read(vararg options: Option) = Read(BODY, options.toList())

    fun read(template: String) = read(template(template))

    /** A payment from Black: every text with a body matches. */
    fun rule(
        vararg templates: String,
        number: Int = 1,
        institution: InstitutionId = id,
        values: Values = Values(type = TransactionType.EXPENSE, account = black),
        conditions: List<Condition> = listOf(Condition(BODY, ConditionTest.PRESENT)),
    ) = Rule(
        id = ruleId(number),
        name = "Rule $number",
        institutionId = institution,
        packageName = APP,
        purpose = Purpose.OPERATION,
        all = conditions,
        reads = templates.map { read(it) },
        values = values,
        currencyTokens = mapOf("₽" to rub),
    )

    fun default(account: AccountId = black, onlyIfDestination: AccountId? = null) =
        Default(SideRole.PRIMARY, account, onlyIfDestination)

    fun event(
        text: String? = null,
        fields: NotificationText = NotificationText(title = "Payment", text = text),
        id: String = UUID.nameUUIDFromBytes("$fields".toByteArray()).toString(),
    ) = CapturedEvent(
        id = id,
        type = EventType.POSTED,
        capturedAt = 1_700_000_001_000,
        timezoneId = "Asia/Yerevan",
        utcOffsetSeconds = 14_400,
        packageName = APP,
        appLabel = null,
        key = "key",
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = false,
        channelId = null,
        flags = 0,
        category = null,
        postTime = 1_700_000_000_000,
        notificationWhen = 1_700_000_000_000,
        removalReason = null,
        template = null,
        text = fields,
        extras = emptyList(),
    )

    fun evaluate(
        event: CapturedEvent,
        vararg rules: Rule,
        catalog: FinanceCatalog = this.catalog,
        lookups: LookupState = LookupState.NotConfigured,
    ) = skobkin.bankrobber.finance.rules.evaluate(
        event, CompiledRules.of(rules.toList()), catalog, catalogComplete = true, lookups = lookups,
    )

    fun evaluate(text: String, vararg rules: Rule, catalog: FinanceCatalog = this.catalog) =
        evaluate(event(text), *rules, catalog = catalog)
}
