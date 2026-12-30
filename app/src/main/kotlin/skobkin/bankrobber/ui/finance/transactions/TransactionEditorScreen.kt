package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.AmountFault
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.SelectionProblem
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.TransactionViolation
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.LocalReadOnly
import skobkin.bankrobber.ui.finance.errorText
import skobkin.bankrobber.ui.finance.fieldError
import skobkin.bankrobber.ui.finance.institutions.LeaveEffect
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.refusal
import skobkin.bankrobber.ui.finance.violationText
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName
import skobkin.bankrobber.ui.selectedMark
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.util.Locale

/** The only separators an amount field shows: a dot, or the comma of the user's locale. */
internal fun decimalSeparator(locale: Locale): Char =
    if (DecimalFormatSymbols.getInstance(locale).decimalSeparator == ',') ',' else '.'

@Composable
fun TransactionEditorScreen(
    model: TransactionEditorViewModel,
    isNew: Boolean,
    onDone: () -> Unit,
    onNewCurrency: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready
    LeaveEffect(model) { onDone() }
    // A notification may have been deleted in the meantime.
    LifecycleResumeEffect(Unit) {
        model.refreshEvidence()
        onPauseOrDispose {}
    }

    // A focused field would open the keyboard again when the dialog closes, and the buttons would move
    // while they are aimed at.
    val focus = LocalFocusManager.current
    val covered = model.editing?.ask != null || model.notice != null || model.error != null
    LaunchedEffect(covered) { if (covered) focus.clearFocus() }

    FormScreen(
        title = stringResource(if (isNew) R.string.transaction_new_title else R.string.transaction_edit_title),
        model = model,
        dirty = model.isDirty(),
        onBack = model::discard,
        bottomBar = { if (model.status == EditorStatus.READY && ready != null) SaveBar(model, ready) },
    ) { current ->
        val editing = model.editing
        when {
            model.status == EditorStatus.FAILED -> {
                Text(stringResource(R.string.transactions_failed_load))
                TextButton(onClick = model::load) { Text(stringResource(R.string.retry)) }
            }
            model.status == EditorStatus.GONE -> Text(stringResource(R.string.transaction_gone))
            model.status == EditorStatus.UNREADABLE -> Text(stringResource(R.string.transactions_unreadable_body))
            editing == null -> {
                val loading = stringResource(R.string.transactions_loading)
                CircularProgressIndicator(Modifier.semantics { stateDescription = loading })
            }
            else -> Fields(model, editing, current)
        }
    }

    // A declined dialog would stay on screen while the editor closes.
    if (ready != null && model.outcome == null) {
        CompositionLocalProvider(LocalReadOnly provides ready.readOnly) { EditorDialogs(model, ready, onNewCurrency) }
    }
    MessageDialog(model.notice, model::clearNotice)
}

/** Stays above the keyboard and scrolls by itself when a large font makes it high. */
@Composable
private fun SaveBar(model: TransactionEditorViewModel, ready: FinanceState.Ready) {
    val review = model.editing?.base?.review
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } / 4
    Surface(tonalElevation = 3.dp) {
        FlowRow(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                )
                .heightIn(max = height)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val options = saveOptions(review, model.factsChanged())
            for (option in options) {
                val onClick = dropUnlessStarted { model.save(option.saveAs) }
                if (option == options.last() && options.size > 1) {
                    Button(onClick, enabled = model.canChange(ready)) { Text(stringResource(option.label)) }
                } else {
                    OutlinedButton(onClick, enabled = model.canChange(ready)) { Text(stringResource(option.label)) }
                }
            }
        }
    }
}

