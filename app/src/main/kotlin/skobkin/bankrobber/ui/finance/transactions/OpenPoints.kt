package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.finance.rules.reasonText

/** The name of the field that holds [value], as the editor has it. */
@StringRes
internal fun pointName(value: Value, type: TransactionType?): Int {
    val transfer = type == TransactionType.TRANSFER
    return when (value) {
        Value.TYPE -> R.string.transaction_field_type
        Value.SETTLEMENT -> R.string.transaction_field_settlement
        Value.BOOKED -> if (transfer) R.string.transaction_edit_amount_from else R.string.transaction_edit_amount
        Value.RECEIVED -> R.string.transaction_edit_amount_to
        Value.ORIGINAL -> R.string.transaction_field_original
        Value.ACCOUNT -> when (type) {
            TransactionType.EXPENSE -> R.string.transaction_field_account_expense
            TransactionType.INCOME -> R.string.transaction_field_account_income
            TransactionType.TRANSFER -> R.string.transaction_field_source_account
            null -> R.string.transaction_field_account
        }
        Value.CARD -> if (transfer) R.string.transaction_field_source_card else R.string.transaction_field_card
        Value.TO_ACCOUNT -> R.string.transaction_field_destination_account
        Value.TO_CARD -> R.string.transaction_field_destination_card
        Value.MERCHANT -> R.string.transaction_field_merchant
        Value.DESCRIPTION -> R.string.transaction_field_description
        Value.PAYEE -> R.string.transaction_field_payee
        Value.CATEGORY -> R.string.transaction_field_category
        Value.BUDGET_TAG -> R.string.transaction_field_budget_tag
        Value.LABELS -> R.string.transaction_field_labels
    }
}

/** The value, as the field is called that has it now, and why it is open. */
@Composable
internal fun Editing.pointText(point: PointToCheck): String {
    val value = point.value?.let { stringResource(pointName(placed(it), form.values.type)) }
    val reason = stringResource(pointReason(point.reason))
    return if (value == null) reason else stringResource(R.string.rules_line, value, reason)
}

/** The reasons of the rule screens, worded anew where they advise on the rule or point at its text. */
@StringRes
internal fun pointReason(reason: Reason): Int = when (reason) {
    Reason.CONFLICT -> R.string.transaction_point_conflict
    Reason.SEVERAL_OPERATIONS -> R.string.transaction_point_several_operations
    Reason.ADDITIONAL_AMOUNT -> R.string.transaction_point_additional_amount
    Reason.MONEY_FROM_SEVERAL_RULES -> R.string.transaction_point_money_from_several_rules
    Reason.TWO_INSTITUTIONS -> R.string.transaction_point_two_institutions
    Reason.EXCLUDED_BY_OTHER_INSTITUTION -> R.string.transaction_point_excluded_by_other_institution
    Reason.PARTIAL_NUMBER, Reason.MALFORMED_NUMBER -> R.string.transaction_point_unclear_number
    Reason.INVALID_NUMBER -> R.string.transaction_point_invalid_number
    Reason.TWO_CURRENCIES -> R.string.transaction_point_two_currencies
    Reason.SIGN -> R.string.transaction_point_sign
    Reason.UNKNOWN_CURRENCY -> R.string.transaction_point_unknown_currency
    Reason.NO_CURRENCY -> R.string.transaction_point_no_currency
    Reason.AMBIGUOUS_NAME_END -> R.string.transaction_point_name_end
    Reason.UNKNOWN_NAME -> R.string.transaction_point_unknown_name
    Reason.AMBIGUOUS_NAME -> R.string.transaction_point_ambiguous_name
    Reason.ARCHIVED_NAME -> R.string.transaction_point_archived_name
    Reason.BROKEN_REFERENCE -> R.string.transaction_point_broken_reference
    Reason.NOT_ONE_ACCOUNT_FOR_CARD -> R.string.transaction_point_not_one_account_for_card
    Reason.CONFLICTING_DEFAULTS -> R.string.transaction_point_conflicting_defaults
    Reason.DEFAULT_IN_OTHER_CURRENCY -> R.string.transaction_point_default_in_other_currency
    Reason.ACCOUNT_IN_OTHER_CURRENCY -> R.string.transaction_point_account_in_other_currency
    Reason.SAME_ACCOUNT -> R.string.transaction_point_same_account
    Reason.CARD_NOT_LINKED -> R.string.transaction_point_card_not_linked
    Reason.NOT_A_TRANSFER -> R.string.transaction_point_not_a_transfer
    Reason.CLASSIFIED_TRANSFER -> R.string.transaction_point_classified_transfer
    Reason.UNVERIFIABLE_CLASSIFICATION -> R.string.transaction_point_unverifiable_classification
    Reason.ARCHIVED_CLASSIFICATION -> R.string.transaction_point_archived_classification
    Reason.MISSING_CLASSIFICATION -> R.string.transaction_point_missing_classification
    Reason.TEXT_TOO_LONG -> R.string.transaction_point_text_too_long
    Reason.TRUNCATED_NUMBER, Reason.AMBIGUOUS_NUMBER, Reason.CATEGORY_DIRECTION, Reason.ISSUE -> reasonText(reason)
}

/** What the rules left open, each with a box to tick once it was checked. */
@Composable
internal fun OpenPoints(model: TransactionEditorViewModel, editing: Editing, enabled: Boolean) {
    val points = editing.listedPoints()
    if (points.isEmpty()) return
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.transaction_points_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
            )
            Text(stringResource(R.string.transaction_points_body), style = MaterialTheme.typography.bodySmall)
            for (point in points) {
                HorizontalDivider()
                val ticked = point in editing.ticked
                val row = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(ticked, enabled = enabled, role = Role.Checkbox) { model.tick(point, it) }
                Row(row, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Checkbox(checked = ticked, onCheckedChange = null, enabled = enabled)
                    Text(editing.pointText(point))
                }
            }
        }
    }
}
