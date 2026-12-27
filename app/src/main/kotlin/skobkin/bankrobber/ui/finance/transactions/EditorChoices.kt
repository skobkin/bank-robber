package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.StringRes
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs

/** The active accounts and those in [kept], those of [suggested] first. Nothing is chosen by that. */
internal fun accountChoices(
    catalog: FinanceCatalog,
    kept: Set<AccountId>,
    suggested: InstitutionId?,
): List<Account> =
    catalog.accounts.values
        .filter { it.id in kept || !catalog.isArchived(it) }
        .sortedWith(
            compareBy<Account>(
                { it.institutionId != suggested },
                { catalog.institutions[it.institutionId]?.name?.lowercase() },
                { it.name.lowercase() },
                { it.id.value },
            ),
        )

/** The active cards and those in [kept], those linked to [account] first. */
internal fun cardChoices(catalog: FinanceCatalog, account: AccountId?, kept: Set<CardId>): List<Card> =
    catalog.cards.values
        .filter { it.id in kept || !catalog.isArchived(it) }
        .sortedWith(compareBy<Card>({ account !in it.accountIds }, { it.name.lowercase() }, { it.id.value }))

internal data class SaveOption(@StringRes val label: Int, val saveAs: SaveAs)

internal fun saveOptions(review: Review?, factsChanged: Boolean): List<SaveOption> {
    val draft = SaveOption(R.string.transaction_save_draft, SaveAs.DRAFT)
    val forReview = SaveOption(R.string.transaction_save_for_review, SaveAs.NEEDS_REVIEW)
    val approve = SaveOption(R.string.transaction_approve, SaveAs.APPROVED)
    val keep = SaveOption(R.string.transaction_save, SaveAs.KEEP)
    return when (review) {
        null, Review.DRAFT -> listOf(draft, forReview, approve)
        Review.NEEDS_REVIEW -> listOf(keep, approve)
        Review.APPROVED -> if (factsChanged) {
            listOf(SaveOption(R.string.transaction_save_approved_again, SaveAs.APPROVED), forReview)
        } else {
            listOf(keep)
        }
        Review.IGNORED -> listOf(keep)
    }
}

/** The line below a readable amount. */
internal data class AmountLine(@StringRes val text: Int, val read: String?)

/**
 * [typed] is the field, [read] the amount as understood, [code] that of the chosen currency. Null if the
 * line would only repeat the field and its suffix.
 */
internal fun amountLine(typed: String, read: String, code: String?, currencyChosen: Boolean): AmountLine? = when {
    !currencyChosen && typed == read -> AmountLine(R.string.transaction_amount_no_currency_yet, null)
    !currencyChosen -> AmountLine(R.string.transaction_amount_read_no_currency, read)
    code != null && typed == read -> null
    else -> AmountLine(R.string.transaction_amount_read, listOfNotNull(read, code).joinToString(" "))
}
