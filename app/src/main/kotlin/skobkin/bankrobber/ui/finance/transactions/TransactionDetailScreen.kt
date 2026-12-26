package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.institutions.LeaveEffect
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName
import skobkin.bankrobber.ui.history.displayTitle
import skobkin.bankrobber.ui.history.preview
import skobkin.bankrobber.ui.selectedMark

@Composable
fun TransactionDetailScreen(
    model: TransactionDetailViewModel,
    onBack: () -> Unit,
    onOpenEvent: (String) -> Unit,
    onEdit: () -> Unit,
    onAttach: () -> Unit,
    onOpenRelated: (String) -> Unit,
    onRelate: (RelationChoice) -> Unit,
    onAddOtherSide: () -> Unit,
    onCombine: () -> Unit,
) {
    LeaveEffect(model) { onBack() }
    LifecycleResumeEffect(Unit) {
        model.refresh()
        onPauseOrDispose {}
    }
    Screen(title = stringResource(R.string.transaction_title), onBack = onBack) { padding ->
        FinanceContent(model, padding) { ready ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (val detail = model.detail) {
                    TransactionDetail.Loading -> {
                        val loading = stringResource(R.string.transactions_loading)
                        CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
                    }
                    TransactionDetail.Failed -> {
                        Text(stringResource(R.string.transactions_failed_load))
                        TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                    }
                    // The dialog below says it.
                    TransactionDetail.Gone -> Unit
                    TransactionDetail.Unreadable -> Text(stringResource(R.string.transactions_unreadable_body))
                    is TransactionDetail.Found ->
                        FoundTransaction(
                            model = model,
                            detail = detail,
                            ready = ready,
                            onOpenEvent = onOpenEvent,
                            onEdit = onEdit,
                            onAttach = onAttach,
                            onOpenRelated = onOpenRelated,
                            onRelate = onRelate,
                            onAddOtherSide = onAddOtherSide,
                            onCombine = onCombine,
                        )
                }
            }
        }
    }
    if (model.detail == TransactionDetail.Gone && model.outcome == null) {
        AlertDialog(
            onDismissRequest = model::close,
            text = { Text(stringResource(R.string.transaction_gone)) },
            confirmButton = { TextButton(onClick = model::close) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun FoundTransaction(
    model: TransactionDetailViewModel,
    detail: TransactionDetail.Found,
    ready: FinanceState.Ready,
    onOpenEvent: (String) -> Unit,
    onEdit: () -> Unit,
    onAttach: () -> Unit,
    onOpenRelated: (String) -> Unit,
    onRelate: (RelationChoice) -> Unit,
    onAddOtherSide: () -> Unit,
    onCombine: () -> Unit,
) {
    val catalog = ready.catalog
    val transaction = detail.stored.transaction
    val revision = detail.stored.revision
    val canChange = model.canChange(ready)
    val gaps = gaps(transaction, catalog, ready.readOnly)
    val transfer = transaction.type == TransactionType.TRANSFER
    // The revision that was on screen when deleting was asked for.
    var confirmDelete by rememberSaveable { mutableStateOf<Long?>(null) }
    // The notification whose unlinking was asked for.
    var confirmUnlink by rememberSaveable { mutableStateOf<String?>(null) }

    if (transaction.review == Review.IGNORED) IgnoredMark()
    Text(stringResource(typeText(transaction.type)), style = MaterialTheme.typography.titleMedium)
    Text(amountsText(transaction, catalog), style = MaterialTheme.typography.headlineSmall)
    if (!gaps.isEmpty) {
        Column {
            SectionTitle(stringResource(R.string.transaction_needed_title))
            val names = (gaps.missing + gaps.other).map { stringResource(issueText(it, transfer)) }.distinct()
            val unchecked = if (gaps.unchecked) stringResource(R.string.transaction_unchecked) else null
            for (name in names + listOfNotNull(unchecked)) {
                Text("\u2022 $name", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val review = transaction.review
        if (review == Review.DRAFT || review == Review.NEEDS_REVIEW) {
            Button(
                onClick = dropUnlessStarted { model.approve(revision) },
                enabled = canChange && gaps.isEmpty,
            ) { Text(stringResource(R.string.transaction_approve)) }
        }
        val toReview = when (review) {
            Review.DRAFT -> R.string.transaction_send_to_review
            Review.APPROVED -> R.string.transaction_return_to_review
            Review.IGNORED -> R.string.transaction_restore
            Review.NEEDS_REVIEW -> null
        }
        if (toReview != null) {
            OutlinedButton(onClick = dropUnlessStarted { model.review(revision) }, enabled = canChange) {
                Text(stringResource(toReview))
            }
        }
        if (review != Review.IGNORED) {
            OutlinedButton(onClick = dropUnlessStarted { model.ignore(revision) }, enabled = canChange) {
                Text(stringResource(R.string.transaction_ignore))
            }
        }
        OutlinedButton(onClick = dropUnlessStarted(block = onEdit), enabled = canChange) {
            Text(stringResource(R.string.transaction_edit))
        }
        ChangeToTransfer(transaction, canChange, onAddOtherSide, onCombine)
        TextButton(onClick = dropUnlessStarted { confirmDelete = revision }, enabled = canChange) {
            Text(stringResource(R.string.transaction_delete))
        }
    }
    HorizontalDivider()
    MainFields(transaction, catalog)

    HorizontalDivider()
    SectionTitle(stringResource(R.string.transaction_evidence_title))
    if (detail.evidence.isEmpty()) Text(stringResource(R.string.transaction_evidence_none))
    for (evidence in detail.evidence) {
        Column {
            EvidenceCard(evidence, onOpenEvent)
            TextButton(onClick = dropUnlessStarted { confirmUnlink = evidence.eventId }, enabled = canChange) {
                Text(stringResource(R.string.transaction_unlink))
            }
        }
    }
    OutlinedButton(onClick = dropUnlessStarted(block = onAttach), enabled = canChange) {
        Text(stringResource(R.string.transaction_attach))
    }

    HorizontalDivider()
    RelatedOperations(
        detail.relations,
        transaction.id,
        catalog,
        canChange,
        onOpen = onOpenRelated,
        onAdd = onRelate,
        onRemove = model::unrelate,
    )

    HorizontalDivider()
    if (!transfer) Classifications(transaction)
    Column {
        Label(stringResource(R.string.transaction_field_settlement))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (settlement in Settlement.entries) {
                val selected = settlement == transaction.settlement
                FilterChip(
                    selected = selected,
                    leadingIcon = selectedMark(selected),
                    enabled = canChange,
                    onClick = dropUnlessStarted { if (!selected) model.settle(revision, settlement) },
                    label = { Text(stringResource(settlementText(settlement))) },
                )
            }
        }
    }
    Field(R.string.transaction_field_created, formatTime(transaction.createdAt))
    Field(R.string.transaction_field_changed, formatTime(transaction.editedAt))
    val merged = transaction.mergedFrom.size
    if (merged > 0) Text(pluralStringResource(R.plurals.transaction_merged_from, merged, merged))

    // Gone from the list means unlinked by somebody else: there is nothing left to ask about.
    detail.evidence.firstOrNull { it.eventId == confirmUnlink }?.let { evidence ->
        ConfirmDialog(
            title = stringResource(R.string.transaction_unlink_notification_title),
            text = stringResource(unlinkBody(evidence.lookup)),
            confirm = stringResource(R.string.transaction_unlink),
            enabled = canChange,
            onConfirm = {
                confirmUnlink = null
                model.unlink(evidence.eventId)
            },
            onDismiss = { confirmUnlink = null },
        )
    }
    confirmDelete?.let { shown ->
        ConfirmDialog(
            title = stringResource(R.string.transaction_delete_title),
            text = stringResource(R.string.transaction_delete_body),
            confirm = stringResource(R.string.transaction_delete),
            enabled = canChange,
            onConfirm = {
                confirmDelete = null
                model.delete(shown)
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

/** What the header does not say. Time and accounts are needed, so they are listed when not set too. */
@Composable
private fun MainFields(transaction: Transaction, catalog: FinanceCatalog) {
    val type = transaction.type
    val transfer = type == TransactionType.TRANSFER
    Field(R.string.transaction_field_review, stringResource(reviewText(transaction.review)))
    Field(R.string.transaction_field_time, transaction.occurrence?.let { occurrenceText(it, currentLocale()) })
    SideFields(
        transaction.primary,
        catalog,
        account = when (type) {
            TransactionType.EXPENSE -> R.string.transaction_field_account_expense
            TransactionType.INCOME -> R.string.transaction_field_account_income
            TransactionType.TRANSFER -> R.string.transaction_field_source_account
            null -> R.string.transaction_field_account
        },
        card = if (transfer) R.string.transaction_field_source_card else R.string.transaction_field_card,
    )
    if (transfer) {
        SideFields(
            transaction.destination,
            catalog,
            account = R.string.transaction_field_destination_account,
            card = R.string.transaction_field_destination_card,
        )
    }
    OptionalField(R.string.transaction_field_original, moneyText(transaction.original, catalog))
    OptionalField(R.string.transaction_field_merchant, transaction.merchant)
    OptionalField(R.string.transaction_field_description, transaction.description)
    OptionalField(R.string.transaction_field_notes, transaction.notes)
}

@Composable
private fun Classifications(transaction: Transaction) {
    OptionalField(R.string.transaction_field_payee, transaction.payee?.let { referenceText(it) })
    OptionalField(R.string.transaction_field_category, transaction.category?.let { referenceText(it) })
    OptionalField(R.string.transaction_field_budget_tag, transaction.budgetTag?.let { referenceText(it) })
    val labels = transaction.labels.map { referenceText(it) }
    OptionalField(R.string.transaction_field_labels, labels.takeIf { it.isNotEmpty() }?.joinToString("\n"))
}

@Composable
private fun SideFields(side: Side, catalog: FinanceCatalog, account: Int, card: Int) {
    Field(account, side.accountId?.let { accountText(it, catalog) })
    OptionalField(
        card,
        side.cardId?.let { id ->
            cardText(id, catalog)
        },
    )
}

@Composable
private fun OptionalField(label: Int, value: String?) {
    if (value != null) Field(label, value)
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

/** A labelled value, read as one by screen readers. */
@Composable
private fun Field(label: Int, value: String?) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Label(stringResource(label))
        if (value != null) {
            Text(value)
        } else {
            Text(
                stringResource(R.string.transaction_not_set),
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Says that the notification stays only where that is known. */
private fun unlinkBody(lookup: EventLookup): Int = when (lookup) {
    is EventLookup.Found, EventLookup.Unreadable -> R.string.transaction_unlink_body
    EventLookup.Missing -> R.string.transaction_unlink_deleted_body
    EventLookup.Unavailable -> R.string.transaction_unlink_unknown_body
}

@Composable
private fun EvidenceCard(evidence: Evidence, onOpenEvent: (String) -> Unit) {
    val lookup = evidence.lookup
    if (lookup !is EventLookup.Found) {
        Text(
            stringResource(
                when (lookup) {
                    EventLookup.Missing -> R.string.transaction_evidence_deleted
                    EventLookup.Unreadable -> R.string.transaction_evidence_unreadable
                    else -> R.string.transaction_evidence_unavailable
                },
            ),
        )
        return
    }
    val event = lookup.event.event
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = dropUnlessStarted { onOpenEvent(evidence.eventId) })
                .heightIn(min = 48.dp)
                .padding(12.dp),
        ) {
            Text(event.appName(), style = MaterialTheme.typography.labelLarge)
            Text(formatTime(event.capturedAt), style = MaterialTheme.typography.labelSmall)
            event.text.displayTitle()?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
            // The main text and the lines of an inbox style; the event screen has every field.
            for (body in evidenceTexts(event.text)) Text(body)
        }
    }
}

private fun evidenceTexts(text: NotificationText): List<String> {
    val main = text.bigText?.takeIf { it.isNotBlank() } ?: text.text?.takeIf { it.isNotBlank() }
    val lines = text.textLines.orEmpty().filterNotNull().filter { it.isNotBlank() }.joinToString("\n")
    return listOfNotNull(main, lines.ifEmpty { null }).ifEmpty { listOfNotNull(text.preview()) }
}
