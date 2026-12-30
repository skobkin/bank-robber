package skobkin.bankrobber.finance.rules

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.CategoryDirection
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal
import java.util.Locale
import java.util.UUID
import kotlin.random.Random

private fun uuid(name: String) = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

private fun JsonElement?.string(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

private val json = Json.parseToJsonElement(
    requireNotNull(FixtureCasesTest::class.java.getResource("/phase-3-fixtures.json")).readText(),
).jsonObject

private val catalogJson = json.getValue("catalog").jsonObject
private val cases = json.getValue("cases").jsonArray.map { it.jsonObject }

private fun currency(code: String) = CurrencyId(uuid("currency $code"))
private fun institution(name: String) = InstitutionId(uuid("institution $name"))
private fun account(name: String) = AccountId(uuid("account $name"))
private fun card(name: String) = CardId(uuid("card $name"))

private fun JsonElement.strings() = jsonArray.map { it.jsonPrimitive.content }

private val catalog: FinanceCatalog = run {
    val institutions = catalogJson.getValue("institutions").jsonArray.map { it.jsonObject }
    FinanceCatalog(
        institutions = institutions.map {
            val name = it.getValue("id").string()!!
            Institution(institution(name), name, packages = setOf(it.getValue("package").string()!!))
        }.associateBy { it.id },
        accounts = institutions.flatMap { of ->
            of.getValue("accounts").jsonArray.map { entry ->
                val (id, name, code) = entry.strings()
                Account(account(id), institution(of.getValue("id").string()!!), name, currency(code))
            }
        }.associateBy { it.id },
        cards = institutions.flatMap { of ->
            of["cards"]?.jsonArray.orEmpty().map { it.jsonObject }.map { entry ->
                Card(
                    card(entry.getValue("id").string()!!),
                    institution(of.getValue("id").string()!!),
                    entry.getValue("name").string()!!,
                    entry["aliases"]?.strings().orEmpty(),
                    entry["lastFour"].string(),
                    entry.getValue("accounts").strings().map(::account).toSet(),
                )
            }
        }.associateBy { it.id },
        currencies = catalogJson.getValue("currencies").strings()
            .map { Currency(currency(it), it, it, precision = 2) }
            .associateBy { it.id },
    )
}

private val lookupJson = catalogJson.getValue("lookup").jsonObject
private val reward = LookupItem(
    LookupKind.valueOf(lookupJson.getValue("kind").string()!!),
    lookupJson.getValue("owner").string(),
    lookupJson.getValue("externalId").string()!!,
    lookupJson.getValue("name").string()!!,
    direction = CategoryDirection.valueOf(lookupJson.getValue("direction").string()!!),
)
private val snapshot = LookupSnapshot(lookupJson.getValue("source").string()!!, listOf(reward))

// The rules of spec section 6, as a user would set them up.

private val body = setOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)

private var ruleNumber = 0

private fun rule(
    name: String,
    institution: String,
    conditions: List<Condition>,
    reads: List<Read> = emptyList(),
    values: Values = Values(),
    purpose: Purpose = Purpose.OPERATION,
    defaults: List<Default> = emptyList(),
    sameAmount: Boolean = false,
    tokens: Map<String, CurrencyId> = emptyMap(),
) = Rule(
    id = RuleId(uuid("rule $name ${ruleNumber++}")),
    name = name,
    institutionId = institution(institution),
    packageName = if (institution == "k") "example.wallet.kz" else "example.bank.ru",
    purpose = purpose,
    all = conditions,
    reads = reads,
    values = values,
    defaults = defaults,
    sameAmountOnBothSides = sameAmount,
    currencyTokens = tokens,
)

private fun contains(text: String) = Condition(body, ConditionTest.CONTAINS, listOf(text))
private fun startsWith(text: String) = Condition(body, ConditionTest.STARTS_WITH, listOf(text))
private fun option(template: String) = Option(Pattern(template = template))
private fun read(template: String) = Read(body, listOf(option(template)))

private fun exclusions(institution: String) = listOf("Скидка", "отклонен", "Подтвердите").map {
    rule("$institution excludes $it", institution, listOf(contains(it)), purpose = Purpose.EXCLUSION)
}

private val kazakh = mapOf("₸" to currency("KZT"), "$" to currency("USD"))
private val russian = mapOf("₽" to currency("RUB"))

