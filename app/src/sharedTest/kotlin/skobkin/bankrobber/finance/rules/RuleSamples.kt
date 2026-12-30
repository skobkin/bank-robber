package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType

val kzt = CurrencyId("20000000-0000-0000-0000-000000000001")
val usd = CurrencyId("20000000-0000-0000-0000-000000000002")
val rub = CurrencyId("20000000-0000-0000-0000-000000000003")
val gold = AccountId("30000000-0000-0000-0000-000000000001")
val savings = AccountId("30000000-0000-0000-0000-000000000002")
val black = AccountId("30000000-0000-0000-0000-000000000003")

private val body = setOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)

private fun template(text: String) = Option(Pattern(template = text))

/** The first example of the plan. */
val purchase = Rule(
    id = RuleId("60000000-0000-0000-0000-000000000001"),
    name = "Kaspi purchase",
    institutionId = InstitutionId("10000000-0000-0000-0000-000000000001"),
    packageName = "example.wallet.kz",
    purpose = Purpose.OPERATION,
    all = listOf(
        Condition(setOf(SourceField.TITLE), ConditionTest.EQUALS, listOf("Kaspi Gold")),
        Condition(body, ConditionTest.CONTAINS, listOf("Покупка:")),
    ),
    reads = listOf(
        Read(
            body,
            listOf(
                template("Покупка: {original} ({booked})").copy(onlyBookedIn = kzt, settlement = Settlement.PENDING),
                template("Покупка: {booked}").copy(onlyBookedIn = kzt),
                template("Покупка: {original}"),
            ),
        ),
        Read(body, listOf(template("Покупка: {any}\n{merchant}"))),
    ),
    ignoredLines = listOf("Доступно:"),
    values = Values(type = TransactionType.EXPENSE, account = gold),
    currencyTokens = mapOf("₸" to kzt, "$" to usd),
)

/** The second one. */
val transfer = Rule(
    id = RuleId("60000000-0000-0000-0000-000000000002"),
    name = "Transfer between my accounts",
    institutionId = InstitutionId("10000000-0000-0000-0000-000000000002"),
    packageName = "example.bank.ru",
    purpose = Purpose.OPERATION,
    all = listOf(Condition(body, ConditionTest.STARTS_WITH, listOf("Перевод между счетами"))),
    reads = listOf(Read(body, listOf(template("Перевод между счетами на {toAccount} {received}")))),
    values = Values(type = TransactionType.TRANSFER),
    sameAmountOnBothSides = true,
    defaults = listOf(Default(SideRole.PRIMARY, savings, onlyIfDestination = black)),
    currencyTokens = mapOf("₽" to rub),
)