@Composable
private fun Fields(model: TransactionEditorViewModel, editing: Editing, ready: FinanceState.Ready) {
    val catalog = ready.catalog
    val values = editing.form.values
    val enabled = model.canChange(ready)
    val transfer = values.type == TransactionType.TRANSFER

    FormError(refusedForm(model.refused))
    OpenPoints(model, editing, enabled)
    Column {
        Text(stringResource(R.string.transaction_field_type), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (type in TransactionType.entries) {
                val selected = type == values.type
                FilterChip(
                    selected = selected,
                    leadingIcon = selectedMark(selected),
                    enabled = enabled,
                    onClick = dropUnlessStarted { model.setType(type) },
                    label = { Text(stringResource(typeText(type))) },
                )
            }
        }
    }
    if (transfer) {
        SectionTitle(stringResource(R.string.transaction_section_from))
        AmountInput(model, AmountSlot.PRIMARY, R.string.transaction_edit_amount_from, catalog, enabled)
        AccountButton(model, SideRole.PRIMARY, R.string.transaction_edit_account_from, catalog, enabled)
        SectionTitle(stringResource(R.string.transaction_section_to))
        OutlinedButton(onClick = dropUnlessStarted { model.copyAmount() }, enabled = enabled) {
            Text(stringResource(R.string.transaction_same_amount))
        }
        AmountInput(model, AmountSlot.DESTINATION, R.string.transaction_edit_amount_to, catalog, enabled)
        AccountButton(model, SideRole.DESTINATION, R.string.transaction_edit_account_to, catalog, enabled)
    } else {
        AmountInput(model, AmountSlot.PRIMARY, R.string.transaction_edit_amount, catalog, enabled)
        val account = when (values.type) {
            TransactionType.EXPENSE -> R.string.transaction_edit_account_expense
            TransactionType.INCOME -> R.string.transaction_edit_account_income
            else -> R.string.transaction_edit_account
        }
        AccountButton(model, SideRole.PRIMARY, account, catalog, enabled)
    }
    TimeField(model, values, enabled)
    SettlementField(model, values.settlement, enabled)

    val shown = stringResource(if (editing.expanded) R.string.institutions_expanded else R.string.institutions_collapsed)
    TextButton(
        onClick = { model.expand(!editing.expanded) },
        modifier = Modifier.semantics { stateDescription = shown },
    ) {
        Text(
            stringResource(
                if (editing.expanded) R.string.transaction_details_hide else R.string.transaction_details_show,
            ),
        )
    }
    if (editing.expanded) {
        if (transfer) {
            CardButton(model, SideRole.PRIMARY, R.string.transaction_edit_card_from, catalog, enabled)
            CardButton(model, SideRole.DESTINATION, R.string.transaction_edit_card_to, catalog, enabled)
        } else {
            CardButton(model, SideRole.PRIMARY, R.string.transaction_edit_card, catalog, enabled)
        }
        AmountInput(model, AmountSlot.ORIGINAL, R.string.transaction_edit_original, catalog, enabled)
        TextInput(model, TransactionText.MERCHANT, R.string.transaction_field_merchant, values.merchant, enabled)
        TextInput(
            model,
            TransactionText.DESCRIPTION,
            R.string.transaction_field_description,
            values.description,
            enabled,
        )
        TextInput(model, TransactionText.NOTES, R.string.transaction_field_notes, values.notes, enabled)
    }
    if (!transfer) ClassificationSection(model, editing, enabled)
    SourceText(model, editing)
}

