package skobkin.bankrobber.finance.transactions

import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId

/** One of two competing values: mine or theirs in a [Rebase], the paying or the receiving side in a merge. */
enum class Pick { FIRST, SECOND }

/**
 * What two edits can disagree on. [OPERATION] is the type with both sides and all classifications,
 * and the original amount too if one of the edits moved an amount there.
 */
enum class RebaseField {
    OPERATION,
    OCCURRENCE,
    SETTLEMENT,
    PRIMARY_ACCOUNT,
    PRIMARY_CARD,
    PRIMARY_AMOUNT,
    DESTINATION_ACCOUNT,
    DESTINATION_CARD,
    DESTINATION_AMOUNT,
    ORIGINAL,
    MERCHANT,
    DESCRIPTION,
    NOTES,
    PAYEE,
    CATEGORY,
    BUDGET_TAG,
}

/** An edit moved onto a newer version. [conflicts] are the fields both changed in different ways. */
class Rebase(
    val conflicts: List<RebaseField>,
    private val mine: Transaction,
    private val merged: Transaction,
    private val withOriginal: Boolean,
) {
    /** Whether the choice of [RebaseField.OPERATION] decides the original amount too. */
    val operationIncludesOriginal: Boolean get() = withOriginal && RebaseField.OPERATION in conflicts

    /** Null until every conflict has a choice. */
    fun result(choices: Map<RebaseField, Pick>): Transaction? {
        if (!conflicts.all(choices::containsKey)) return null
        return conflicts.filter { choices[it] == Pick.FIRST }.fold(merged) { result, field ->
            field.take(result, mine, withOriginal)
        }
    }
}

/**
 * Moves the changes [mine] made to [base] onto [theirs], the newer stored version, field by field.
 * Review state, history and times of [theirs] stay, so the rules of saving apply to the result anew.
 * Texts of [mine] are normalized as saving does it, so that a stray space is no change.
 */
fun rebase(base: Transaction, mine: Transaction, theirs: Transaction): Rebase {
    @Suppress("NAME_SHADOWING")
    val mine = mine.withNormalTexts()
    var merged = theirs
    val conflicts = mutableListOf<RebaseField>()

    // Moving an amount to the original changes both, which then only make sense together.
    fun moved(version: Transaction) = version.original != base.original &&
        (version.primary.money != base.primary.money || version.destination.money != base.destination.money)
    // Where both agree on the original there is nothing to bundle.
    val withOriginal = mine.original != theirs.original && (moved(mine) || moved(theirs))

    fun merge(field: RebaseField) {
        when {
            field.same(base, mine) -> Unit
            field.same(base, theirs) -> merged = field.take(merged, mine)
            !field.same(mine, theirs) -> conflicts += field
        }
    }

    val (unit, independent) = RebaseField.entries.drop(1).partition { it.inOperation }
    independent.forEach(::merge)

    var whole = base.type != mine.type || base.type != theirs.type
    if (!whole) {
        unit.forEach(::merge)
        merged = merged.copy(labels = mergedLabels(base.labels, mine.labels, theirs.labels))
        whole = couldBreakRules(conflicts, merged, base, mine, theirs) ||
            withOriginal && conflicts.any { it in amounts }
    }
    if (whole) {
        conflicts.removeAll(unit.toSet())
        if (withOriginal) conflicts.remove(RebaseField.ORIGINAL)
        val operation = RebaseField.OPERATION
        fun same(a: Transaction, b: Transaction) = operation.same(a, b) && (!withOriginal || a.original == b.original)
        fun take(from: Transaction) = operation.take(merged, from, withOriginal)
        // Whatever was merged field by field gives way to one version of the whole operation.
        merged = take(theirs)
        when {
            same(base, mine) -> Unit
            same(base, theirs) -> merged = take(mine)
            !same(mine, theirs) -> conflicts += operation
        }
    }
    return Rebase(conflicts.sorted(), mine, merged, withOriginal)
}

private val amounts = setOf(RebaseField.PRIMARY_AMOUNT, RebaseField.DESTINATION_AMOUNT, RebaseField.ORIGINAL)

private val RebaseField.inOperation: Boolean
    get() = when (this) {
        RebaseField.OCCURRENCE, RebaseField.SETTLEMENT, RebaseField.ORIGINAL,
        RebaseField.MERCHANT, RebaseField.DESCRIPTION, RebaseField.NOTES,
        -> false
        else -> true
    }

private fun sameItem(a: LookupRef?, b: LookupRef?) = if (a == null || b == null) a == b else a.isSameItem(b)

private fun sameItems(a: List<LookupRef>, b: List<LookupRef>) = a.all { b.has(it) } && b.all { a.has(it) }

private fun List<LookupRef>.has(ref: LookupRef) = any { it.isSameItem(ref) }

private fun mergedLabels(base: List<LookupRef>, mine: List<LookupRef>, theirs: List<LookupRef>) =
    theirs.filterNot { base.has(it) && !mine.has(it) } + mine.filterNot { base.has(it) || theirs.has(it) }

