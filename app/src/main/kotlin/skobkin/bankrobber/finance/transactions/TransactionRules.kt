package skobkin.bankrobber.finance.transactions

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.showsNothing

@Serializable
enum class SideRole { PRIMARY, DESTINATION }

/** One of the three places of an amount. */
enum class AmountSlot { PRIMARY, DESTINATION, ORIGINAL }

enum class TransactionText { MERCHANT, DESCRIPTION, NOTES }

/** What keeps two transactions from being merged. */
enum class MergeBlock {
    SAME_TRANSACTION,

    /** Not one expense and one income. */
    WRONG_TYPES,
    IGNORED,
    SAME_ACCOUNT,
    RELATED_TO_EACH_OTHER,
    CONTRADICTING_RELATIONS,

    /** A merge writes the relations anew, and would lose one that cannot be read. */
    UNREADABLE_RELATIONS,
    NOTES_TOO_LONG,
}

/** Why a transaction, or a change to one, was refused. */
sealed interface TransactionViolation {
    data class AmountNotPositive(val slot: AmountSlot) : TransactionViolation
    data class AccountWithoutCurrency(val role: SideRole) : TransactionViolation
    data object SameAccount : TransactionViolation
    data object DestinationWithoutTransfer : TransactionViolation
    data object ClassificationOnTransfer : TransactionViolation
    data class TooLong(val text: TransactionText, val limit: Int) : TransactionViolation
    data class TooManyLabels(val limit: Int) : TransactionViolation

    /** A lookup reference of the wrong kind, without identity, too long or repeated. */
    data object InvalidReference : TransactionViolation
    data object MergedFromItself : TransactionViolation

    /** An offset beyond any zone, or a zone name too long to be one. */
    data object InvalidOccurrence : TransactionViolation
    data class AccountCurrencyMismatch(val role: SideRole) : TransactionViolation
    data class CurrencyMissing(val slot: AmountSlot) : TransactionViolation
    data class NotApprovable(val issues: List<Issue>) : TransactionViolation

    /** Financial facts of an approved transaction changed: approve again or send to review. */
    data object ApprovalNeedsChoice : TransactionViolation
    data object NotToDraft : TransactionViolation
    data object IgnoredOnlyToReview : TransactionViolation
    data class MergeBlocked(val reasons: List<MergeBlock>) : TransactionViolation
    data object MergeChoiceMissing : TransactionViolation
}

/** The message never names [violation], like that of the catalog rules. */
class TransactionRefused(val violation: TransactionViolation) :
    IllegalArgumentException("A transaction rule was violated")

internal fun refuse(violation: TransactionViolation): Nothing = throw TransactionRefused(violation)

/**
 * [transaction] with its texts normalized, after checking what holds for drafts too. The catalog is
 * not consulted: see [issues] and [checkSelections].
 */
fun checked(transaction: Transaction): Transaction {
    val (primary, destination) = transaction.primary to transaction.destination
    for ((slot, money) in listOf(
        AmountSlot.PRIMARY to primary.money,
        AmountSlot.DESTINATION to destination.money,
        AmountSlot.ORIGINAL to transaction.original,
    )) {
        if (money.amount != null && money.amount.signum() <= 0) refuse(TransactionViolation.AmountNotPositive(slot))
    }
    for ((role, side) in listOf(SideRole.PRIMARY to primary, SideRole.DESTINATION to destination)) {
        if (side.accountId != null && side.money.currencyId == null) {
            refuse(TransactionViolation.AccountWithoutCurrency(role))
        }
    }
    if (primary.accountId != null && primary.accountId == destination.accountId) {
        refuse(TransactionViolation.SameAccount)
    }
    if (transaction.type != TransactionType.TRANSFER && !destination.isEmpty) {
        refuse(TransactionViolation.DestinationWithoutTransfer)
    }
    if (transaction.type == TransactionType.TRANSFER && transaction.isClassified) {
        refuse(TransactionViolation.ClassificationOnTransfer)
    }
    checkReferences(transaction)
    checkOccurrence(transaction.occurrence)
    if (transaction.id in transaction.mergedFrom) refuse(TransactionViolation.MergedFromItself)

    fun limited(text: String?, field: TransactionText, limit: Int) {
        if (text != null && text.length > limit) refuse(TransactionViolation.TooLong(field, limit))
    }
    val result = transaction.withNormalTexts()
    limited(result.merchant, TransactionText.MERCHANT, TransactionLimits.MERCHANT)
    limited(result.description, TransactionText.DESCRIPTION, TransactionLimits.DESCRIPTION)
    limited(result.notes, TransactionText.NOTES, TransactionLimits.NOTES)
    return result
}

/** Blank texts are none; merchant and description are trimmed, notes stay as typed. */
internal fun Transaction.withNormalTexts(): Transaction {
    fun line(text: String?) = text?.trim()?.takeUnless(::showsNothing)
    return copy(
        merchant = line(merchant),
        description = line(description),
        notes = notes?.takeUnless(::showsNothing),
    )
}

