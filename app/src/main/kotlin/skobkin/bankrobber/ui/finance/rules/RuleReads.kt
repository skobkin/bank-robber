package skobkin.bankrobber.ui.finance.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.Placeholder
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.finance.capInput
import skobkin.bankrobber.ui.finance.errorText
import skobkin.bankrobber.ui.finance.fieldError
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.transactions.settlementText
import skobkin.bankrobber.ui.finance.transactions.typeText

private fun placeholderText(placeholder: Placeholder, transfer: Boolean): Int = when (placeholder) {
    Placeholder.BOOKED -> if (transfer) R.string.rules_value_amount_sent else R.string.rules_value_amount
    Placeholder.RECEIVED -> R.string.rules_value_amount_received
    Placeholder.ORIGINAL -> R.string.rules_value_original
    Placeholder.ACCOUNT -> if (transfer) R.string.rules_value_from_account else R.string.rules_value_account
    Placeholder.CARD -> R.string.rules_value_card
    Placeholder.TO_ACCOUNT -> R.string.rules_value_to_account
    Placeholder.TO_CARD -> R.string.rules_value_to_card
    Placeholder.MERCHANT -> R.string.rules_value_merchant
    Placeholder.DESCRIPTION -> R.string.rules_value_description
    Placeholder.DATE -> R.string.rules_placeholder_date
    Placeholder.TIME -> R.string.rules_placeholder_time
    Placeholder.ANY -> R.string.rules_placeholder_any
}