private fun RebaseField.same(a: Transaction, b: Transaction): Boolean = when (this) {
    RebaseField.OPERATION -> a.type == b.type && a.primary == b.primary && a.destination == b.destination &&
        sameItem(a.payee, b.payee) && sameItem(a.category, b.category) && sameItem(a.budgetTag, b.budgetTag) &&
        sameItems(a.labels, b.labels)
    RebaseField.OCCURRENCE -> a.occurrence == b.occurrence
    RebaseField.SETTLEMENT -> a.settlement == b.settlement
    RebaseField.PRIMARY_ACCOUNT -> a.primary.accountId == b.primary.accountId
    RebaseField.PRIMARY_CARD -> a.primary.cardId == b.primary.cardId
    RebaseField.PRIMARY_AMOUNT -> a.primary.money == b.primary.money
    RebaseField.DESTINATION_ACCOUNT -> a.destination.accountId == b.destination.accountId
    RebaseField.DESTINATION_CARD -> a.destination.cardId == b.destination.cardId
    RebaseField.DESTINATION_AMOUNT -> a.destination.money == b.destination.money
    RebaseField.ORIGINAL -> a.original == b.original
    RebaseField.MERCHANT -> a.merchant == b.merchant
    RebaseField.DESCRIPTION -> a.description == b.description
    RebaseField.NOTES -> a.notes == b.notes
    RebaseField.PAYEE -> sameItem(a.payee, b.payee)
    RebaseField.CATEGORY -> sameItem(a.category, b.category)
    RebaseField.BUDGET_TAG -> sameItem(a.budgetTag, b.budgetTag)
}

/** [to] with this field of [from]. [withOriginal] makes the original amount part of the operation. */
private fun RebaseField.take(
    to: Transaction,
    from: Transaction,
    withOriginal: Boolean = false,
): Transaction = when (this) {
    RebaseField.OPERATION -> to.copy(
        type = from.type, primary = from.primary, destination = from.destination,
        payee = from.payee, category = from.category, budgetTag = from.budgetTag, labels = from.labels,
        original = if (withOriginal) from.original else to.original,
    )
    RebaseField.OCCURRENCE -> to.copy(occurrence = from.occurrence)
    RebaseField.SETTLEMENT -> to.copy(settlement = from.settlement)
    RebaseField.PRIMARY_ACCOUNT -> to.copy(primary = to.primary.copy(accountId = from.primary.accountId))
    RebaseField.PRIMARY_CARD -> to.copy(primary = to.primary.copy(cardId = from.primary.cardId))
    RebaseField.PRIMARY_AMOUNT -> to.copy(primary = to.primary.copy(money = from.primary.money))
    RebaseField.DESTINATION_ACCOUNT -> to.copy(destination = to.destination.copy(accountId = from.destination.accountId))
    RebaseField.DESTINATION_CARD -> to.copy(destination = to.destination.copy(cardId = from.destination.cardId))
    RebaseField.DESTINATION_AMOUNT -> to.copy(destination = to.destination.copy(money = from.destination.money))
    RebaseField.ORIGINAL -> to.copy(original = from.original)
    RebaseField.MERCHANT -> to.copy(merchant = from.merchant)
    RebaseField.DESCRIPTION -> to.copy(description = from.description)
    RebaseField.NOTES -> to.copy(notes = from.notes)
    RebaseField.PAYEE -> to.copy(payee = from.payee)
    RebaseField.CATEGORY -> to.copy(category = from.category)
    RebaseField.BUDGET_TAG -> to.copy(budgetTag = from.budgetTag)
}

/**
 * Whether some choice of [conflicts] would give a transaction that cannot be stored. Without the
 * catalog, the currency of an account is the one any of the versions uses it with. [merged] holds
 * the other value of each conflict.
 */
private fun couldBreakRules(
    conflicts: List<RebaseField>,
    merged: Transaction,
    base: Transaction,
    mine: Transaction,
    theirs: Transaction,
): Boolean {
    val currencies: Map<AccountId, CurrencyId?> = listOf(base, mine, theirs)
        .flatMap { listOf(it.primary, it.destination) }
        .mapNotNull { side -> side.accountId?.let { it to side.money.currencyId } }
        .toMap()

    fun <T> candidates(field: RebaseField, value: (Transaction) -> T): List<T> =
        if (field in conflicts) listOf(value(merged), value(mine)) else listOf(value(merged))

    val accounts = candidates(RebaseField.PRIMARY_ACCOUNT) { it.primary.accountId }
    val others = candidates(RebaseField.DESTINATION_ACCOUNT) { it.destination.accountId }
    fun misfit(accounts: List<AccountId?>, money: List<PartialMoney>) = accounts.filterNotNull().any { account ->
        money.any { it.currencyId != currencies[account] }
    }
    return misfit(accounts, candidates(RebaseField.PRIMARY_AMOUNT) { it.primary.money }) ||
        misfit(others, candidates(RebaseField.DESTINATION_AMOUNT) { it.destination.money }) ||
        accounts.any { it != null && it in others } ||
        merged.labels.size > TransactionLimits.LABELS
}