private val kaspi = rule(
    "Kaspi purchase", "k",
    listOf(Condition(setOf(SourceField.TITLE), ConditionTest.EQUALS, listOf("Kaspi Gold")), contains("Покупка:")),
    listOf(
        Read(
            body,
            listOf(
                option("Покупка: {original} ({booked})")
                    .copy(onlyBookedIn = currency("KZT"), settlement = Settlement.PENDING),
                option("Покупка: {booked}").copy(onlyBookedIn = currency("KZT")),
                option("Покупка: {original}"),
            ),
        ),
        read("Покупка: {any}\n{merchant}"),
    ),
    Values(type = TransactionType.EXPENSE, account = account("gold")),
    tokens = kazakh,
).copy(ignoredLines = listOf("Доступно:"))

private val cashback = rule(
    "Reward", "t",
    listOf(Condition(setOf(SourceField.TITLE), ConditionTest.STARTS_WITH, listOf("Выписка от")), contains("начислили")),
    listOf(read("На счёт {account} начислили {booked}")),
    Values(type = TransactionType.INCOME, category = snapshot.ref(reward)),
    tokens = russian,
)

private val payment = rule(
    "Payment", "t",
    listOf(contains("Оплата")),
    listOf(read("Оплата {booked}"), read("Карта {card}.")),
    Values(type = TransactionType.EXPENSE),
    defaults = listOf(Default(SideRole.PRIMARY, account("black"))),
    tokens = russian,
)

private val commission = rule(
    "Commission", "t",
    listOf(contains("Комиссия")),
    listOf(read("Комиссия {booked}")),
    Values(type = TransactionType.EXPENSE, account = account("black")),
    tokens = russian,
)

private val toBlack = rule(
    "Transfer between my accounts", "t",
    listOf(startsWith("Перевод между счетами")),
    listOf(read("Перевод между счетами на {toAccount} {received}")),
    Values(type = TransactionType.TRANSFER),
    defaults = listOf(Default(SideRole.PRIMARY, account("savings"), onlyIfDestination = account("black"))),
    sameAmount = true,
    tokens = russian,
)

private val arrow = rule(
    "Exchange", "t",
    listOf(startsWith("Перевод"), contains("→")),
    listOf(read("Перевод {account} → {toAccount}: {booked} → {received}")),
    Values(type = TransactionType.TRANSFER),
    tokens = russian,
)

private val secondOpinion = rule(
    "Payment as income", "t",
    listOf(contains("Оплата")),
    listOf(read("Оплата {booked}")),
    Values(type = TransactionType.INCOME),
    tokens = russian,
)

private val rules = exclusions("k") + exclusions("t") + listOf(kaspi, cashback, payment, commission, toBlack, arrow)

/** Every rule of the fixtures, for tests of the editor. */
internal val fixtureRules get() = rules + secondOpinion

/** The open point that the reason of a REVIEW case names. */
private val expectedPoints: Map<String, List<(OpenPoint) -> Boolean>> = mapOf(
    "K05" to listOf({ it.issue == Issue.MissingAmount(SideRole.PRIMARY) }),
    "K06" to listOf({
        it.reason == Reason.UNKNOWN_CURRENCY && it.value == Value.ORIGINAL && it.raw == listOf("€")
    }),
    "K08" to listOf({ it.reason == Reason.CONFLICT && it.value == Value.BOOKED && it.candidates.size == 2 }),
    "K09" to listOf({ it.reason == Reason.AMBIGUOUS_NUMBER && it.value == Value.BOOKED && it.candidates.size == 2 }),
    "K10" to listOf({ it.reason == Reason.INVALID_NUMBER && it.value == Value.BOOKED }),
    "K11" to listOf({ it.reason == Reason.SEVERAL_OPERATIONS && it.value == Value.BOOKED }),
    "T05" to listOf({ it.reason == Reason.UNKNOWN_NAME && it.value == Value.CARD && it.raw == listOf("mystery") }),
    "T07" to listOf({ it.issue == Issue.MissingAccount(SideRole.PRIMARY) }),
    "T10" to listOf(
        { it.reason == Reason.NOT_ONE_ACCOUNT_FOR_CARD && it.candidates.size == 2 },
        { it.reason == Reason.NO_CURRENCY && it.value == Value.BOOKED },
    ),
    "T11" to listOf({ it.reason == Reason.AMBIGUOUS_NAME && it.value == Value.CARD && it.candidates.size == 2 }),
    "T14" to listOf({ it.reason == Reason.UNVERIFIABLE_CLASSIFICATION && it.value == Value.CATEGORY }),
    "N09" to listOf({ it.reason == Reason.CONFLICT && it.value == Value.TYPE && it.rules.size == 2 }),
)