/** A refusal that belongs to no other place. */
@Composable
private fun FormError(message: String?) {
    if (message != null) Text(message, Modifier.refusal(message), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun refusedForm(violation: TransactionViolation?): String? = when (violation) {
    TransactionViolation.ApprovalNeedsChoice -> stringResource(R.string.transaction_needs_approval_choice)
    null,
    is TransactionViolation.NotApprovable,
    is TransactionViolation.AmountNotPositive,
    is TransactionViolation.TooLong,
    is TransactionViolation.AccountWithoutCurrency,
    is TransactionViolation.AccountCurrencyMismatch,
    TransactionViolation.SameAccount,
    is TransactionViolation.CurrencyMissing,
    TransactionViolation.InvalidOccurrence,
    -> null
    else -> stringResource(R.string.transaction_refused)
}

@Composable
private fun AmountInput(
    model: TransactionEditorViewModel,
    slot: AmountSlot,
    label: Int,
    catalog: FinanceCatalog,
    enabled: Boolean,
) {
    val editing = model.editing ?: return
    val field = editing.form.amount(slot)
    val values = editing.form.values
    val accountId = when (slot) {
        AmountSlot.PRIMARY -> values.primary.accountId
        AmountSlot.DESTINATION -> values.destination.accountId
        AmountSlot.ORIGINAL -> null
    }
    val currencyId = when (slot) {
        AmountSlot.PRIMARY -> values.primary.money.currencyId
        AmountSlot.DESTINATION -> values.destination.money.currencyId
        AmountSlot.ORIGINAL -> values.original.currencyId
    }
    val currency = currencyId?.let(catalog.currencies::get)
    val separator = decimalSeparator(currentLocale())
    // Without grouping: a grouped amount next to a decimal one would look like it.
    fun plain(amount: BigDecimal) = amount.toPlainString().replace('.', separator)
    val reading = field.read()
    val name = stringResource(label)
    val question = stringResource(R.string.transaction_amount_question)
    val tooLong = model.tooLong?.takeIf { it.field == slot }?.let {
        pluralStringResource(R.plurals.transaction_input_too_long, it.limit, it.limit)
    }
    val error = tooLong ?: when {
        reading is AmountReading.Invalid -> stringResource(faultText(reading.reason))
        model.refused == TransactionViolation.AmountNotPositive(slot) ->
            stringResource(R.string.transaction_amount_not_positive)
        model.refused == TransactionViolation.CurrencyMissing(slot) ->
            stringResource(R.string.transaction_currency_gone)
        else -> null
    }
    // What an action that was stopped here points at.
    val stopped = model.attention == slot
    val asked = question.takeIf { stopped && reading is AmountReading.Unresolved }

    Column(Modifier.fillMaxWidth().refusal(asked), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The selection is needed: a paste over it is told from typing by its length.
        var local by remember { mutableStateOf(TextFieldValue(field.text, TextRange(field.text.length))) }
        fun current(text: String) = if (local.text == text) local else TextFieldValue(text, TextRange(text.length))
        // Not where it would only repeat the field and its suffix.
        val line = (reading as? AmountReading.Exact)
            ?.let { amountLine(field.text, plain(it.amount), currency?.code, currencyId != null) }
        val understood = line?.let { if (it.read == null) stringResource(it.text) else stringResource(it.text, it.read) }
        val readOnly = LocalReadOnly.current
        OutlinedTextField(
            value = current(field.text),
            onValueChange = { next ->
                val before = current(model.editing?.form?.amount(slot)?.text.orEmpty())
                local = if (model.amount(slot, next.text, before.selection.length)) next else before
            },
            label = { Text(name) },
            suffix = currency?.let { { Text(it.code) } },
            singleLine = true,
            enabled = enabled || readOnly,
            readOnly = readOnly,
            isError = error != null,
            supportingText = errorText(error ?: understood),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().then(
                when {
                    error == null -> Modifier
                    stopped -> Modifier.fieldError(error)
                    else -> Modifier.semantics { error(error) }
                },
            ),
        )
        if (reading is AmountReading.Unresolved) {
            // With a large font and the keyboard open the answers would stay below the save buttons.
            val answers = remember { BringIntoViewRequester() }
            // Not for a proposed amount: the open points above it are to be read first.
            LaunchedEffect(field.text) { if (field != editing.start.amount(slot)) answers.bringIntoView() }
            Column(Modifier.bringIntoViewRequester(answers)) {
                Text(question, color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { model.answer(slot, false) }, enabled = enabled) {
                        Text(plain(reading.asDecimal))
                    }
                    OutlinedButton(onClick = { model.answer(slot, true) }, enabled = enabled) {
                        Text(plain(reading.asGrouped))
                    }
                }
            }
        }
        if (accountId == null) {
            // One without a record is chosen all the same.
            val chosen = currency?.code ?: currencyId?.let {
                unknownText(R.string.transaction_unknown_currency, R.string.transaction_cannot_be_read)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = dropUnlessStarted { model.openCurrency(slot) }, enabled = enabled) {
                    Text(
                        stringResource(
                            R.string.transaction_edit_currency,
                            name,
                            chosen ?: stringResource(R.string.transaction_no_choice),
                        ),
                    )
                }
                if (currencyId != null) {
                    TextButton(onClick = dropUnlessStarted { model.clearCurrency(slot) }, enabled = enabled) {
                        Text(stringResource(R.string.transaction_edit_remove_currency, name))
                    }
                }
            }
        }
    }
}

