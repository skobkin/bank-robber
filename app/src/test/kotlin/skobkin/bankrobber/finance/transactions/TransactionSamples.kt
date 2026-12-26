package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertThrows
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.template
import java.math.BigDecimal

internal val exampleBank = InstitutionId("10000000-0000-0000-0000-000000000001")
internal val amd = CurrencyId("20000000-0000-0000-0000-000000000001")
internal val kzt = CurrencyId("20000000-0000-0000-0000-000000000002")
internal val rub = CurrencyId("20000000-0000-0000-0000-000000000003")
internal val drams = AccountId("30000000-0000-0000-0000-000000000001")
internal val tenge = AccountId("30000000-0000-0000-0000-000000000002")
internal val rubles = AccountId("30000000-0000-0000-0000-000000000003")
internal val moreRubles = AccountId("30000000-0000-0000-0000-000000000004")
internal val card = CardId("40000000-0000-0000-0000-000000000001")

/** Example Bank with AMD, KZT and two RUB accounts, and a card linked to the first RUB one. */
internal fun catalog() = FinanceCatalog()
    .addInstitution(exampleBank, "Example Bank", null)
    .useTemplate(template("AMD"), amd)
    .useTemplate(template("KZT"), kzt)
    .useTemplate(template("RUB"), rub)
    .addAccount(drams, exampleBank, AccountDetails("Drams", amd))
    .addAccount(tenge, exampleBank, AccountDetails("Tenge", kzt))
    .addAccount(rubles, exampleBank, AccountDetails("Rubles", rub))
    .addAccount(moreRubles, exampleBank, AccountDetails("More rubles", rub))
    .addCard(card, exampleBank, CardDetails("Card", accountIds = setOf(rubles)))

internal fun money(amount: String?, currency: CurrencyId?) = PartialMoney(amount?.let(::BigDecimal), currency)

internal fun side(account: AccountId?, amount: String? = null, currency: CurrencyId? = null, card: CardId? = null) =
    Side(account, card, money(amount, currency))

internal val noon = Occurrence(1_780_000_000_000, 14_400, "Asia/Yerevan")

internal fun transaction(
    type: TransactionType? = TransactionType.EXPENSE,
    primary: Side = Side.EMPTY,
    destination: Side = Side.EMPTY,
    original: PartialMoney = PartialMoney.NONE,
    occurrence: Occurrence? = noon,
    review: Review = Review.DRAFT,
    id: TransactionId = TransactionId.random(),
) = Transaction(
    id = id,
    type = type,
    occurrence = occurrence,
    createdAt = 1_000,
    editedAt = 2_000,
    review = review,
    primary = primary,
    destination = destination,
    original = original,
)

internal fun ref(kind: LookupKind, externalId: String, name: String = "Name", direction: CategoryDirection? = null) =
    LookupRef("test-source-a", kind, "team-a", externalId, name, direction)

internal val groceries = ref(LookupKind.CATEGORY, "c01", "Groceries", CategoryDirection.EXPENSE)
internal val rewards = ref(LookupKind.CATEGORY, "c02", "Rewards", CategoryDirection.INCOME)
internal val market = ref(LookupKind.PAYEE, "p01", "Example Market")
internal val daily = ref(LookupKind.BUDGET_TAG, "b01", "Daily spending")
internal val travel = ref(LookupKind.LABEL, "l01", "Travel")
internal val foreign = ref(LookupKind.LABEL, "l02", "Foreign currency")

internal fun refusal(block: () -> Unit): TransactionViolation =
    assertThrows(TransactionRefused::class.java) { block() }.violation