/** The exclusion that the reason of an EXCLUDED case names. */
private val expectedExclusions = mapOf("N01" to "Скидка", "N02" to "отклонен", "N03" to "Подтвердите")

private val textKeys = listOf(
    "title", "titleBig", "text", "bigText", "subText", "textLines",
)

private fun event(case: JsonObject): CapturedEvent {
    val defaults = json.getValue("defaults").jsonObject
    val event = JsonObject(defaults + case.getValue("event").jsonObject)
    val text = event.getValue("text").jsonObject
    assertTrue("Unknown text field", textKeys.containsAll(text.keys))
    return CapturedEvent(
        id = uuid("event ${case.getValue("id").string()}"),
        type = EventType.valueOf(event.getValue("type").string()!!),
        capturedAt = event.getValue("capturedAt").jsonPrimitive.long,
        timezoneId = event.getValue("timezoneId").string()!!,
        utcOffsetSeconds = event.getValue("utcOffsetSeconds").jsonPrimitive.long.toInt(),
        packageName = event.getValue("packageName").string()!!,
        appLabel = event["appLabel"].string(),
        key = event["key"].string() ?: "key",
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = event.getValue("isGroupSummary").jsonPrimitive.boolean,
        channelId = null,
        flags = 0,
        category = null,
        postTime = event.getValue("postTime").jsonPrimitive.long,
        notificationWhen = event.getValue("postTime").jsonPrimitive.long,
        removalReason = null,
        template = null,
        text = NotificationText(
            title = text["title"].string(),
            titleBig = text["titleBig"].string(),
            text = text["text"].string(),
            bigText = text["bigText"].string(),
            subText = text["subText"].string(),
            textLines = (text["textLines"] as? JsonArray)?.map { it.string() },
        ),
        extras = emptyList(),
    )
}

/** A case of the fixtures as the screens get it. */
internal class Fixture(
    val event: CapturedEvent,
    val rules: List<Rule>,
    val catalog: FinanceCatalog,
    val lookups: LookupState,
)

internal fun fixture(id: String): Fixture {
    val case = cases.single { it.getValue("id").string() == id }
    val (used, lookups) = setup(case)
    return Fixture(event(case), used, catalog, lookups)
}

private fun setup(case: JsonObject): Pair<List<Rule>, LookupState> {
    var used = rules
    var lookups: LookupState = LookupState.Available(snapshot)
    when (val variant = case["variant"].string()) {
        null -> Unit
        "disableTransferDefault" -> used = used.map { if (it == toBlack) it.copy(defaults = emptyList()) else it }
        "lookupUnavailable" -> lookups = LookupState.Unavailable(null)
        "addConflictingIncomeRule" -> used = used + secondOpinion
        else -> throw AssertionError("Unknown variant $variant")
    }
    return used to lookups
}

private fun run(case: JsonObject, shuffle: Random? = null): Evaluation {
    var (used, lookups) = setup(case)
    if (shuffle != null) used = used.shuffled(shuffle)
    return evaluate(event(case), CompiledRules.of(used), catalog, catalogComplete = true, lookups = lookups)
}

private fun money(element: JsonElement): Pair<BigDecimal, CurrencyId>? {
    if (element is JsonNull) return null
    val (amount, code) = element.strings()
    return BigDecimal(amount) to currency(code)
}

private fun assertMoney(message: String, expected: JsonElement, actual: PartialMoney) {
    val wanted = money(expected)
    if (wanted == null) {
        assertNull(message, actual.amount)
    } else {
        assertTrue(message, actual.amount != null && actual.amount.compareTo(wanted.first) == 0)
        assertEquals(message, wanted.second, actual.currencyId)
    }
}