private fun checkOccurrence(occurrence: Occurrence?) {
    if (occurrence == null) return
    if (occurrence.offsetSeconds !in -MAX_OFFSET..MAX_OFFSET ||
        (occurrence.zone?.length ?: 0) > TransactionLimits.ZONE
    ) {
        refuse(TransactionViolation.InvalidOccurrence)
    }
}

/** [checked] with what only the catalog can tell. Missing accounts and cards are for [checkSelections]. */
fun checked(transaction: Transaction, catalog: FinanceCatalog): Transaction {
    val result = checked(transaction)
    val sides = listOf(
        Triple(SideRole.PRIMARY, AmountSlot.PRIMARY, result.primary),
        Triple(SideRole.DESTINATION, AmountSlot.DESTINATION, result.destination),
    )
    val currencies = sides.map { (_, slot, side) -> slot to side.money.currencyId } +
        (AmountSlot.ORIGINAL to result.original.currencyId)
    for ((slot, currencyId) in currencies) {
        if (currencyId != null && currencyId !in catalog.currencies) refuse(TransactionViolation.CurrencyMissing(slot))
    }
    for ((role, _, side) in sides) {
        val account = side.accountId?.let(catalog.accounts::get)
        if (account != null && account.currencyId != side.money.currencyId) {
            refuse(TransactionViolation.AccountCurrencyMismatch(role))
        }
    }
    return result
}

internal val Transaction.isClassified: Boolean
    get() = payee != null || category != null || budgetTag != null || labels.isNotEmpty()

private fun checkReferences(transaction: Transaction) {
    if (transaction.labels.size > TransactionLimits.LABELS) {
        refuse(TransactionViolation.TooManyLabels(TransactionLimits.LABELS))
    }
    val placed = listOf(
        transaction.payee to LookupKind.PAYEE,
        transaction.category to LookupKind.CATEGORY,
        transaction.budgetTag to LookupKind.BUDGET_TAG,
    ) + transaction.labels.map { it to LookupKind.LABEL }
    for ((ref, kind) in placed) {
        if (ref != null && !ref.isValidAs(kind)) refuse(TransactionViolation.InvalidReference)
    }
    val labels = transaction.labels
    if (labels.indices.any { i -> (0 until i).any { labels[i].isSameItem(labels[it]) } }) {
        refuse(TransactionViolation.InvalidReference)
    }
}

/** Of the [kind], with an identity and no text that is too long. */
internal fun LookupRef.isValidAs(kind: LookupKind): Boolean = this.kind == kind && source.isNotEmpty() &&
    externalId.isNotEmpty() &&
    listOfNotNull(source, owner, externalId, name).all { it.length <= TransactionLimits.REFERENCE }

/** A gap or contradiction that stands in the way of approval. */
sealed interface Issue {
    data object MissingType : Issue
    data object MissingTime : Issue
    data class MissingAccount(val role: SideRole) : Issue
    data class MissingAmount(val role: SideRole) : Issue
    data class MissingCurrency(val role: SideRole) : Issue
    data object OriginalIncomplete : Issue
    data object UnequalAmounts : Issue
    data object CategoryDirectionMismatch : Issue
    data class UnknownAccount(val role: SideRole) : Issue
    data class UnknownCard(val role: SideRole) : Issue
    data class UnknownCurrency(val slot: AmountSlot) : Issue

    /** The side is in another currency than its account. */
    data class CurrencyMismatch(val role: SideRole) : Issue
}

/** Everything that keeps [transaction] from being approved. Archived catalog entries are fine. */
fun issues(transaction: Transaction, catalog: FinanceCatalog): List<Issue> = buildList {
    val type = transaction.type
    if (type == null) add(Issue.MissingType)
    if (transaction.occurrence == null) add(Issue.MissingTime)

    fun side(role: SideRole, side: Side) {
        val currencyId = side.money.currencyId
        if (side.accountId == null) add(Issue.MissingAccount(role))
        if (side.money.amount == null) add(Issue.MissingAmount(role))
        if (currencyId == null) add(Issue.MissingCurrency(role))
        val account = side.accountId?.let(catalog.accounts::get)
        if (side.accountId != null && account == null) add(Issue.UnknownAccount(role))
        if (side.cardId != null && side.cardId !in catalog.cards) add(Issue.UnknownCard(role))
        if (currencyId != null && currencyId !in catalog.currencies) {
            add(Issue.UnknownCurrency(if (role == SideRole.PRIMARY) AmountSlot.PRIMARY else AmountSlot.DESTINATION))
        } else if (currencyId != null && account != null && account.currencyId != currencyId) {
            add(Issue.CurrencyMismatch(role))
        }
    }
    side(SideRole.PRIMARY, transaction.primary)
    if (type == TransactionType.TRANSFER) side(SideRole.DESTINATION, transaction.destination)

    val original = transaction.original
    if (!original.isEmpty && (original.amount == null || original.currencyId == null)) add(Issue.OriginalIncomplete)
    if (original.currencyId != null && original.currencyId !in catalog.currencies) {
        add(Issue.UnknownCurrency(AmountSlot.ORIGINAL))
    }
    if (type == TransactionType.TRANSFER) {
        val (paid, received) = transaction.primary.money to transaction.destination.money
        if (paid.currencyId != null && paid.currencyId == received.currencyId &&
            paid.amount != null && received.amount != null && paid.amount != received.amount
        ) {
            add(Issue.UnequalAmounts)
        }
    }
    val direction = transaction.category?.direction
    if (direction != null && type != null && direction.name != type.name) add(Issue.CategoryDirectionMismatch)
}

