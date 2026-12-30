package skobkin.bankrobber.processing

import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import kotlin.math.abs

/** How far apart two alerts about one transfer may be. */
internal const val COUNTERPART_WINDOW = 10 * 60_000L

/** More rows than this in the window are a question without a longer search. */
internal const val COUNTERPART_ROWS = 50

/**
 * Whether [other] may already be the transfer that [proposal] would make: within the window, at least one
 * account that both know on the same side, none that differs, and the same amount and currency on one side.
 */
internal fun isCounterpart(proposal: Transaction, other: Transaction): Boolean {
    val at = proposal.occurrence?.at ?: return false
    val then = other.occurrence?.at ?: return false
    if (proposal.type != TransactionType.TRANSFER || abs(at - then) > COUNTERPART_WINDOW) return false
    if (other.type != null && other.type != TransactionType.TRANSFER) return false
    val sides = listOf(proposal.primary to other.primary, proposal.destination to other.destination)
    return sides.all { (a, b) -> a.accountId == null || b.accountId == null || a.accountId == b.accountId } &&
        sides.any { (a, b) -> a.accountId != null && a.accountId == b.accountId } &&
        sides.any { (a, b) -> a.money.amount != null && a.money.currencyId != null && a.money == b.money }
}