private fun check(case: JsonObject, result: Evaluation) {
    val id = case.getValue("id").string()!!
    val expected = case.getValue("expect").jsonObject
    val proposal = result.proposal
    fun transaction() = requireNotNull(proposal) { "$id has no proposal" }
    for ((key, value) in expected) {
        val message = "$id $key"
        when (key) {
            "outcome" -> assertEquals("$message ${result.openPoints} ${result.error}", value.string(), result.outcome.name)
            "type" -> assertEquals(message, value.string(), transaction().type?.name)
            "account" -> assertEquals(message, value.string()?.let(::account), transaction().primary.accountId)
            "toAccount" -> assertEquals(message, value.string()?.let(::account), transaction().destination.accountId)
            "card" -> assertEquals(message, value.string()?.let(::card), transaction().primary.cardId)
            "booked" -> assertMoney(message, value, transaction().primary.money)
            "received" -> assertMoney(message, value, transaction().destination.money)
            "original" -> assertMoney(message, value, transaction().original)
            "settlement" -> assertEquals(message, value.string(), transaction().settlement.name)
            "merchant" -> assertEquals(message, value.string(), transaction().merchant)
            "category" -> assertEquals(message, value.string(), transaction().category?.externalId)
            "accountOrigin" -> {
                assertEquals(message, "default", value.string())
                assertEquals(message, listOf(OriginKind.DEFAULT), result.origins[Value.ACCOUNT]?.map { it.kind })
            }
            // A proposal is one transaction on its own; it has nowhere to put a relation.
            "relation" -> assertEquals(message, JsonNull, value)
            "reason" -> when (result.outcome) {
                Outcome.REVIEW -> for (point in expectedPoints.getValue(id)) {
                    assertTrue("$message ${result.openPoints}", result.openPoints.any(point))
                }
                Outcome.EXCLUDED -> {
                    val names = result.excluding.map { rule -> rules.single { it.id == rule }.name }
                    val institution = if (event(case).packageName == "example.wallet.kz") "k" else "t"
                    assertEquals(message, listOf("$institution excludes ${expectedExclusions.getValue(id)}"), names)
                }
                else -> throw AssertionError("$message is not expected for ${result.outcome}")
            }
            else -> throw AssertionError("Unknown expectation $key")
        }
    }
    if (result.outcome != Outcome.COMPLETE && result.outcome != Outcome.REVIEW) assertNull(id, proposal)
    // Their reasons say that the booked amount is left open.
    if (id == "K08" || id == "K11") assertNull(id, transaction().primary.money.amount)
}

class FixtureCasesTest {
    private fun case(id: String) = cases.single { it.getValue("id").string() == id }

    private fun runAll(shuffle: Random? = null): List<Evaluation> = cases.map { case ->
        run(case, shuffle).also { check(case, it) }
    }

    private fun inLocale(tag: String, block: () -> Unit) {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag(tag))
        try {
            block()
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `every case of the fixtures evaluates as expected`() {
        assertEquals(cases.size, runAll().size)
        assertEquals(cases.size, cases.map { it.getValue("id").string() }.toSet().size)
        val review = cases.filter { it.getValue("expect").jsonObject["outcome"].string() == "REVIEW" }
        val withReason = review.filter { "reason" in it.getValue("expect").jsonObject }
        assertEquals(expectedPoints.keys, withReason.map { it.getValue("id").string() }.toSet())
    }

    @Test
    fun `two captures with one Android key or one text stay two events`() {
        for ((first, second) in listOf("K01" to "K12", "T02" to "T12")) {
            val compiled = CompiledRules.of(rules)
            val both = listOf(first, second).map { id ->
                evaluate(event(case(id)), compiled, catalog, true, LookupState.Available(snapshot))
                    .also { check(case(id), it) }
            }
            assertEquals(listOf(run(case(first)), run(case(second))), both)
            assertNotEquals(both[0].proposal!!.id, both[1].proposal!!.id)
        }
    }

    @Test
    fun `the locale of the phone changes nothing`() {
        val plain = runAll()
        for (tag in listOf("tr-TR", "ar-EG-u-nu-arab")) {
            inLocale(tag) { assertEquals(plain, runAll()) }
        }
    }

    @Test
    fun `the order of the rules changes nothing`() {
        val plain = runAll()
        repeat(10) { seed -> assertEquals(plain, runAll(Random(seed))) }
    }

    @Test
    fun `a saved comment is no input`() {
        // The evaluator takes a captured event, which has no comment. N07 stays unmatched, although its
        // comment as a text would give a complete proposal.
        val case = case("N07")
        val event = event(case)
        val comment = case.getValue("comment").string()!!
        val asText = event.copy(text = event.text.copy(text = comment))
        val lookups = LookupState.Available(snapshot)
        assertEquals(Outcome.UNMATCHED, run(case).outcome)
        assertEquals(Outcome.COMPLETE, evaluate(asText, CompiledRules.of(rules), catalog, true, lookups).outcome)
    }

    @Test
    fun `repeated fields of one notification give one proposal from one place`() {
        val result = run(case("K07"))
        val lines = result.origins.getValue(Value.BOOKED).flatMap { it.fragments }.map { it.field to it.line }
        assertEquals(listOf(SourceField.BIG_TEXT to null, SourceField.TEXT_LINES to 0), lines)
    }
}