private fun faultText(fault: AmountFault): Int = when (fault) {
    AmountFault.NOT_A_NUMBER -> R.string.transaction_amount_not_a_number
    AmountFault.SIGN -> R.string.transaction_amount_sign
    AmountFault.SEVERAL_SEPARATORS -> R.string.transaction_amount_separators
    AmountFault.MISSING_DIGIT -> R.string.transaction_amount_missing_digit
    AmountFault.WRONG_GROUPS -> R.string.transaction_amount_groups
    AmountFault.NOT_POSITIVE -> R.string.transaction_amount_not_positive
    AmountFault.OUT_OF_RANGE -> R.string.transaction_amount_range
}

/** A button that stands for a chosen value, with what is wrong with it below. */
@Composable
private fun ChoiceButton(text: String, error: String?, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().refusal(error)) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .semantics { if (error != null) error(error) },
            shape = choiceShape,
        ) {
            Text(text, Modifier.fillMaxWidth())
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun AccountButton(
    model: TransactionEditorViewModel,
    role: SideRole,
    label: Int,
    catalog: FinanceCatalog,
    enabled: Boolean,
) {
    val values = model.editing?.form?.values ?: return
    val id = if (role == SideRole.PRIMARY) values.primary.accountId else values.destination.accountId
    val text = stringResource(label, id?.let { accountText(it, catalog) } ?: stringResource(R.string.transaction_no_choice))
    val refused = model.refused
    val problem = model.selectionProblems.firstOrNull { it.role == role }
    val error = when {
        problem is SelectionProblem.AccountMissing -> R.string.transaction_account_missing
        problem is SelectionProblem.AccountArchived -> R.string.transaction_account_archived
        role == SideRole.DESTINATION && id != null && id == values.primary.accountId ->
            R.string.transaction_same_account
        refused == TransactionViolation.AccountCurrencyMismatch(role) ||
            refused == TransactionViolation.AccountWithoutCurrency(role) ->
            R.string.transaction_account_other_currency
        else -> null
    }
    ChoiceButton(text, error?.let { stringResource(it) }, enabled, dropUnlessStarted { model.openAccount(role) })
}

@Composable
private fun CardButton(
    model: TransactionEditorViewModel,
    role: SideRole,
    label: Int,
    catalog: FinanceCatalog,
    enabled: Boolean,
) {
    val values = model.editing?.form?.values ?: return
    val id = if (role == SideRole.PRIMARY) values.primary.cardId else values.destination.cardId
    val name = id?.let { card ->
        cardText(card, catalog)
    }
    val unlinked = role in model.unlinkedCards(catalog)
    // The account may have a problem as well, and it comes first.
    val problem = model.selectionProblems.firstOrNull { it.role == role && it.isAboutCard() }
    val violation = model.violation?.takeIf { model.violationRole == role }?.let { violationText(it) }
    val error = when {
        problem is SelectionProblem.CardMissing -> stringResource(R.string.transaction_card_missing)
        problem is SelectionProblem.CardArchived -> stringResource(R.string.transaction_card_archived)
        unlinked -> violation ?: stringResource(R.string.transaction_card_not_linked)
        else -> null
    }
    Column {
        ChoiceButton(
            stringResource(label, name ?: stringResource(R.string.transaction_no_choice)),
            error,
            enabled,
            dropUnlessStarted { model.openCard(role) },
        )
        if (unlinked) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = dropUnlessStarted { model.askLinkCard(role) }, enabled = enabled) {
                    Text(stringResource(R.string.transaction_link_card))
                }
                TextButton(onClick = dropUnlessStarted { model.removeCard(role) }, enabled = enabled) {
                    Text(stringResource(R.string.transaction_no_card_choice))
                }
            }
        }
    }
}

