package skobkin.bankrobber.finance

/** Everything known about institutions, accounts, cards and currencies. Immutable. */
data class FinanceCatalog(
    val institutions: Map<InstitutionId, Institution> = emptyMap(),
    val accounts: Map<AccountId, Account> = emptyMap(),
    val cards: Map<CardId, Card> = emptyMap(),
    val currencies: Map<CurrencyId, Currency> = emptyMap(),
) {
    /** Archived itself or through its institution. */
    fun isArchived(account: Account): Boolean =
        account.archived || institutions[account.institutionId]?.archived == true

    fun isArchived(card: Card): Boolean = card.archived || institutions[card.institutionId]?.archived == true
}
