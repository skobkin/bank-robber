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

/** The active accounts and the chosen one, those of [suggested] first. Nothing is chosen by that. */
internal fun accountChoices(catalog: FinanceCatalog, current: AccountId?, suggested: InstitutionId?): List<Account> =
    catalog.accounts.values
        .filter { it.id == current || !catalog.isArchived(it) }
        .sortedWith(
            compareBy<Account>(
                { it.institutionId != suggested },
                { catalog.institutions[it.institutionId]?.name?.lowercase() },
                { it.name.lowercase() },
                { it.id.value },
            ),
        )

/** The active cards and the chosen one, those linked to [account] first. */
internal fun cardChoices(catalog: FinanceCatalog, account: AccountId?, current: CardId?): List<Card> =
    catalog.cards.values
        .filter { it.id == current || !catalog.isArchived(it) }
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
