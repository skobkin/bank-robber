package skobkin.bankrobber.finance.transactions

/** A transaction with its evidence and relations. */
data class Linked(
    val transaction: Transaction,
    val events: Set<String>,
    val relations: Set<Relation>,
    /** Stored relations that cannot be read: they are not among [relations]. */
    val unreadableRelations: Int = 0,
)

/** What the two sides of a transfer can disagree on. */
enum class MergeField { OCCURRENCE, SETTLEMENT, ORIGINAL, MERCHANT, DESCRIPTION }

sealed interface MergePlan {
    data class Blocked(val reasons: List<MergeBlock>) : MergePlan

    data class Preview(
        val paying: Linked,
        val receiving: Linked,
        val conflicts: List<MergeField>,
        /** Some classifications would be dropped, as a transfer has none. */
        val classifications: Boolean,
    ) : MergePlan
}

/** [Pick.FIRST] is the value of the paying side, [Pick.SECOND] that of the receiving one. */
data class MergeChoices(val picks: Map<MergeField, Pick>, val dropClassifications: Boolean)

/** The two as paying and receiving side, null unless one is an expense and the other an income. */
fun <T> payingAndReceiving(first: T, second: T, type: (T) -> TransactionType?): Pair<T, T>? =
    when (type(first) to type(second)) {
        TransactionType.EXPENSE to TransactionType.INCOME -> first to second
        TransactionType.INCOME to TransactionType.EXPENSE -> second to first
        else -> null
    }

/** [survivor] is the transaction the merge was started from; the direction comes from the types. */
fun planMerge(survivor: Linked, absorbed: Linked): MergePlan {
    val (first, second) = survivor.transaction to absorbed.transaction
    if (first.id == second.id) return MergePlan.Blocked(listOf(MergeBlock.SAME_TRANSACTION))
    val sides = payingAndReceiving(survivor, absorbed) { it.transaction.type }
    val opposite = sides != null
    // Without the two sides the merge is blocked below, and the order says nothing.
    val (paying, receiving) = sides ?: (survivor to absorbed)
    val (out, into) = paying.transaction to receiving.transaction
    val ids = setOf(first.id, second.id)
    val blocks = buildList {
        if (!opposite) add(MergeBlock.WRONG_TYPES)
        if (first.review == Review.IGNORED || second.review == Review.IGNORED) add(MergeBlock.IGNORED)
        if (opposite && out.primary.accountId != null && out.primary.accountId == into.primary.accountId) {
            add(MergeBlock.SAME_ACCOUNT)
        }
        if ((survivor.relations + absorbed.relations).any { setOf(it.from, it.to) == ids }) {
            add(MergeBlock.RELATED_TO_EACH_OTHER)
        } else if (reassigned(survivor, absorbed).groupBy { setOf(it.from, it.to) }.any { it.value.size > 1 }) {
            add(MergeBlock.CONTRADICTING_RELATIONS)
        }
        if (survivor.unreadableRelations + absorbed.unreadableRelations > 0) add(MergeBlock.UNREADABLE_RELATIONS)
        if ((joinedNotes(out.notes, into.notes)?.length ?: 0) > TransactionLimits.NOTES) {
            add(MergeBlock.NOTES_TOO_LONG)
        }
    }
    if (blocks.isNotEmpty()) return MergePlan.Blocked(blocks)

    fun differ(a: Any?, b: Any?) = a != null && b != null && a != b
    val conflicts = MergeField.entries.filter { field ->
        when (field) {
            MergeField.OCCURRENCE -> differ(out.occurrence, into.occurrence)
            MergeField.SETTLEMENT -> out.settlement != into.settlement
            MergeField.ORIGINAL -> differ(out.original.takeUnless { it.isEmpty }, into.original.takeUnless { it.isEmpty })
            MergeField.MERCHANT -> differ(out.merchant, into.merchant)
            MergeField.DESCRIPTION -> differ(out.description, into.description)
        }
    }
    return MergePlan.Preview(paying, receiving, conflicts, classifications = out.isClassified || into.isClassified)
}

/** The transfer made of the two, which keeps the ID of [survivor] and goes to review. */
fun merged(survivor: Linked, absorbed: Linked, choices: MergeChoices, now: Long): Linked {
    val plan = when (val plan = planMerge(survivor, absorbed)) {
        is MergePlan.Blocked -> refuse(TransactionViolation.MergeBlocked(plan.reasons))
        is MergePlan.Preview -> plan
    }
    if (plan.classifications && !choices.dropClassifications) refuse(TransactionViolation.MergeChoiceMissing)
    val (out, into) = plan.paying.transaction to plan.receiving.transaction
    val kept = survivor.transaction
    val gone = absorbed.transaction

    /** The chosen value of a conflict, else the one that is known. */
    fun <T> value(field: MergeField, of: (Transaction) -> T, known: (T) -> Boolean): T {
        val source = if (field in plan.conflicts) {
            when (choices.picks[field] ?: refuse(TransactionViolation.MergeChoiceMissing)) {
                Pick.FIRST -> out
                Pick.SECOND -> into
            }
        } else if (known(of(out))) {
            out
        } else {
            into
        }
        return of(source)
    }

    val result = Transaction(
        id = kept.id,
        type = TransactionType.TRANSFER,
        occurrence = value(MergeField.OCCURRENCE, { it.occurrence }, { it != null }),
        createdAt = kept.createdAt,
        editedAt = now,
        review = Review.NEEDS_REVIEW,
        settlement = value(MergeField.SETTLEMENT, { it.settlement }, { true }),
        primary = out.primary,
        destination = into.primary,
        original = value(MergeField.ORIGINAL, { it.original }, { !it.isEmpty }),
        merchant = value(MergeField.MERCHANT, { it.merchant }, { it != null }),
        description = value(MergeField.DESCRIPTION, { it.description }, { it != null }),
        notes = joinedNotes(out.notes, into.notes),
        mergedFrom = kept.mergedFrom + gone.mergedFrom + gone.id - kept.id,
    )
    return Linked(checked(result), survivor.events + absorbed.events, reassigned(survivor, absorbed))
}

/** The relations of both with [absorbed] replaced by [survivor], equal ones collapsed. */
private fun reassigned(survivor: Linked, absorbed: Linked): Set<Relation> {
    val (kept, gone) = survivor.transaction.id to absorbed.transaction.id
    return (survivor.relations + absorbed.relations)
        .filterNot { setOf(it.from, it.to) == setOf(kept, gone) }
        .map { Relation.of(if (it.from == gone) kept else it.from, if (it.to == gone) kept else it.to, it.kind) }
        .toSet()
}

private fun joinedNotes(paying: String?, receiving: String?): String? = when {
    paying == null -> receiving
    receiving == null || receiving == paying -> paying
    else -> "$paying\n\n$receiving"
}
