package skobkin.bankrobber.finance

import org.junit.Assert.assertThrows

internal val bank = InstitutionId.random()
internal val wallet = InstitutionId.random()
internal val euro = CurrencyId.random()
internal val dollar = CurrencyId.random()

internal fun template(code: String) = checkNotNull(IsoCurrencies.find(code))

/** Two institutions and two currencies, no accounts or cards. */
internal fun baseCatalog() = FinanceCatalog()
    .addInstitution(bank, "Example Bank", null)
    .addInstitution(wallet, "Example Wallet", null)
    .useTemplate(template("EUR"), euro)
    .useTemplate(template("USD"), dollar)

internal fun FinanceCatalog.withAccount(
    id: AccountId,
    institution: InstitutionId = bank,
    currency: CurrencyId = euro,
    name: String = "Main",
) = addAccount(id, institution, AccountDetails(name, currency))

internal fun FinanceCatalog.withCard(
    id: CardId,
    accounts: Set<AccountId> = emptySet(),
    institution: InstitutionId = bank,
    name: String = "Card",
) = addCard(id, institution, CardDetails(name, accountIds = accounts))

internal fun violation(block: () -> Unit): Violation = assertThrows(RuleViolation::class.java) { block() }.violation