/** The accounts, cards and pairs a stored transaction has already, on whichever side. */
data class Associations(
    val accounts: Set<AccountId>,
    val cards: Set<CardId>,
    val pairs: Set<Pair<AccountId, CardId>>,
) {
    companion object {
        /** A merge passes both source records, an edit the stored one, a new transaction none. */
        fun of(vararg transactions: Transaction): Associations {
            val sides = transactions.flatMap { listOf(it.primary, it.destination) }
            return Associations(
                accounts = sides.mapNotNull { it.accountId }.toSet(),
                cards = sides.mapNotNull { it.cardId }.toSet(),
                pairs = sides.mapNotNull { side ->
                    val (account, card) = side.accountId to side.cardId
                    if (account != null && card != null) account to card else null
                }.toSet(),
            )
        }
    }
}

/** Why something that was newly selected cannot be saved. */
sealed interface SelectionProblem {
    val role: SideRole

    data class AccountMissing(override val role: SideRole) : SelectionProblem
    data class AccountArchived(override val role: SideRole) : SelectionProblem
    data class CardMissing(override val role: SideRole) : SelectionProblem
    data class CardArchived(override val role: SideRole) : SelectionProblem
    data class CardNotLinked(override val role: SideRole, val accountId: AccountId, val cardId: CardId) :
        SelectionProblem
}

/** Checks only what is not in [known]: what a transaction has already stays, whatever became of it. */
fun checkSelections(transaction: Transaction, known: Associations, catalog: FinanceCatalog): List<SelectionProblem> =
    buildList {
        for ((role, side) in listOf(
            SideRole.PRIMARY to transaction.primary,
            SideRole.DESTINATION to transaction.destination,
        )) {
            val accountId = side.accountId
            val cardId = side.cardId
            if (accountId != null && accountId !in known.accounts) {
                val account = catalog.accounts[accountId]
                if (account == null) {
                    add(SelectionProblem.AccountMissing(role))
                } else if (catalog.isArchived(account)) {
                    add(SelectionProblem.AccountArchived(role))
                }
            }
            val card = cardId?.let(catalog.cards::get)
            if (cardId != null && cardId !in known.cards) {
                if (card == null) {
                    add(SelectionProblem.CardMissing(role))
                } else if (catalog.isArchived(card)) {
                    add(SelectionProblem.CardArchived(role))
                }
            }
            if (accountId != null && card != null && accountId !in card.accountIds &&
                (accountId to card.id) !in known.pairs
            ) {
                add(SelectionProblem.CardNotLinked(role, accountId, card.id))
            }
        }
    }

/** How the user saves: [KEEP] is a plain save that leaves the review state as it is. */
enum class SaveAs { KEEP, DRAFT, NEEDS_REVIEW, APPROVED, IGNORED }

/** Whether [a] and [b] agree on everything an approval vouches for. */
fun sameFinancialFacts(a: Transaction, b: Transaction): Boolean = a.type == b.type &&
    a.occurrence == b.occurrence &&
    a.primary == b.primary &&
    a.destination == b.destination &&
    a.original == b.original

/** The review state of [next] when saved over [stored], which is null for a new transaction. */
fun reviewAfter(stored: Transaction?, next: Transaction, saveAs: SaveAs, catalog: FinanceCatalog): Review {
    val old = stored?.review
    if (old == Review.IGNORED && (saveAs == SaveAs.APPROVED || saveAs == SaveAs.DRAFT)) {
        refuse(if (saveAs == SaveAs.DRAFT) TransactionViolation.NotToDraft else TransactionViolation.IgnoredOnlyToReview)
    }
    return when (saveAs) {
        SaveAs.KEEP -> {
            if (old == Review.APPROVED) {
                if (!sameFinancialFacts(stored, next)) refuse(TransactionViolation.ApprovalNeedsChoice)
                val gaps = issues(next, catalog) - issues(stored, catalog).toSet()
                if (gaps.isNotEmpty()) refuse(TransactionViolation.NotApprovable(gaps))
            }
            old ?: Review.DRAFT
        }
        SaveAs.DRAFT -> if (old == Review.APPROVED) refuse(TransactionViolation.NotToDraft) else Review.DRAFT
        SaveAs.NEEDS_REVIEW -> Review.NEEDS_REVIEW
        SaveAs.APPROVED -> {
            val gaps = issues(next, catalog)
            if (gaps.isNotEmpty()) refuse(TransactionViolation.NotApprovable(gaps))
            Review.APPROVED
        }
        SaveAs.IGNORED -> Review.IGNORED
    }
}
