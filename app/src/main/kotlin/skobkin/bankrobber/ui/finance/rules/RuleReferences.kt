package skobkin.bankrobber.ui.finance.rules

import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.transactions.LookupRef

// What a rule names by ID, for saying what is broken and what a deletion would break.

internal fun Rule.accountRefs(): List<AccountId> = listOfNotNull(values.account, values.toAccount) +
    defaults.flatMap { listOfNotNull(it.accountId, it.onlyIfDestination) }

internal fun Rule.cardRefs(): List<CardId> = listOfNotNull(values.card, values.toCard)

internal fun Rule.currencyRefs(): List<CurrencyId> =
    reads.flatMap { read -> read.options.mapNotNull { it.onlyBookedIn } } +
        currencyTokens.values + listOfNotNull(assumedCurrency)

internal fun Rule.lookupRefs(): List<LookupRef> =
    listOfNotNull(values.payee, values.category, values.budgetTag) + values.labels
