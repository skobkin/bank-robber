package skobkin.bankrobber.finance.transactions

/** What a change of type drops, to be shown before it happens. */
enum class Cleared { DESTINATION, PRIMARY, CATEGORY, PAYEE, BUDGET_TAG, LABELS }

sealed interface TypeChange {
    /** [moved] if the filled side is the other one now. */
    data class Applied(val result: Transaction, val cleared: Set<Cleared>, val moved: Boolean = false) : TypeChange

    /** A transfer needs to know whether the filled side of a transaction without a type paid or received. */
    data object NeedsSide : TypeChange
}

/** [filledSide] is only looked at when a transaction without a type becomes a transfer. */
fun changeType(transaction: Transaction, to: TransactionType, filledSide: SideRole? = null): TypeChange {
    val from = transaction.type
    if (to == from) return TypeChange.Applied(transaction, emptySet())
    val (primary, destination) = transaction.primary to transaction.destination
    val cleared = mutableSetOf<Cleared>()
    var moved = false
    var result = transaction.copy(type = to)

    if (to == TransactionType.TRANSFER) {
        val received = when (from) {
            TransactionType.INCOME -> true
            null -> {
                if (!primary.isEmpty && filledSide == null) return TypeChange.NeedsSide
                filledSide == SideRole.DESTINATION
            }
            else -> false
        }
        if (received) {
            moved = true
            result = result.copy(primary = Side.EMPTY, destination = primary)
        }
        if (transaction.category != null) cleared += Cleared.CATEGORY
        if (transaction.payee != null) cleared += Cleared.PAYEE
        if (transaction.budgetTag != null) cleared += Cleared.BUDGET_TAG
        if (transaction.labels.isNotEmpty()) cleared += Cleared.LABELS
        result = result.copy(category = null, payee = null, budgetTag = null, labels = emptyList())
    } else {
        if (from == TransactionType.TRANSFER) {
            if (to == TransactionType.INCOME) {
                if (!primary.isEmpty) cleared += Cleared.PRIMARY
                moved = true
                result = result.copy(primary = destination, destination = Side.EMPTY)
            } else {
                if (!destination.isEmpty) cleared += Cleared.DESTINATION
                result = result.copy(destination = Side.EMPTY)
            }
        }
        val direction = transaction.category?.direction
        if (direction != null && direction.name != to.name) {
            cleared += Cleared.CATEGORY
            result = result.copy(category = null)
        }
    }
    return TypeChange.Applied(result, cleared, moved)
}