/** What to read, each thing with the ways it can be written, the first that fits being used. */
@Composable
internal fun ReadSection(form: Form) {
    val reads = form.draft.reads
    fun set(next: List<Read>) = form.edit { it.copy(reads = next) }
    SectionTitle(stringResource(R.string.rules_section_reads))
    Hint(stringResource(R.string.rules_reads_hint))
    val tips = form.isOpen("tips")
    FoldHeader(stringResource(R.string.rules_tips), stringResource(R.string.rules_tips_summary), tips) {
        form.toggle("tips")
    }
    if (tips) Text(stringResource(R.string.rules_tips_body), style = MaterialTheme.typography.bodyMedium)
    Problem(messages(form.errorAt(RulePlace.Reads)) { true })
    reads.forEachIndexed { index, read ->
        val number = index + 1
        val title = stringResource(R.string.rules_read, number)
        fun replace(next: Read) = set(reads.replaced(index, next))
        Entry(title) {
            FieldChips(read.fields, FieldGroup.entries - FieldGroup.CHANNEL, form.draft.purpose == Purpose.ADDITION) {
                replace(read.copy(fields = it))
            }
            // What is wrong with the read as a whole is mostly about where it looks.
            Problem(messages(form.errorAt(RulePlace.ReadAt(index))) { true })
            read.options.forEachIndexed { at, option ->
                Way(form, index, at, option, read.options.size) {
                    replace(read.copy(options = read.options.replaced(at, it)))
                }
                if (read.options.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NamedButton(
                            stringResource(R.string.rules_move_up),
                            stringResource(R.string.rules_move_up_named, at + 1, number),
                            enabled = at > 0,
                        ) {
                            form.rearrange { it.waysSwapped(index, at, at - 1) }
                            replace(read.copy(options = read.options.moved(at, -1)))
                        }
                        NamedButton(
                            stringResource(R.string.rules_move_down),
                            stringResource(R.string.rules_move_down_named, at + 1, number),
                            enabled = at < read.options.lastIndex,
                        ) {
                            form.rearrange { it.waysSwapped(index, at, at + 1) }
                            replace(read.copy(options = read.options.moved(at, 1)))
                        }
                        NamedButton(
                            stringResource(R.string.rules_remove),
                            stringResource(R.string.rules_remove_way_named, at + 1, number),
                        ) {
                            form.rearrange { it.wayRemoved(index, at) }
                            replace(read.copy(options = read.options.without(at)))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NamedButton(
                    stringResource(R.string.rules_add_way),
                    stringResource(R.string.rules_add_way_named, number),
                    enabled = read.options.size < RuleLimits.OPTIONS,
                ) { replace(read.copy(options = read.options + Option(Pattern(template = "")))) }
                NamedButton(
                    stringResource(R.string.rules_remove_read),
                    stringResource(R.string.rules_remove_named, title),
                ) {
                    form.rearrange { it.readRemoved(index) }
                    set(reads.without(index))
                }
            }
        }
    }
    OutlinedButton(
        onClick = { set(reads + Read(FieldGroup.MESSAGE.fields, listOf(Option(Pattern(template = ""))))) },
        enabled = reads.size < RuleLimits.READS,
    ) {
        Text(stringResource(R.string.rules_add_read))
    }
}

@Composable
private fun Way(form: Form, read: Int, at: Int, option: Option, of: Int, onChange: (Option) -> Unit) {
    val regex = option.pattern.regex
    val text = option.pattern.template ?: regex.orEmpty()
    fun pattern(next: String) = if (regex == null) Pattern(template = next) else Pattern(regex = next)
    val label = when {
        of > 1 -> stringResource(R.string.rules_way, at + 1)
        regex != null -> stringResource(R.string.rules_expression)
        else -> stringResource(R.string.rules_template)
    }
    val error = messages(form.errorAt(RulePlace.ReadAt(read, at)), form.draft) { true }
    // The selection says what a placeholder is to take the place of.
    var local by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val shown = if (local.text == text) local else TextFieldValue(text, TextRange(text.length))
    OutlinedTextField(
        value = shown,
        onValueChange = { next ->
            val capped = capInput(next.text, text, RuleLimits.PATTERN)
            local = if (capped == next.text) next else TextFieldValue(capped, TextRange(capped.length))
            // Not with [text]: a change and its undoing can both come before the next composition.
            val draft = form.model.editing?.draft ?: return@OutlinedTextField
            // Only a change of the text: a moved cursor is no edit.
            if (draft.withWording(read, at, capped) !== draft) form.edit { it.withWording(read, at, capped) }
        },
        label = { Text(label) },
        isError = error != null,
        supportingText = errorText(error),
        keyboardOptions = exactKeyboard,
        modifier = Modifier.fillMaxWidth().fieldError(error).staysInView(error),
    )
    val type = option.type ?: form.draft.values.type
    val needing = transferOnly(form.draft.purpose, type, text)
    if (needing.isNotEmpty()) {
        Text(
            stringResource(R.string.rules_needs_transfer, needing.joinToString(", ")),
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (regex == null) {
        Placeholders(form, "$read $at", type, text, shown.selection) { next, cursor ->
            local = TextFieldValue(next, TextRange(cursor))
            onChange(option.copy(pattern = pattern(next)))
        }
    }
    if (form.advanced || regex != null) {
        CheckRow(stringResource(R.string.rules_regex), regex != null) { on ->
            onChange(option.copy(pattern = if (on) Pattern(regex = text) else Pattern(template = text)))
        }
    }
    if (form.draft.purpose == Purpose.OPERATION) More(form, read, at, option, onChange)
}

/** Buttons that put a placeholder in the place of the selection, or where the cursor is; it goes behind it. */
@Composable
private fun Placeholders(
    form: Form,
    way: String,
    type: TransactionType?,
    template: String,
    selection: TextRange,
    onChange: (template: String, cursor: Int) -> Unit,
) {
    val choices = placeholderChoices(form.draft.purpose, type, template)
    val key = "more $way"
    val all = form.isOpen(key)
    Hint(stringResource(R.string.rules_placeholders_hint))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (placeholder in if (all) choices.common + choices.more else choices.common) {
            val written = "{${placeholder.key}}"
            val next = if (selection.collapsed) {
                insertPlaceholder(template, selection.start, placeholder)
            } else {
                replaceSelection(template, selection.start, selection.end, placeholder)
            }
            // Found by its text: a template has each placeholder only once.
            TextButton(
                onClick = { next?.let { onChange(it, it.indexOf(written) + written.length) } },
                enabled = next != null,
            ) {
                Text(
                    stringResource(
                        R.string.rules_placeholder,
                        stringResource(placeholderText(placeholder, type == TransactionType.TRANSFER)),
                        written,
                    ),
                )
            }
        }
        if (choices.more.isNotEmpty()) {
            TextButton(onClick = { form.toggle(key) }) {
                Text(stringResource(if (all) R.string.rules_placeholders_fewer else R.string.rules_placeholders_more))
            }
        }
    }
}

/** What is only true when this way fits. */
@Composable
private fun More(form: Form, read: Int, at: Int, option: Option, onChange: (Option) -> Unit) {
    val key = "way $read $at"
    val open = form.isOpen(key)
    val code = option.onlyBookedIn?.let {
        form.catalog.currencies[it]?.code ?: stringResource(R.string.rules_currency_unknown)
    }
    val held = listOfNotNull(
        code?.let { stringResource(R.string.rules_only_summary, it) },
        option.type?.let { stringResource(typeText(it)) },
        option.settlement?.let { stringResource(settlementText(it)) },
    )
    FoldHeader(
        stringResource(R.string.rules_way_more),
        held.joinToString(", ").ifEmpty { stringResource(R.string.rules_way_more_none) },
        open,
    ) { form.toggle(key) }
    if (!open) return
    CurrencyPick(
        form,
        stringResource(R.string.rules_only_booked),
        option.onlyBookedIn,
        stringResource(R.string.rules_any_currency),
    ) { onChange(option.copy(onlyBookedIn = it)) }
    val notFixed = stringResource(R.string.rules_not_fixed)
    Chips(
        stringResource(R.string.rules_then_type),
        listOf<TransactionType?>(null) + TransactionType.entries,
        { it == option.type },
        { if (it == null) notFixed else stringResource(typeText(it)) },
    ) { onChange(option.copy(type = it)) }
    SettlementChips(option.settlement) { onChange(option.copy(settlement = it)) }
}

private fun RuleDraft.withWording(read: Int, at: Int, text: String): RuleDraft {
    val held = reads.getOrNull(read) ?: return this
    val option = held.options.getOrNull(at) ?: return this
    val regex = option.pattern.regex != null
    if (text == (option.pattern.template ?: option.pattern.regex)) return this
    val pattern = if (regex) Pattern(regex = text) else Pattern(template = text)
    return copy(reads = reads.replaced(read, held.copy(options = held.options.replaced(at, option.copy(pattern = pattern)))))
}
