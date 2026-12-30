package skobkin.bankrobber.finance.rules

import kotlinx.serialization.json.Json
import skobkin.bankrobber.export.ExportMessage
import skobkin.bankrobber.export.ExportRecord
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.ExtraInfo
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.RemovalReason
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.model.StyledMessage
import java.math.BigDecimal

/**
 * The recorded notifications of `bank-robber-synthetic-v1.jsonl`, the rules and catalog they are tried
 * with, and what has to come out.
 */
object SyntheticReplay {
    val lines = requireNotNull(SyntheticReplay::class.java.getResource("/bank-robber-synthetic-v1.jsonl"))
        .readText()
        .removeSuffix("\n")
        .split("\n")

    /** The way back from the export schema. Unknown keys are refused. */
    private fun ExportRecord.toStored(seq: Long): StoredEvent {
        fun ExportMessage.back() = StyledMessage(text, timestamp, sender)
        val event = CapturedEvent(
            id = id,
            type = EventType.valueOf(type),
            capturedAt = capturedAt,
            timezoneId = timezoneId,
            utcOffsetSeconds = utcOffsetSeconds,
            packageName = packageName,
            appLabel = appLabel,
            key = key,
            notificationId = notificationId,
            tag = tag,
            groupKey = groupKey,
            group = group,
            isGroupSummary = isGroupSummary,
            channelId = channelId,
            flags = flags,
            category = category,
            postTime = postTime,
            notificationWhen = notificationWhen,
            removalReason = removalReason?.let { RemovalReason(it.code, it.name) },
            template = template,
            text = with(text) {
                NotificationText(
                    title, titleBig, this.text, bigText, subText, summaryText, infoText, textLines, tickerText,
                    conversationTitle, messages?.map { it.back() }, historicMessages?.map { it.back() },
                )
            },
            extras = extras.map { ExtraInfo(it.name, it.type) },
        )
        return StoredEvent(seq, event, comment)
    }

    val stored = lines.mapIndexed { index, line ->
        Json.decodeFromString(ExportRecord.serializer(), line).toStored(index + 1L)
    }

    /** By the one-based line of the file. */
    fun line(number: Int) = stored[number - 1].event

    // The test profile.

    val bank = transfer.institutionId
    val wallet = purchase.institutionId
    const val BANK_APP = "example.bank.ru"
    const val WALLET_APP = "example.wallet.kz"

    val catalog = FinanceCatalog(
        institutions = listOf(
            Institution(bank, "Demo Bank", packages = setOf(BANK_APP)),
            Institution(wallet, "Demo Wallet", packages = setOf(WALLET_APP)),
        ).associateBy { it.id },
        accounts = listOf(
            Account(savings, bank, "Savings", rub),
            Account(black, bank, "Black", rub),
            Account(gold, wallet, "Gold", kzt),
        ).associateBy { it.id },
        currencies = listOf(rub to "RUB", kzt to "KZT", usd to "USD", Bank.amd to "AMD")
            .map { (id, code) -> Currency(id, code, code, precision = 2) }
            .associateBy { it.id },
    )

    val message = setOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)

    fun channel(name: String) = Condition(setOf(SourceField.CHANNEL_ID), ConditionTest.EQUALS, listOf(name))

    fun words(text: String) = Condition(message, ConditionTest.CONTAINS, listOf(text))

    fun bankRule(number: Int, suffix: String, wording: String, values: Values, vararg reads: Read) = Rule(
        id = Bank.ruleId(number),
        name = "Bank $number",
        institutionId = bank,
        packageName = BANK_APP,
        purpose = Purpose.OPERATION,
        all = listOf(channel("channel_operations_0"), words(suffix)),
        reads = listOf(Read(message, listOf(Bank.template(wording)))) + reads,
        ignoredLines = listOf("Баланс"),
        values = values,
        currencyTokens = mapOf("₽" to rub),
    )

    fun transferRule(number: Int, suffix: String, from: AccountId) = bankRule(
        number, suffix, "Перевод на {booked}, $suffix", Values(TransactionType.TRANSFER, account = from),
    )

    /** As the notification says it: no destination. */
    val fromSavings = transferRule(1, "накоп. счет.", savings)
    val fromBlack = transferRule(2, "счет RUB.", black)

    fun Rule.to(destination: AccountId) = copy(
        defaults = listOf(Default(SideRole.DESTINATION, destination)),
        sameAmountOnBothSides = true,
    )

    val payment = bankRule(
        3, "Платеж на", "Платеж на {booked}, счет RUB", Values(TransactionType.EXPENSE, account = black),
        Read(setOf(SourceField.TITLE), listOf(Bank.template("{merchant}"))),
    )

    val goldPurchase = purchase.copy(all = purchase.all + channel("gold"))

    fun exclusion(number: Int, channel: String) = Rule(
        id = Bank.ruleId(number),
        name = "Exclusion $number",
        institutionId = wallet,
        packageName = WALLET_APP,
        purpose = Purpose.EXCLUSION,
        all = listOf(channel(channel)),
    )

    val promotions = exclusion(4, "stocks")
    val services = exclusion(5, "com.google.android.gms.availability")

    val operations = listOf(fromSavings.to(black), fromBlack.to(savings), payment, goldPurchase)
    val profile = operations + promotions + services

    // Expected results.

    val removals = listOf(4, 6, 7, 8, 9, 10, 11, 12, 13, 15, 20, 21, 24, 25, 31, 32, 33)
    val summaries = listOf(3, 5, 17, 23, 28)
    val excluded = mapOf(16 to promotions, 18 to promotions, 19 to promotions) +
        mapOf(26 to services, 29 to services, 30 to services)

    data class Expected(
        val type: TransactionType,
        val account: AccountId,
        val amount: String,
        val currency: CurrencyId,
        val to: AccountId? = null,
        val original: Pair<String, CurrencyId>? = null,
        val settlement: Settlement = Settlement.UNKNOWN,
        val merchant: String? = null,
    )

    fun bought(amount: String, original: Pair<String, CurrencyId>, merchant: String) = Expected(
        TransactionType.EXPENSE, gold, amount, kzt,
        original = original, settlement = Settlement.PENDING, merchant = merchant,
    )

    val proposals = mapOf(
        1 to Expected(TransactionType.TRANSFER, savings, "3450", rub, to = black),
        2 to Expected(TransactionType.TRANSFER, black, "2600", rub, to = savings),
        14 to Expected(TransactionType.EXPENSE, black, "1275", rub, merchant = "iBank.Games"),
        22 to bought("5032.15", "3800" to Bank.amd, "DEMO TEL"),
        27 to bought("98712.35", "215.40" to usd, "SAMPLE* PLAN"),
    )

    /** What the texts give as left on an account. */
    val balances = listOf(
        "123456.7", "32100.50", "30825.50", "487875.65", "475790.93", "555375.65", "470758.78", "372046.43",
    ).map(::BigDecimal)
}