@Composable
private fun TimeField(model: TransactionEditorViewModel, values: Transaction, enabled: Boolean) {
    val occurrence = values.occurrence
    val error = if (model.refused == TransactionViolation.InvalidOccurrence) {
        stringResource(R.string.transaction_time_refused)
    } else {
        null
    }
    Column(Modifier.fillMaxWidth().refusal(error)) {
        Text(
            stringResource(
                R.string.transaction_time_line,
                occurrence?.let { occurrenceText(it, currentLocale()) } ?: stringResource(R.string.transaction_not_set),
            ),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (occurrence == null) {
                TextButton(onClick = dropUnlessStarted { model.openDate() }, enabled = enabled) {
                    Text(stringResource(R.string.transaction_set_time))
                }
            } else {
                TextButton(onClick = dropUnlessStarted { model.openDate() }, enabled = enabled) {
                    Text(stringResource(R.string.transaction_change_date))
                }
                TextButton(onClick = dropUnlessStarted { model.openTime() }, enabled = enabled) {
                    Text(stringResource(R.string.transaction_change_time))
                }
                TextButton(onClick = dropUnlessStarted { model.clearTime() }, enabled = enabled) {
                    Text(stringResource(R.string.transaction_clear_time))
                }
            }
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SettlementField(model: TransactionEditorViewModel, chosen: Settlement, enabled: Boolean) {
    Column {
        Text(stringResource(R.string.transaction_field_settlement), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (settlement in Settlement.entries) {
                val selected = settlement == chosen
                FilterChip(
                    selected = selected,
                    leadingIcon = selectedMark(selected),
                    enabled = enabled,
                    onClick = dropUnlessStarted { model.setSettlement(settlement) },
                    label = { Text(stringResource(settlementText(settlement))) },
                )
            }
        }
    }
}

@Composable
private fun TextInput(
    model: TransactionEditorViewModel,
    which: TransactionText,
    label: Int,
    value: String?,
    enabled: Boolean,
) {
    val refused = model.refused
    val error = model.tooLong?.takeIf { it.field == which }?.let {
        pluralStringResource(R.plurals.transaction_input_too_long, it.limit, it.limit)
    } ?: if (refused is TransactionViolation.TooLong && refused.text == which) {
        stringResource(R.string.transaction_too_long)
    } else {
        null
    }
    val readOnly = LocalReadOnly.current
    val notes = which == TransactionText.NOTES
    OutlinedTextField(
        value = value.orEmpty(),
        onValueChange = { model.text(which, it) },
        label = { Text(stringResource(label)) },
        singleLine = !notes,
        minLines = if (notes) 3 else 1,
        maxLines = if (notes) 10 else 1,
        enabled = enabled || readOnly,
        readOnly = readOnly,
        isError = error != null,
        supportingText = errorText(error),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().fieldError(error, ofInput = model.tooLong?.field == which),
    )
}

/** What the linked notifications say, to read and copy by hand. Nothing is filled in from it. */
@Composable
private fun SourceText(model: TransactionEditorViewModel, editing: Editing) {
    if (model.evidence.isEmpty()) return
    HorizontalDivider()
    val expanded = editing.sourceExpanded
    val state = stringResource(if (expanded) R.string.institutions_expanded else R.string.institutions_collapsed)
    TextButton(onClick = { model.expandSource(!expanded) }, modifier = Modifier.semantics { stateDescription = state }) {
        Text(stringResource(if (expanded) R.string.transaction_source_hide else R.string.transaction_source_show))
    }
    if (!expanded) return
    for (evidence in model.evidence) {
        val lookup = evidence.lookup
        if (lookup !is EventLookup.Found) {
            Text(stringResource(missingEvidenceText(lookup)))
            continue
        }
        val event = lookup.event.event
        SelectionContainer {
            Column {
                Text(event.appName(), style = MaterialTheme.typography.labelLarge)
                Text(formatTime(event.capturedAt), style = MaterialTheme.typography.labelSmall)
                Text(sourceText(event.text))
            }
        }
    }
}

internal fun missingEvidenceText(lookup: EventLookup): Int = when (lookup) {
    EventLookup.Missing -> R.string.transaction_evidence_deleted
    EventLookup.Unreadable -> R.string.transaction_evidence_unreadable
    else -> R.string.transaction_evidence_unavailable
}

/** Every text of a notification, with its line breaks. Equal ones appear once, senders of messages not at all. */
internal fun sourceText(text: NotificationText): String = buildList {
    add(text.title)
    add(text.titleBig)
    add(text.conversationTitle)
    add(text.text)
    add(text.bigText)
    addAll(text.textLines.orEmpty())
    text.historicMessages.orEmpty().forEach { add(it.text) }
    text.messages.orEmpty().forEach { add(it.text) }
    add(text.subText)
    add(text.summaryText)
    add(text.infoText)
    add(text.tickerText)
}.filterNot { it.isNullOrBlank() }.distinct().joinToString("\n")
