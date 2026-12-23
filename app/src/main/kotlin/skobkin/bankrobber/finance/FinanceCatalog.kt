package skobkin.bankrobber.finance

/**
 * Everything known about institutions, accounts, cards and currencies. Immutable.
 *
 * A change returns a new catalog or throws [RuleViolation]. Adding an ID that is already there is a
 * mistake of the caller.
 */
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

    fun currencyByCode(code: String): Currency? {
        val normalized = normalizeCurrencyCode(code)
        return currencies.values.find { it.code == normalized }
    }

    fun accountsOf(institutionId: InstitutionId): List<Account> =
        accounts.values.filter { it.institutionId == institutionId }

    fun cardsOf(institutionId: InstitutionId): List<Card> = cards.values.filter { it.institutionId == institutionId }

    fun cardsLinkedTo(accountId: AccountId): List<Card> = cards.values.filter { accountId in it.accountIds }

    fun accountsIn(currencyId: CurrencyId): List<Account> = accounts.values.filter { it.currencyId == currencyId }

    fun addInstitution(id: InstitutionId, name: String, notes: String?): FinanceCatalog {
        require(id !in institutions) { "The institution exists already" }
        return put(Institution(id, checkedName(name), checkedNotes(notes)))
    }

    fun editInstitution(id: InstitutionId, name: String, notes: String?): FinanceCatalog =
        put(institution(id).copy(name = checkedName(name), notes = checkedNotes(notes)))

    fun setInstitutionArchived(id: InstitutionId, archived: Boolean): FinanceCatalog =
        put(institution(id).copy(archived = archived))

    fun deleteInstitution(id: InstitutionId): FinanceCatalog {
        institution(id)
        val accounts = accountsOf(id).map { it.id }
        val cards = cardsOf(id).map { it.id }
        if (accounts.isNotEmpty() || cards.isNotEmpty()) refuse(Violation.HasDependents(accounts, cards))
        return copy(institutions = institutions - id)
    }

    fun linkPackage(id: InstitutionId, packageName: String): FinanceCatalog {
        val institution = institution(id)
        if (packageName in institution.packages) return this
        val checked = checkedPackage(packageName)
        if (institution.packages.size >= Limits.PACKAGES) refuse(Violation.TooManyPackages(Limits.PACKAGES))
        return put(institution.copy(packages = institution.packages + checked))
    }

    fun unlinkPackage(id: InstitutionId, packageName: String): FinanceCatalog {
        val institution = institution(id)
        return put(institution.copy(packages = institution.packages - packageName))
    }

    fun addAccount(id: AccountId, institutionId: InstitutionId, details: AccountDetails): FinanceCatalog {
        require(id !in accounts) { "The account exists already" }
        requireActive(institutionId)
        return put(Account(id, institutionId, details.name, details.currencyId).with(details))
    }

    fun editAccount(id: AccountId, details: AccountDetails): FinanceCatalog = put(account(id).with(details))

    fun setAccountArchived(id: AccountId, archived: Boolean): FinanceCatalog {
        val account = account(id)
        if (account.archived == archived) return this
        requireActive(account.institutionId)
        return put(account.copy(archived = archived))
    }

    fun deleteAccount(id: AccountId): FinanceCatalog {
        account(id)
        val linked = cardsLinkedTo(id).map { it.id }
        if (linked.isNotEmpty()) refuse(Violation.HasCards(linked))
        return copy(accounts = accounts - id)
    }

    fun addCard(id: CardId, institutionId: InstitutionId, details: CardDetails): FinanceCatalog {
        require(id !in cards) { "The card exists already" }
        requireActive(institutionId)
        return put(Card(id, institutionId, details.name).with(details))
    }

    fun editCard(id: CardId, details: CardDetails): FinanceCatalog = put(card(id).with(details))

    fun setCardArchived(id: CardId, archived: Boolean): FinanceCatalog {
        val card = card(id)
        if (card.archived == archived) return this
        requireActive(card.institutionId)
        return put(card.copy(archived = archived))
    }

    fun deleteCard(id: CardId): FinanceCatalog {
        card(id)
        return copy(cards = cards - id)
    }

    fun addCustomCurrency(id: CurrencyId, details: CurrencyDetails): FinanceCatalog {
        require(id !in currencies) { "The currency exists already" }
        val code = checkedCode(details.code)
        requireFree(code)
        return put(currency(id, code, details))
    }

    fun editCurrency(id: CurrencyId, details: CurrencyDetails): FinanceCatalog {
        val old = currency(id)
        var code = old.code
        if (normalizeCurrencyCode(details.code) != code) {
            if (IsoCurrencies.find(code) != null) refuse(Violation.CodeFixed)
            code = checkedCode(details.code)
            requireFree(code)
        }
        return put(currency(id, code, details))
    }

    fun deleteCurrency(id: CurrencyId): FinanceCatalog {
        currency(id)
        val using = accountsIn(id).map { it.id }
        if (using.isNotEmpty()) refuse(Violation.CurrencyInUse(using))
        return copy(currencies = currencies - id)
    }

    /**
     * Stores a copy of [template], an entry of [IsoCurrencies], unless its code is stored already.
     * In that case [newId] stays unused, so take the ID from the result:
     * `useTemplate(template, newId).currencyByCode(template.code)`.
     */
    fun useTemplate(template: CurrencyTemplate, newId: CurrencyId): FinanceCatalog {
        require(IsoCurrencies.find(template.code) == template) { "Not an entry of the ISO list" }
        if (currencyByCode(template.code) != null) return this
        require(newId !in currencies) { "The currency exists already" }
        return put(Currency(newId, template.code, template.name, precision = template.precision))
    }

    private fun institution(id: InstitutionId) =
        institutions[id] ?: refuse(Violation.NotFound(EntityKind.INSTITUTION))

    private fun account(id: AccountId) =
        accounts[id] ?: refuse(Violation.NotFound(EntityKind.ACCOUNT))

    private fun card(id: CardId) =
        cards[id] ?: refuse(Violation.NotFound(EntityKind.CARD))

    private fun currency(id: CurrencyId) =
        currencies[id] ?: refuse(Violation.NotFound(EntityKind.CURRENCY))

    private fun put(institution: Institution) = copy(institutions = institutions + (institution.id to institution))

    private fun put(account: Account) = copy(accounts = accounts + (account.id to account))

    private fun put(card: Card) = copy(cards = cards + (card.id to card))

    private fun put(currency: Currency) = copy(currencies = currencies + (currency.id to currency))

    private fun requireActive(id: InstitutionId) {
        if (institution(id).archived) refuse(Violation.InstitutionArchived)
    }

    private fun requireFree(code: String) {
        currencyByCode(code)?.let { refuse(Violation.CodeTaken(it.id)) }
        IsoCurrencies.find(code)?.let { refuse(Violation.CodeReserved(it)) }
    }

    private fun currency(id: CurrencyId, code: String, details: CurrencyDetails) = Currency(
        id,
        code,
        checkedName(details.name),
        checkedSymbol(details.symbol),
        checkedPrecision(details.precision),
    )

    private fun Account.with(details: AccountDetails): Account {
        currency(details.currencyId)
        return copy(
            name = checkedName(details.name),
            currencyId = details.currencyId,
            aliases = checkedAliases(details.aliases),
            notes = checkedNotes(details.notes),
        )
    }

    /** Links the card has already stay allowed, so that archiving an account does not block editing. */
    private fun Card.with(details: CardDetails): Card {
        for (accountId in details.accountIds - accountIds) {
            val account = account(accountId)
            if (account.institutionId != institutionId) refuse(Violation.AccountElsewhere(accountId))
            if (isArchived(account)) refuse(Violation.AccountArchived(accountId))
        }
        return copy(
            name = checkedName(details.name),
            lastFour = checkedLastFour(details.lastFour),
            accountIds = details.accountIds.toSet(),
            aliases = checkedAliases(details.aliases),
            notes = checkedNotes(details.notes),
        )
    }
}
