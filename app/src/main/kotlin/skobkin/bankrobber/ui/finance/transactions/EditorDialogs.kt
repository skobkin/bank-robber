package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.isInputValid
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.transactions.AccountChange
import skobkin.bankrobber.finance.transactions.AccountOption
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.Cleared
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.Rebase
import skobkin.bankrobber.finance.transactions.RebaseField
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.TypeChange
import skobkin.bankrobber.finance.transactions.changeType
import skobkin.bankrobber.finance.transactions.chooseAccount
import skobkin.bankrobber.finance.transactions.suggestedInstitution
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.currencies.CurrencyPickerDialog
import skobkin.bankrobber.ui.finance.currencies.SystemBarIcons
import skobkin.bankrobber.ui.finance.describeAccount
import skobkin.bankrobber.ui.finance.describeCard
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal val YEARS = 1900..2100
internal const val DAY_MILLIS = 86_400_000L

/** The dialog or picker the editor has open. It is kept in saved state, so it survives recreation. */
@Composable
internal fun EditorDialogs(model: TransactionEditorViewModel, ready: FinanceState.Ready, onNewCurrency: () -> Unit) {
    val editing = model.editing ?: return
    val values = editing.form.values
    val catalog = ready.catalog
    val preview = model.preview() ?: return
    val enabled = model.canChange(ready)

    fun side(role: SideRole): Side = if (role == SideRole.PRIMARY) preview.primary else preview.destination

    when (val ask = editing.ask) {
        null -> Unit
        is Ask.PickAccount -> {
            val packages = model.evidence.mapNotNull { (it.lookup as? EventLookup.Found)?.event?.event?.packageName }
            val suggested = suggestedInstitution(packages.toSet(), catalog)
            val current = side(ask.role).accountId
            val accounts = accountChoices(catalog, editing.known.accounts + setOfNotNull(current), suggested)
            ListDialog(R.string.transaction_pick_account_title, model::dismiss) {
                if (accounts.isEmpty()) {
                    val none = catalog.accounts.isEmpty()
                    Text(
                        stringResource(
                            if (none) R.string.transaction_no_accounts else R.string.transaction_accounts_archived,
                        ),
                    )
                }
                Option(stringResource(R.string.transaction_no_account_choice), current == null) {
                    model.pickAccount(ask.role, null)
                }
                for (account in accounts) {
                    Option(describeAccount(account, catalog), account.id == current) {
                        model.pickAccount(ask.role, account.id)
                    }
                }
            }
        }
        is Ask.PickCard -> {
            val current = side(ask.role).cardId
            ListDialog(R.string.transaction_pick_card_title, model::dismiss) {
                Option(stringResource(R.string.transaction_no_card_choice), current == null) {
                    model.pickCard(ask.role, null)
                }
                val kept = editing.known.cards + setOfNotNull(current)
                for (card in cardChoices(catalog, side(ask.role).accountId, kept)) {
                    Option(describeCard(card, catalog), card.id == current) { model.pickCard(ask.role, card.id) }
                }
            }
        }
        is Ask.AccountCurrency -> AccountCurrencyDialog(model, ask, side(ask.role), preview, catalog)
        is Ask.LinkCard -> {
            val card = side(ask.role).cardId?.let(catalog.cards::get)
            val account = side(ask.role).accountId?.let(catalog.accounts::get)
            if (card != null && account != null) {
                ConfirmDialog(
                    title = stringResource(R.string.transaction_link_card_title),
                    text = stringResource(
                        R.string.transaction_link_card_body,
                        describeCard(card, catalog),
                        describeAccount(account, catalog),
                    ),
                    confirm = stringResource(R.string.transaction_link_card),
                    onConfirm = model::linkCard,
                    onDismiss = model::dismiss,
                    enabled = enabled,
                )
            } else {
                CloseUnshown(model)
            }
        }
        is Ask.PickCurrency -> {
            val currency = when (ask.slot) {
                AmountSlot.PRIMARY -> values.primary.money.currencyId
                AmountSlot.DESTINATION -> values.destination.money.currencyId
                AmountSlot.ORIGINAL -> values.original.currencyId
            }
            CurrencyPickerDialog(
                catalog = catalog,
                selected = currency?.let(CurrencyChoice::Stored),
                onPick = model::pickCurrency,
                onNewCurrency = { if (model.leaveForNewCurrency()) onNewCurrency() },
                onDismiss = model::dismiss,
            )
        }
        is Ask.WhichSide -> AlertDialog(
            onDismissRequest = model::dismiss,
            title = { Text(stringResource(R.string.transaction_side_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.transaction_side_body))
                    Answer(stringResource(R.string.transaction_side_paid)) { model.answerSide(SideRole.PRIMARY) }
                    Answer(stringResource(R.string.transaction_side_received)) { model.answerSide(SideRole.DESTINATION) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
        )
        is Ask.Clear -> ClearDialog(model, ask, preview, catalog)
        is Ask.PickReference -> LookupPickerDialog(model, ask.kind, preview)
        Ask.PickDate -> DateDialog(model, values)
        is Ask.PickTime -> TimeDialog(model, values)
        Ask.Missing -> {
            val transfer = preview.type == TransactionType.TRANSFER
            val names = gapTexts(gaps(preview, catalog, ready.readOnly), transfer) +
                model.editing?.run { openPoints().map { pointText(it) } }.orEmpty()
            AlertDialog(
                onDismissRequest = model::dismiss,
                title = { Text(stringResource(R.string.transaction_needed_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for (name in names) Text("\u2022 $name")
                    }
                },
                confirmButton = {
                    TextButton(onClick = model::dismiss) { Text(stringResource(R.string.transaction_missing_close)) }
                },
            )
        }
        is Ask.Unstored -> {
            val points = model.editing?.run { listedPoints().map { pointText(it) } }.orEmpty()
            val confirm = when (ask.saveAs) {
                SaveAs.DRAFT -> R.string.transaction_save_draft
                SaveAs.KEEP -> R.string.transaction_save
                else -> R.string.transaction_save_for_review
            }
            AlertDialog(
                onDismissRequest = model::dismiss,
                title = { Text(stringResource(R.string.transaction_unstored_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(stringResource(R.string.transaction_unstored_body))
                        for (point in points) Text("\u2022 $point")
                    }
                },
                confirmButton = {
                    TextButton(onClick = model::saveWithoutPoints, enabled = enabled) { Text(stringResource(confirm)) }
                },
                dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is Ask.Taken -> {
            val question = model.taken
            // Its own for each question, so that nothing aimed at one reaches the next.
            if (question == null) {
                CloseUnshown(model)
            } else {
                key(question) { TakenDialog(model, question, catalog, enabled) }
            }
        }
        Ask.Stale -> AlertDialog(
            onDismissRequest = model::dismiss,
            title = { Text(stringResource(R.string.transaction_stale_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.transaction_stale_body))
                    Answer(stringResource(R.string.transaction_stale_keep), enabled, model::keepMine)
                    Answer(stringResource(R.string.transaction_stale_discard), enabled, model::discardMine)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
        )
        is Ask.Conflicts -> {
            val moved = model.rebaseOf()
            if (moved == null) CloseUnshown(model) else ConflictDialog(model, ask, moved, preview, catalog, enabled)
        }
        Ask.Gone -> AlertDialog(
            onDismissRequest = model::dismiss,
            text = {
                Text(
                    stringResource(R.string.transaction_gone_editing),
                    Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = model::saveAsNew, enabled = enabled) {
                    Text(stringResource(R.string.transaction_gone_new))
                }
            },
            dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The notification has a transaction already: nothing was saved. */
@Composable
private fun TakenDialog(
    model: TransactionEditorViewModel,
    taken: TakenEvent,
    catalog: FinanceCatalog,
    enabled: Boolean,
) {
    if (taken.opening != null) {
        ConfirmDialog(
            title = stringResource(R.string.finance_discard_title),
            text = stringResource(R.string.finance_discard_body),
            confirm = stringResource(R.string.finance_discard_confirm),
            onConfirm = model::discardAndOpen,
            onDismiss = model::dismiss,
        )
        return
    }
    val only = taken.entries.singleOrNull()
    AlertDialog(
        onDismissRequest = model::dismiss,
        title = {
            Text(pluralStringResource(R.plurals.transaction_taken_title, taken.entries.size))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // With one notification it is clear which is meant.
                if ((model.editing?.events?.size ?: 0) > 1) {
                    NotificationName(model.evidence.firstOrNull { it.eventId == taken.eventId }?.lookup)
                }
                if (taken.repeated) Text(stringResource(R.string.transaction_taken_repeated))
                Text(pluralStringResource(R.plurals.transaction_taken_body, taken.entries.size))
                for (entry in taken.entries) {
                    val name = when (entry) {
                        is TransactionEntry.Readable -> {
                            val transaction = entry.stored.transaction
                            listOf(
                                stringResource(typeText(transaction.type)),
                                amountsText(transaction, catalog),
                                stringResource(reviewText(transaction.review)),
                            ).joinToString(", ")
                        }
                        is TransactionEntry.Unreadable -> stringResource(
                            if (taken.loaded) {
                                R.string.transactions_unreadable_row
                            } else {
                                R.string.transaction_taken_not_loaded
                            },
                        )
                    }
                    // One with a damaged ID cannot be opened.
                    val open = if (isUuid(entry.id)) ({ model.openSaved(entry.id) }) else null
                    if (only == null && open != null) {
                        Answer(stringResource(R.string.transaction_taken_open_named, name), enabled, open)
                    } else {
                        Text(name)
                        if (open != null) Answer(stringResource(R.string.transaction_taken_open), enabled, open)
                    }
                }
                Answer(stringResource(R.string.transaction_taken_save), enabled, { model.saveAsAnother(taken) })
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A notification as the source text of the editor names it. */
@Composable
private fun NotificationName(lookup: EventLookup?) {
    if (lookup !is EventLookup.Found) {
        Text(stringResource(missingEvidenceText(lookup ?: EventLookup.Unavailable)))
        return
    }
    val event = lookup.event.event
    Column {
        Text(event.appName(), style = MaterialTheme.typography.labelLarge)
        Text(formatTime(event.capturedAt), style = MaterialTheme.typography.labelSmall)
        Text(sourceText(event.text), maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** A dialog that cannot be shown must not stay open: saving waits for it. */
@Composable
private fun CloseUnshown(model: TransactionEditorViewModel) {
    LaunchedEffect(model.busy) { model.dismiss() }
}

/** An answer in a dialog. Not a pill: that cuts off the corners of a text that wraps. */
@Composable
private fun Answer(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.small) { Text(text) }
}

@Composable
private fun ListDialog(title: Int, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Option(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(text, Modifier.padding(start = 12.dp))
    }
}

/** Both amounts are shown, so that neither is given up unseen. */
@Composable
private fun AccountCurrencyDialog(
    model: TransactionEditorViewModel,
    ask: Ask.AccountCurrency,
    side: Side,
    preview: Transaction,
    catalog: FinanceCatalog,
) {
    val account = catalog.accounts[ask.account]
    val change = account?.let { chooseAccount(preview, ask.role, it) as? AccountChange.NeedsChoice }
    if (account == null || change == null) {
        CloseUnshown(model)
        return
    }
    val money = side.money
    val original = preview.original
    AlertDialog(
        onDismissRequest = model::dismiss,
        title = { Text(stringResource(R.string.transaction_account_currency_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.transaction_account_currency_account, describeAccount(account, catalog)))
                moneyText(money, catalog)?.let { Text(stringResource(R.string.transaction_account_currency_amount, it)) }
                moneyText(original, catalog)?.let {
                    Text(stringResource(R.string.transaction_account_currency_original, it))
                }
                for (option in change.options) {
                    Answer(stringResource(optionText(option))) { model.chooseAccountOption(option) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun optionText(option: AccountOption): Int = when (option) {
    AccountOption.USE_ACCOUNT_CURRENCY -> R.string.transaction_option_use_currency
    AccountOption.MOVE_TO_ORIGINAL -> R.string.transaction_option_move
    AccountOption.CLEAR_AMOUNT -> R.string.transaction_option_clear
    AccountOption.REPLACE_ORIGINAL -> R.string.transaction_option_replace
    AccountOption.KEEP_ORIGINAL_DROP_AMOUNT -> R.string.transaction_option_keep
}

@Composable
private fun ClearDialog(
    model: TransactionEditorViewModel,
    ask: Ask.Clear,
    preview: Transaction,
    catalog: FinanceCatalog,
) {
    val cleared = (changeType(preview, ask.to, ask.filled) as? TypeChange.Applied)?.cleared.orEmpty()
    val lines = cleared.map { what ->
        val (label, value) = when (what) {
            Cleared.DESTINATION -> R.string.transaction_cleared_destination to sideText(preview.destination, catalog)
            Cleared.PRIMARY -> R.string.transaction_cleared_primary to sideText(preview.primary, catalog)
            Cleared.CATEGORY -> R.string.transaction_field_category to preview.category?.let { referenceText(it) }
            Cleared.PAYEE -> R.string.transaction_field_payee to preview.payee?.let { referenceText(it) }
            Cleared.BUDGET_TAG -> R.string.transaction_field_budget_tag to preview.budgetTag?.let { referenceText(it) }
            Cleared.LABELS -> R.string.transaction_field_labels to
                preview.labels.map { referenceText(it) }.joinToString()
        }
        listOfNotNull(stringResource(label), value).joinToString(": ")
    }
    ConfirmDialog(
        title = stringResource(R.string.transaction_change_type_title),
        text = (listOf(stringResource(R.string.transaction_change_type_body)) + lines).joinToString("\n\u2022 "),
        confirm = stringResource(R.string.transaction_change_type_confirm),
        onConfirm = model::confirmClear,
        onDismiss = model::dismiss,
    )
}

@Composable
private fun sideText(side: Side, catalog: FinanceCatalog): String? = listOfNotNull(
    moneyText(side.money, catalog),
    side.accountId?.let { accountText(it, catalog) },
    side.cardId?.let { cardText(it, catalog) },
).takeIf { it.isNotEmpty() }?.joinToString(", ")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(model: TransactionEditorViewModel, values: Transaction) {
    val date = values.occurrence?.let {
        Instant.ofEpochMilli(it.at).atOffset(ZoneOffset.ofTotalSeconds(it.offsetSeconds)).toLocalDate()
    }?.takeIf { it.year in YEARS }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = date?.toEpochDay()?.times(DAY_MILLIS),
        yearRange = YEARS,
    )
    DatePickerDialog(
        onDismissRequest = model::dismiss,
        confirmButton = {
            val picked = state.selectedDateMillis
            TextButton(
                onClick = { picked?.let { model.pickDate(Math.floorDiv(it, DAY_MILLIS)) } },
                enabled = picked != null,
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        DatePicker(state, Modifier.verticalScroll(rememberScrollState()))
    }
}

/** Typed rather than on a clock face, which does not fit a small screen with a large font. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(model: TransactionEditorViewModel, values: Transaction) {
    val time = values.occurrence?.let {
        Instant.ofEpochMilli(it.at).atOffset(ZoneOffset.ofTotalSeconds(it.offsetSeconds)).toLocalTime()
    }
    val state = rememberTimePickerState(initialHour = time?.hour ?: 0, initialMinute = time?.minute ?: 0)
    AlertDialog(
        onDismissRequest = model::dismiss,
        title = { Text(stringResource(R.string.transaction_pick_time_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { TimeInput(state) } },
        confirmButton = {
            // An impossible number stays in its field, while the state keeps the last valid value.
            TextButton(
                onClick = { model.pickTime(state.hour, state.minute) },
                enabled = state.isInputValid,
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Its own view, with both values of each conflict and nothing chosen in advance. */
@Composable
private fun ConflictDialog(
    model: TransactionEditorViewModel,
    ask: Ask.Conflicts,
    rebase: Rebase,
    mine: Transaction,
    catalog: FinanceCatalog,
    enabled: Boolean,
) {
    Dialog(
        onDismissRequest = model::dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val title = stringResource(R.string.transaction_conflicts_title)
        SystemBarIcons()
        Surface(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            Column(
                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.transaction_conflicts_body))
                for (field in rebase.conflicts) {
                    Text(
                        stringResource(conflictTitle(field, mine.type == TransactionType.TRANSFER)),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val original = rebase.operationIncludesOriginal
                    Option(
                        stringResource(
                            R.string.transaction_conflicts_mine,
                            conflictValue(field, mine, ask.theirs, catalog, original),
                        ),
                        ask.choices[field] == Pick.FIRST,
                    ) { model.choose(field, Pick.FIRST) }
                    Option(
                        stringResource(
                            R.string.transaction_conflicts_theirs,
                            conflictValue(field, ask.theirs, mine, catalog, original),
                        ),
                        ask.choices[field] == Pick.SECOND,
                    ) { model.choose(field, Pick.SECOND) }
                    HorizontalDivider()
                }
                Button(
                    onClick = model::confirmConflicts,
                    enabled = enabled && rebase.result(ask.choices) != null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.transaction_conflicts_confirm)) }
                TextButton(onClick = model::dismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}

private fun conflictTitle(field: RebaseField, transfer: Boolean): Int = when (field) {
    RebaseField.OPERATION -> R.string.transaction_conflict_operation
    RebaseField.OCCURRENCE -> R.string.transaction_field_time
    RebaseField.SETTLEMENT -> R.string.transaction_field_settlement
    RebaseField.PRIMARY_ACCOUNT ->
        if (transfer) R.string.transaction_field_source_account else R.string.transaction_field_account
    RebaseField.PRIMARY_CARD ->
        if (transfer) R.string.transaction_field_source_card else R.string.transaction_field_card
    RebaseField.PRIMARY_AMOUNT ->
        if (transfer) R.string.transaction_edit_amount_from else R.string.transaction_edit_amount
    RebaseField.DESTINATION_ACCOUNT -> R.string.transaction_field_destination_account
    RebaseField.DESTINATION_CARD -> R.string.transaction_field_destination_card
    RebaseField.DESTINATION_AMOUNT -> R.string.transaction_edit_amount_to
    RebaseField.ORIGINAL -> R.string.transaction_field_original
    RebaseField.MERCHANT -> R.string.transaction_field_merchant
    RebaseField.DESCRIPTION -> R.string.transaction_field_description
    RebaseField.NOTES -> R.string.transaction_field_notes
    RebaseField.PAYEE -> R.string.transaction_field_payee
    RebaseField.CATEGORY -> R.string.transaction_field_category
    RebaseField.BUDGET_TAG -> R.string.transaction_field_budget_tag
}

/**
 * What [transaction] says about [field], a time so that it reads differently from that of [other].
 * [withOriginal] makes the original amount part of the operation.
 */
@Composable
private fun conflictValue(
    field: RebaseField,
    transaction: Transaction,
    other: Transaction,
    catalog: FinanceCatalog,
    withOriginal: Boolean,
): String {
    val notSet = stringResource(R.string.transaction_not_set)

    @Composable
    fun card(side: Side) = side.cardId?.let { id ->
        cardText(id, catalog)
    }

    return when (field) {
        RebaseField.OPERATION -> operationText(transaction, catalog, withOriginal)
        RebaseField.OCCURRENCE -> transaction.occurrence?.let { own ->
            val locale = currentLocale()
            other.occurrence?.let { occurrenceChoices(own, it, locale).first } ?: occurrenceText(own, locale)
        }
        RebaseField.SETTLEMENT -> stringResource(settlementText(transaction.settlement))
        RebaseField.PRIMARY_ACCOUNT -> transaction.primary.accountId?.let { accountText(it, catalog) }
        RebaseField.PRIMARY_CARD -> card(transaction.primary)
        RebaseField.PRIMARY_AMOUNT -> moneyText(transaction.primary.money, catalog)
        RebaseField.DESTINATION_ACCOUNT -> transaction.destination.accountId?.let { accountText(it, catalog) }
        RebaseField.DESTINATION_CARD -> card(transaction.destination)
        RebaseField.DESTINATION_AMOUNT -> moneyText(transaction.destination.money, catalog)
        RebaseField.ORIGINAL -> moneyText(transaction.original, catalog)
        RebaseField.MERCHANT -> transaction.merchant
        RebaseField.DESCRIPTION -> transaction.description
        RebaseField.NOTES -> transaction.notes
        RebaseField.PAYEE -> transaction.payee?.let { referenceText(it) }
        RebaseField.CATEGORY -> transaction.category?.let { referenceText(it) }
        RebaseField.BUDGET_TAG -> transaction.budgetTag?.let { referenceText(it) }
    } ?: notSet
}

@Composable
private fun operationText(transaction: Transaction, catalog: FinanceCatalog, withOriginal: Boolean): String {
    val lines = mutableListOf(stringResource(typeText(transaction.type)), amountsText(transaction, catalog))
    accountsLine(transaction, catalog)?.let { lines += it }
    // The two cards of a transfer are told apart by their side.
    for ((side, label) in listOf(
        transaction.primary to R.string.transaction_field_source_card,
        transaction.destination to R.string.transaction_field_destination_card,
    )) {
        side.cardId?.let {
            val card = cardText(it, catalog)
            lines += if (transaction.type == TransactionType.TRANSFER) stringResource(label) + ": " + card else card
        }
    }
    if (withOriginal) {
        val original = moneyText(transaction.original, catalog) ?: stringResource(R.string.transaction_not_set)
        lines += stringResource(R.string.transaction_original_line, original)
    }
    val references = listOfNotNull(transaction.payee, transaction.category, transaction.budgetTag)
    for (reference in references + transaction.labels) lines += referenceText(reference)
    return lines.joinToString("\n")
}
