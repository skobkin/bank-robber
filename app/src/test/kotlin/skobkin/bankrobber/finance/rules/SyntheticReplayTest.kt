package skobkin.bankrobber.finance.rules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.export.ExportMessage
import skobkin.bankrobber.export.ExportRecord
import skobkin.bankrobber.export.JsonlExporter
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.LookupState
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
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.ui.finance.rules.Change
import skobkin.bankrobber.ui.finance.rules.ComparisonInput
import skobkin.bankrobber.ui.finance.rules.ComparisonState
import skobkin.bankrobber.ui.finance.rules.Difference
import skobkin.bankrobber.ui.finance.rules.HistoryComparison
import skobkin.bankrobber.ui.finance.rules.RuleDraft
import java.io.ByteArrayOutputStream
import java.math.BigDecimal

private val lines = requireNotNull(SyntheticReplay::class.java.getResource("/bank-robber-synthetic-v1.jsonl"))
    .readText()
    .removeSuffix("\n")
    .split("\n")

private object SyntheticReplay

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

private val stored = lines.mapIndexed { index, line ->
    Json.decodeFromString(ExportRecord.serializer(), line).toStored(index + 1L)
}

/** By the one-based line of the file. */
private fun line(number: Int) = stored[number - 1].event

// The test profile.

private val bank = transfer.institutionId
private val wallet = purchase.institutionId
private const val BANK_APP = "example.bank.ru"
private const val WALLET_APP = "example.wallet.kz"

private val catalog = FinanceCatalog(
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

private val message = setOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)

private fun channel(name: String) = Condition(setOf(SourceField.CHANNEL_ID), ConditionTest.EQUALS, listOf(name))

private fun words(text: String) = Condition(message, ConditionTest.CONTAINS, listOf(text))

