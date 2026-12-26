package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.StringRes
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.TransactionId

/**
 * A relation as said from one of its two entries, the shown one. [fromShown] tells whether that one is
 * the adjustment, which a relation points from.
 */
enum class RelationChoice(
    val kind: RelationKind,
    val fromShown: Boolean,
    /** As offered. */
    @StringRes val label: Int,
    /** As a part of a sentence. */
    @StringRes val statement: Int,
    /** As a line about the other entry. */
    @StringRes val line: Int,
) {
    FEE_FOR(
        RelationKind.FEE, true,
        R.string.relation_choice_fee_for, R.string.relation_statement_fee_for, R.string.transaction_relation_fee_of,
    ),
    HAS_FEE(
        RelationKind.FEE, false,
        R.string.relation_choice_has_fee, R.string.relation_statement_has_fee, R.string.transaction_relation_has_fee,
    ),
    REFUND_OF(
        RelationKind.REFUND, true,
        R.string.relation_choice_refund_of,
        R.string.relation_statement_refund_of,
        R.string.transaction_relation_refund_of,
    ),
    HAS_REFUND(
        RelationKind.REFUND, false,
        R.string.relation_choice_has_refund,
        R.string.relation_statement_has_refund,
        R.string.transaction_relation_has_refund,
    ),
    REVERSAL_OF(
        RelationKind.REVERSAL, true,
        R.string.relation_choice_reversal_of,
        R.string.relation_statement_reversal_of,
        R.string.transaction_relation_reversal_of,
    ),
    HAS_REVERSAL(
        RelationKind.REVERSAL, false,
        R.string.relation_choice_has_reversal,
        R.string.relation_statement_has_reversal,
        R.string.transaction_relation_has_reversal,
    ),
    RELATED_TO(
        RelationKind.RELATED, true,
        R.string.relation_choice_related, R.string.relation_statement_related, R.string.transaction_relation_related,
    );

    fun relation(shown: TransactionId, other: TransactionId): Relation =
        if (fromShown) Relation.of(shown, other, kind) else Relation.of(other, shown, kind)

    companion object {
        /** How [relation] is said from [shown], one of its two ends. */
        fun of(relation: Relation, shown: TransactionId): RelationChoice = entries.first {
            it.kind == relation.kind &&
                (it.kind == RelationKind.RELATED || it.fromShown == (relation.from == shown))
        }
    }
}