private fun bankRule(number: Int, suffix: String, wording: String, values: Values, vararg reads: Read) = Rule(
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

private fun transferRule(number: Int, suffix: String, from: AccountId) = bankRule(
    number, suffix, "Перевод на {booked}, $suffix", Values(TransactionType.TRANSFER, account = from),
)

/** As the notification says it: no destination. */
private val fromSavings = transferRule(1, "накоп. счет.", savings)
private val fromBlack = transferRule(2, "счет RUB.", black)

private fun Rule.to(destination: AccountId) = copy(
    defaults = listOf(Default(SideRole.DESTINATION, destination)),
    sameAmountOnBothSides = true,
)

private val payment = bankRule(
    3, "Платеж на", "Платеж на {booked}, счет RUB", Values(TransactionType.EXPENSE, account = black),
    Read(setOf(SourceField.TITLE), listOf(Bank.template("{merchant}"))),
)

private val goldPurchase = purchase.copy(all = purchase.all + channel("gold"))

private fun exclusion(number: Int, channel: String) = Rule(
    id = Bank.ruleId(number),
    name = "Exclusion $number",
    institutionId = wallet,
    packageName = WALLET_APP,
    purpose = Purpose.EXCLUSION,
    all = listOf(channel(channel)),
)

private val promotions = exclusion(4, "stocks")
private val services = exclusion(5, "com.google.android.gms.availability")

private val operations = listOf(fromSavings.to(black), fromBlack.to(savings), payment, goldPurchase)
private val profile = operations + promotions + services

// Expected results.

private val removals = listOf(4, 6, 7, 8, 9, 10, 11, 12, 13, 15, 20, 21, 24, 25, 31, 32, 33)
private val summaries = listOf(3, 5, 17, 23, 28)
private val excluded = mapOf(16 to promotions, 18 to promotions, 19 to promotions) +
    mapOf(26 to services, 29 to services, 30 to services)

private data class Expected(
    val type: TransactionType,
    val account: AccountId,
    val amount: String,
    val currency: CurrencyId,
    val to: AccountId? = null,
    val original: Pair<String, CurrencyId>? = null,
    val settlement: Settlement = Settlement.UNKNOWN,
    val merchant: String? = null,
)

private fun bought(amount: String, original: Pair<String, CurrencyId>, merchant: String) = Expected(
    TransactionType.EXPENSE, gold, amount, kzt,
    original = original, settlement = Settlement.PENDING, merchant = merchant,
)

private val proposals = mapOf(
    1 to Expected(TransactionType.TRANSFER, savings, "3450", rub, to = black),
    2 to Expected(TransactionType.TRANSFER, black, "2600", rub, to = savings),
    14 to Expected(TransactionType.EXPENSE, black, "1275", rub, merchant = "iBank.Games"),
    22 to bought("5032.15", "3800" to Bank.amd, "DEMO TEL"),
    27 to bought("98712.35", "215.40" to usd, "SAMPLE* PLAN"),
)

/** What the texts give as left on an account. */
private val balances = listOf(
    "123456.7", "32100.50", "30825.50", "487875.65", "475790.93", "555375.65", "470758.78", "372046.43",
).map(::BigDecimal)

class SyntheticReplayTest {
    private fun evaluated(event: CapturedEvent, rules: List<Rule> = profile) =
        evaluate(event, CompiledRules.of(rules), catalog, true, LookupState.NotConfigured)

    private fun same(expected: String?, actual: BigDecimal?) =
        if (expected == null) assertNull(actual) else assertEquals("$actual", 0, BigDecimal(expected).compareTo(actual))

    private fun check(at: String, expected: Expected, result: Evaluation) {
        assertEquals("$at ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(at, emptyList<OpenPoint>(), result.openPoints)
        val transaction = result.proposal!!
        assertEquals(at, expected.type, transaction.type)
        assertEquals(at, expected.account, transaction.primary.accountId)
        same(expected.amount, transaction.primary.money.amount)
        assertEquals(at, expected.currency, transaction.primary.money.currencyId)
        assertEquals(at, expected.to, transaction.destination.accountId)
        same(expected.amount.takeIf { expected.to != null }, transaction.destination.money.amount)
        assertEquals(at, expected.currency.takeIf { expected.to != null }, transaction.destination.money.currencyId)
        same(expected.original?.first, transaction.original.amount)
        assertEquals(at, expected.original?.second, transaction.original.currencyId)
        assertEquals(at, expected.settlement, transaction.settlement)
        assertEquals(at, expected.merchant, transaction.merchant)
        if (expected.to != null) {
            fun kinds(value: Value) = result.origins.getValue(value).map { it.kind }
            assertEquals(at, listOf(OriginKind.DEFAULT), kinds(Value.TO_ACCOUNT))
            assertEquals(at, listOf(OriginKind.COPIED), kinds(Value.RECEIVED))
        }
    }

    /** Every amount an evaluation names, as a value or as a possible one. */
    private fun amounts(result: Evaluation): List<BigDecimal> {
        val proposed = result.proposal?.let {
            listOfNotNull(it.primary.money.amount, it.destination.money.amount, it.original.amount)
        }.orEmpty()
        return proposed + result.openPoints.flatMap { it.candidates }
            .mapNotNull { (it as? Candidate.Amount)?.amount }
    }

    private fun noBalance(result: Evaluation) =
        assertEquals(emptyList<BigDecimal>(), amounts(result).filter { a -> balances.any { it.compareTo(a) == 0 } })

    @Test
    fun theAdapterLosesNothingOfAnExportLine() {
        assertEquals(33, lines.size)
        val written = ByteArrayOutputStream()
        JsonlExporter.write(stored, written)
        assertEquals(lines, written.toByteArray().decodeToString().removeSuffix("\n").split("\n"))
    }

    @Test
    fun everyLineEndsAsExpected() {
        val results = stored.map { evaluated(it.event) }

        results.forEachIndexed { index, result ->
            val number = index + 1
            val at = "line $number"
            noBalance(result)
            when (number) {
                in proposals -> check(at, proposals.getValue(number), result)
                in excluded -> {
                    assertEquals(at, Outcome.EXCLUDED, result.outcome)
                    assertEquals(at, listOf(excluded.getValue(number).id), result.excluding)
                }
                else -> {
                    assertEquals(at, Outcome.SKIPPED, result.outcome)
                    val why = if (number in removals) SkipReason.REMOVAL else SkipReason.GROUP_SUMMARY
                    assertEquals(at, why, result.skipped)
                    assertEquals(at, number in summaries, number !in removals)
                }
            }
        }
        assertEquals(
            mapOf(Outcome.COMPLETE to 5, Outcome.EXCLUDED to 6, Outcome.SKIPPED to 22),
            results.groupingBy { it.outcome }.eachCount(),
        )
    }

    @Test
    fun aTransferWithoutADestinationAsksForIt() {
        for ((number, rule) in listOf(1 to fromSavings, 2 to fromBlack)) {
            val result = evaluated(line(number), listOf(fromSavings, fromBlack, payment))
            assertEquals(Outcome.REVIEW, result.outcome)
            assertEquals(
                setOf(
                    Issue.MissingAccount(SideRole.DESTINATION),
                    Issue.MissingAmount(SideRole.DESTINATION),
                    Issue.MissingCurrency(SideRole.DESTINATION),
                ),
                result.openPoints.map { it.issue }.toSet(),
            )
            assertEquals(List(3) { Reason.ISSUE }, result.openPoints.map { it.reason })
            val transaction = result.proposal!!
            assertEquals(rule.values.account, transaction.primary.accountId)
            same(proposals.getValue(number).amount, transaction.primary.money.amount)
            assertNull(transaction.destination.accountId)
            assertNull(transaction.destination.money.amount)
            noBalance(result)
        }
    }

    @Test
    fun withoutTheExclusionsTheSameNotificationsAreUnmatched() {
        val outcomes = excluded.keys.associateWith { evaluated(line(it), operations).outcome }
        assertEquals(excluded.keys.associateWith { Outcome.UNMATCHED }, outcomes)
    }

    @Test
    fun aRemovedPurchaseReadsAsPostedOne() {
        val clones = mapOf(
            10 to bought("67500.00", "135" to usd, "SAMPLE* PLAN"),
            11 to bought("12084.72", "9120" to Bank.amd, "SHOP .XX"),
            13 to bought("7579.00", "5720" to Bank.amd, "DEMO LLC"),
        )
        for ((number, expected) in clones) {
            val removed = line(number)
            val posted = removed.copy(
                id = "posted-$number",
                type = EventType.POSTED,
                removalReason = null,
                capturedAt = removed.postTime + 370,
            )
            val result = evaluated(posted)
            check("line $number", expected, result)
            noBalance(result)
        }
    }

    @Test
    fun eventsWithOneKeyAndTextAreEvaluatedEachByItself() {
        for (group in listOf(listOf(16, 18, 19), listOf(26, 29, 30))) {
            val events = group.map(::line)
            assertEquals(1, events.map { it.key to it.text }.distinct().size)
            assertEquals(3, events.map { it.postTime }.distinct().size)
            assertEquals(if (16 in group) 1 else 3, events.map { it.notificationWhen }.distinct().size)
            assertEquals(List(3) { Outcome.EXCLUDED }, events.map { evaluated(it).outcome })
        }
    }

    @Test
    fun twoEqualPurchasesAreTwoProposals() {
        val first = line(22)
        val second = first.copy(
            id = "another",
            key = "another key",
            capturedAt = first.capturedAt + 60_000,
            postTime = first.postTime + 60_000,
            notificationWhen = first.notificationWhen + 60_000,
        )
        val results = listOf(first, second).map { evaluated(it) }
        results.forEach { check("line 22", proposals.getValue(22), it) }
        assertNotEquals(results[0].proposal!!.id, results[1].proposal!!.id)
    }

    @Test
    fun theOrderOfRulesAndEventsNeverMatters() {
        val events = stored.map { it.event }
        val expected = events.map { evaluated(it) }
        assertEquals(expected, events.reversed().map { evaluated(it, profile.reversed()) }.reversed())
        // The rules are put in the order of their IDs, so give them other ones.
        val renumbered = profile.asReversed().mapIndexed { index, rule -> rule.copy(id = Bank.ruleId(index + 11)) }
        val other = events.map { evaluated(it, renumbered) }
        assertEquals(expected.map { it.outcome to it.proposal }, other.map { it.outcome to it.proposal })
    }

    /**
     * The comparison is given notifications, rules and a catalog, and no repository, so it has nothing to
     * write to.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theHistoryIsComparedWithADraft() = runTest {
        val history = MutableStateFlow(HistorySnapshot(stored.asReversed(), loading = false))

        fun compared(draft: Rule, saved: List<Rule>) = HistoryComparison(
            backgroundScope, history, StandardTestDispatcher(testScheduler), false, {},
        ).let { comparison ->
            val rules = RulesState.Ready(saved.map { StoredRule(it, 1) })
            comparison.show(ComparisonInput(RuleDraft.of(draft), rules, catalog, true, LookupState.NotConfigured))
            comparison.start()
            runCurrent()
            (comparison.state.value as ComparisonState.Done).result
        }

        // The draft loses the destination of line 1.
        val bankResult = compared(fromSavings, profile)
        assertEquals(9, bankResult.compared)
        assertEquals(mapOf(Outcome.COMPLETE to 3, Outcome.SKIPPED to 6), bankResult.before)
        assertEquals(mapOf(Outcome.COMPLETE to 2, Outcome.REVIEW to 1, Outcome.SKIPPED to 6), bankResult.after)
        assertEquals(mapOf(Change.CHANGED to listOf(line(1).id)), bankResult.differences.ids())

        // The draft adds the exclusion of the promotions.
        val walletResult = compared(promotions, profile - promotions)
        assertEquals(24, walletResult.compared)
        assertEquals(
            mapOf(Outcome.COMPLETE to 2, Outcome.EXCLUDED to 3, Outcome.UNMATCHED to 3, Outcome.SKIPPED to 16),
            walletResult.before,
        )
        assertEquals(
            mapOf(Outcome.COMPLETE to 2, Outcome.EXCLUDED to 6, Outcome.SKIPPED to 16),
            walletResult.after,
        )
        assertEquals(
            setOf(16, 18, 19).map { line(it).id }.toSet(),
            walletResult.differences.ids().getValue(Change.EXCLUDED).toSet(),
        )
        assertEquals(setOf(Change.EXCLUDED), walletResult.differences.keys)
    }

    private fun <K> Map<K, List<Difference>>.ids() =
        mapValues { (_, list) -> list.map { it.eventId } }
}
