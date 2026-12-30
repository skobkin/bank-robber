package skobkin.bankrobber.ui.finance.rules

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.ValuePart
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.snapshot
import skobkin.bankrobber.ui.finance.describeAccount
import skobkin.bankrobber.ui.finance.describeCard
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.lineInput
import skobkin.bankrobber.ui.finance.transactions.LocalLookups
import skobkin.bankrobber.ui.finance.transactions.accountChoices
import skobkin.bankrobber.ui.finance.transactions.accountText
import skobkin.bankrobber.ui.finance.transactions.cardChoices
import skobkin.bankrobber.ui.finance.transactions.cardText
import skobkin.bankrobber.ui.finance.transactions.pickerRows
import skobkin.bankrobber.ui.finance.transactions.referenceText
import skobkin.bankrobber.ui.finance.transactions.settlementText
import skobkin.bankrobber.ui.finance.transactions.typeText

/**
 * An account or card as chosen in the rule. One that changing the institution left behind is said to be of
 * another one, and can be removed.
 */
@Composable
private fun OwnedPick(
    form: Form,
    label: String,
    value: String,
    owner: InstitutionId?,
    error: String?,
    options: List<PickOption>,
    onClear: () -> Unit,
) {
    val foreign = owner != null && form.draft.institutionId != null && owner != form.draft.institutionId
    val said = if (foreign) {
        val name = form.catalog.institutions[owner]?.name ?: stringResource(R.string.rules_institution_not_found)
        stringResource(R.string.rules_of_other_institution, name)
    } else {
        null
    }
    val message = listOfNotNull(error, said).joinToString("\n").ifEmpty { null }
    PickButton(label, value, message) { form.pick(Pick(label, options)) }
    if (foreign) {
        NamedButton(
            stringResource(R.string.rules_clear),
            stringResource(R.string.rules_clear_named, label),
            onClick = onClear,
        )
    }
}

/** An account of the institution of the rule, or [none]. */
@Composable
private fun AccountPick(
    form: Form,
    label: String,
    chosen: AccountId?,
    none: String,
    error: String?,
    onPick: (AccountId?) -> Unit,
) {
    val catalog = form.catalog
    val institution = form.draft.institutionId
    val accounts = accountChoices(catalog, setOfNotNull(chosen), institution)
        .filter { it.institutionId == institution }
    val options = listOf(PickOption(none, chosen == null) { onPick(null) }) +
        accounts.map { PickOption(describeAccount(it, catalog), it.id == chosen) { onPick(it.id) } }
    val value = chosen?.let { accountText(it, catalog) } ?: none
    OwnedPick(form, label, value, chosen?.let { catalog.accounts[it]?.institutionId }, error, options) { onPick(null) }
}

/** A card of the institution of the rule, those linked to [account] first. */
@Composable
private fun CardPick(
    form: Form,
    label: String,
    account: AccountId?,
    chosen: CardId?,
    error: String?,
    onPick: (CardId?) -> Unit,
) {
    val catalog = form.catalog
    val none = stringResource(R.string.rules_not_fixed)
    val cards = cardChoices(catalog, account, setOfNotNull(chosen))
        .filter { it.institutionId == form.draft.institutionId }
    val options = listOf(PickOption(none, chosen == null) { onPick(null) }) +
        cards.map { PickOption(describeCard(it, catalog), it.id == chosen) { onPick(it.id) } }
    val value = chosen?.let { cardText(it, catalog) } ?: none
    OwnedPick(form, label, value, chosen?.let { catalog.cards[it]?.institutionId }, error, options) { onPick(null) }
}

@Composable
internal fun CurrencyPick(
    form: Form,
    label: String,
    chosen: CurrencyId?,
    none: String?,
    error: String? = null,
    onPick: (CurrencyId?) -> Unit,
) {
    val catalog = form.catalog
    val options = listOfNotNull(none?.let { text -> PickOption(text, chosen == null) { onPick(null) } }) +
        catalog.currencies.values.sortedBy { it.code }.map {
            PickOption(stringResource(R.string.rules_currency_named, it.code, it.name), it.id == chosen) {
                onPick(it.id)
            }
        }
    val value = chosen?.let { catalog.currencies[it]?.code ?: stringResource(R.string.rules_currency_unknown) }
        ?: none ?: stringResource(R.string.rules_choose)
    val empty = stringResource(R.string.rules_no_currencies)
    PickButton(label, value, error) { form.pick(Pick(label, options, empty)) }
}

@Composable
private fun message(form: Form, place: RulePlace): String? = messages(form.errorAt(place)) { true }

/** The type and the accounts that the rule fixes. */
@Composable
internal fun OperationSection(form: Form) {
    val values = form.draft.values
    fun set(change: (Values) -> Values) = form.edit { it.copy(values = change(it.values)) }
    val transfer = values.type == TransactionType.TRANSFER
    val oneSided = values.type == TransactionType.EXPENSE || values.type == TransactionType.INCOME
    val notFixed = stringResource(R.string.rules_not_fixed)
    val fromNotification = stringResource(R.string.rules_account_from_notification)

    SectionTitle(stringResource(R.string.rules_section_operation))
    Chips(
        stringResource(R.string.rules_type),
        listOf<TransactionType?>(null) + TransactionType.entries,
        { it == values.type },
        { if (it == null) notFixed else stringResource(typeText(it)) },
    ) { type -> set { it.copy(type = type) } }
    Problem(message(form, RulePlace.Value(ValuePart.TYPE)))
    AccountPick(
        form,
        stringResource(if (transfer) R.string.rules_value_from_account else R.string.rules_value_account),
        values.account,
        fromNotification,
        message(form, RulePlace.Value(ValuePart.ACCOUNT)),
    ) { id -> set { it.copy(account = id) } }
    // Without a type it may be a transfer; what is chosen there already has to be seen.
    if (transfer || !oneSided && values.toAccount != null) {
        AccountPick(
            form,
            stringResource(R.string.rules_value_to_account),
            values.toAccount,
            fromNotification,
            message(form, RulePlace.Value(ValuePart.TO_ACCOUNT)),
        ) { id -> set { it.copy(toAccount = id) } }
    }
    // It counts while a wording or the text can still make this a transfer.
    if (!oneSided) {
        CheckRow(stringResource(R.string.rules_same_amount), form.draft.sameAmountOnBothSides) { on ->
            form.edit { it.copy(sameAmountOnBothSides = on) }
        }
        Problem(message(form, RulePlace.SameAmountOnBothSides))
    }
}

internal fun RuleDraft.detailSummary(): List<Int> = buildList {
    val v = values
    if (purpose == Purpose.OPERATION) {
        val oneSided = v.type == TransactionType.EXPENSE || v.type == TransactionType.INCOME
        if (v.card != null || !oneSided && v.toCard != null) add(R.string.rules_value_card)
        if (v.settlement != null) add(R.string.rules_value_settlement)
    }
    if (v.description != null) add(R.string.rules_value_description)
    if (v.payee != null) add(R.string.rules_value_payee)
    if (v.category != null) add(R.string.rules_value_category)
    if (v.budgetTag != null) add(R.string.rules_value_budget_tag)
    if (v.labels.isNotEmpty()) add(R.string.rules_value_labels)
}

/** Card, settlement, description and classifications: all of it can be left alone. */
@Composable
internal fun DetailSection(form: Form) {
    val draft = form.draft
    val values = draft.values
    val addition = draft.purpose == Purpose.ADDITION
    // Adding these is what an addition is for. What is toggled there does not count for the other purpose.
    val key = if (addition) "added" else "details"
    val open = form.isOpen(key, Section.DETAILS, byDefault = addition)
    val held = draft.detailSummary().map { stringResource(it) }
    FoldHeader(
        stringResource(if (addition) R.string.rules_section_added else R.string.rules_section_details),
        held.joinToString(", ").ifEmpty { stringResource(R.string.rules_details_none) },
        open,
    ) { form.toggle(key) }
    if (!open) return
    fun set(change: (Values) -> Values) = form.edit { it.copy(values = change(it.values)) }
    val transfer = !addition && values.type == TransactionType.TRANSFER
    if (!addition) {
        CardPick(
            form,
            stringResource(if (transfer) R.string.rules_value_from_card else R.string.rules_value_card),
            values.account,
            values.card,
            message(form, RulePlace.Value(ValuePart.CARD)),
        ) { id -> set { it.copy(card = id) } }
        val oneSided = values.type == TransactionType.EXPENSE || values.type == TransactionType.INCOME
        if (transfer || !oneSided && values.toCard != null) {
            CardPick(
                form,
                stringResource(R.string.rules_value_to_card),
                values.toAccount,
                values.toCard,
                message(form, RulePlace.Value(ValuePart.TO_CARD)),
            ) { id -> set { it.copy(toCard = id) } }
        }
        SettlementChips(values.settlement) { settlement -> set { it.copy(settlement = settlement) } }
        Problem(message(form, RulePlace.Value(ValuePart.SETTLEMENT)))
    }
    RuleField(
        values.description.orEmpty(),
        { next ->
            set {
                val text = lineInput(next, it.description.orEmpty(), TransactionLimits.DESCRIPTION)
                it.copy(description = text.ifEmpty { null })
            }
        },
        stringResource(R.string.rules_value_description),
        message(form, RulePlace.Value(ValuePart.DESCRIPTION)),
        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    val classified = values.payee != null || values.category != null || values.budgetTag != null ||
        values.labels.isNotEmpty()
    // A transfer has none; what was chosen before stays removable.
    if (transfer && !classified) return
    if (LocalLookups.current == LookupState.NotConfigured) {
        Hint(stringResource(R.string.classification_not_configured))
    }
    Classification(form, LookupKind.PAYEE, R.string.rules_value_payee, values.payee, ValuePart.PAYEE) { ref ->
        set { it.copy(payee = ref) }
    }
    Classification(
        form,
        LookupKind.CATEGORY, R.string.rules_value_category, values.category, ValuePart.CATEGORY,
    ) { ref ->
        set { it.copy(category = ref) }
    }
    Classification(
        form,
        LookupKind.BUDGET_TAG,
        R.string.rules_value_budget_tag,
        values.budgetTag,
        ValuePart.BUDGET_TAG,
    ) { ref -> set { it.copy(budgetTag = ref) } }
    Labels(form, values.labels)
}

@Composable
internal fun SettlementChips(chosen: Settlement?, onPick: (Settlement?) -> Unit) {
    val notFixed = stringResource(R.string.rules_not_fixed)
    Chips(
        stringResource(R.string.rules_value_settlement),
        listOf(null, Settlement.PENDING, Settlement.SETTLED),
        { it == chosen },
        { if (it == null) notFixed else stringResource(settlementText(it)) },
        onPick,
    )
}

@Composable
private fun listPick(
    form: Form,
    kind: LookupKind,
    title: String,
    chosen: List<LookupRef>,
    onPick: (LookupRef) -> Unit,
): Pick {
    // An addition has no type of its own; a left over one would hide categories.
    val type = form.draft.values.type.takeIf { form.draft.purpose != Purpose.ADDITION }
    val rows = pickerRows(LocalLookups.current, kind, type, chosen, "")
    val options = rows.map { row ->
        val name = row.owner?.let { stringResource(R.string.lookup_owned, row.ref.name, it) } ?: row.ref.name
        PickOption(name, row.chosen) { onPick(row.ref) }
    }
    return Pick(title, options, stringResource(R.string.lookup_empty))
}

@Composable
private fun Classification(
    form: Form,
    kind: LookupKind,
    label: Int,
    ref: LookupRef?,
    part: ValuePart,
    onPick: (LookupRef?) -> Unit,
) {
    val lists = LocalLookups.current.snapshot != null
    if (!lists && ref == null) return
    val title = stringResource(label)
    val pick = listPick(form, kind, title, listOfNotNull(ref), onPick)
    val value = ref?.let { referenceText(it) } ?: stringResource(R.string.rules_not_fixed)
    Column {
        if (lists) {
            PickButton(title, value, message(form, RulePlace.Value(part))) { form.pick(pick) }
        } else {
            Text(stringResource(R.string.rules_line, title, value))
            Problem(message(form, RulePlace.Value(part)))
        }
        if (ref != null) {
            NamedButton(
                stringResource(R.string.rules_remove),
                stringResource(R.string.rules_remove_named, title),
            ) { onPick(null) }
        }
    }
}

@Composable
private fun Labels(form: Form, labels: List<LookupRef>) {
    val lists = LocalLookups.current.snapshot != null
    if (!lists && labels.isEmpty()) return
    fun set(next: List<LookupRef>) = form.edit { it.copy(values = it.values.copy(labels = next)) }
    val title = stringResource(R.string.rules_value_labels)
    Column {
        Text(title, style = MaterialTheme.typography.labelMedium)
        labels.forEachIndexed { index, label ->
            val name = referenceText(label)
            Text(name)
            Problem(message(form, RulePlace.LabelAt(index)))
            NamedButton(
                stringResource(R.string.rules_remove),
                stringResource(R.string.rules_remove_named, name),
            ) { set(labels.without(index)) }
        }
        Problem(message(form, RulePlace.Labels))
        if (lists) {
            val pick = listPick(form, LookupKind.LABEL, title, labels) { set(labels + it) }
            OutlinedButton(onClick = { form.pick(pick) }, enabled = labels.size < TransactionLimits.LABELS) {
                Text(stringResource(R.string.classification_add_label))
            }
        }
    }
}

@Composable
internal fun IgnoredSection(form: Form) {
    val lines = form.draft.ignoredLines
    val open = form.isOpen("ignored", Section.IGNORED)
    FoldHeader(
        stringResource(R.string.rules_section_ignored),
        lines.filter { it.isNotBlank() }.joinToString(", ").ifEmpty { stringResource(R.string.rules_ignored_none) },
        open,
    ) { form.toggle("ignored") }
    if (!open) return
    fun set(next: List<String>) = form.edit { it.copy(ignoredLines = next) }
    Hint(stringResource(R.string.rules_ignored_hint))
    Problem(message(form, RulePlace.IgnoredLines))
    lines.forEachIndexed { index, line ->
        val title = stringResource(R.string.rules_ignored_line, index + 1)
        RuleField(
            line,
            { next -> set(lines.replaced(index, lineInput(next, line, RuleLimits.TEXT))) },
            title,
            message(form, RulePlace.IgnoredLineAt(index)),
        )
        NamedButton(stringResource(R.string.rules_remove), stringResource(R.string.rules_remove_named, title)) {
            form.rearrange()
            set(lines.without(index))
        }
    }
    OutlinedButton(onClick = { set(lines + "") }, enabled = lines.size < RuleLimits.ENTRIES) {
        Text(stringResource(R.string.rules_add_ignored))
    }
}

private fun sideText(role: SideRole, transfer: Boolean): Int = when {
    role == SideRole.DESTINATION -> R.string.rules_value_to_account
    transfer -> R.string.rules_value_from_account
    else -> R.string.rules_value_account
}

@Composable
internal fun DefaultSection(form: Form) {
    val draft = form.draft
    val defaults = draft.defaults
    val transfer = draft.values.type == TransactionType.TRANSFER
    val open = form.isOpen("defaults", Section.DEFAULTS)
    val shown = draft.shownDefaults()
    val held = shown.mapNotNull { (_, default) ->
        val account = default.accountId?.let { accountText(it, form.catalog) } ?: return@mapNotNull null
        stringResource(R.string.rules_line, stringResource(sideText(default.role, transfer)), account)
    }
    FoldHeader(
        stringResource(R.string.rules_section_defaults),
        held.joinToString("; ").ifEmpty { stringResource(R.string.rules_defaults_none) },
        open,
    ) { form.toggle("defaults") }
    if (!open) return
    fun set(next: List<DraftDefault>) = form.edit { it.copy(defaults = next) }
    Hint(stringResource(R.string.rules_defaults_hint))
    Problem(message(form, RulePlace.Defaults))
    shown.forEachIndexed { at, (index, default) ->
        val title = stringResource(R.string.rules_default, at + 1)
        fun replace(next: DraftDefault) = set(defaults.replaced(index, next))
        Entry(title) {
            if (transfer || default.role == SideRole.DESTINATION) {
                Chips(null, SideRole.entries, { it == default.role }, { stringResource(sideText(it, true)) }) { role ->
                    val condition = default.onlyIfDestination.takeIf { role == SideRole.PRIMARY }
                    replace(default.copy(role = role, onlyIfDestination = condition))
                }
            }
            AccountPick(
                form,
                stringResource(sideText(default.role, transfer)),
                default.accountId,
                stringResource(R.string.rules_choose),
                message(form, RulePlace.DefaultAt(index)),
            ) { replace(default.copy(accountId = it)) }
            if (transfer && default.role == SideRole.PRIMARY || default.onlyIfDestination != null) {
                AccountPick(
                    form,
                    stringResource(R.string.rules_default_only_to),
                    default.onlyIfDestination,
                    stringResource(R.string.rules_any_account),
                    null,
                ) { replace(default.copy(onlyIfDestination = it)) }
            }
            NamedButton(stringResource(R.string.rules_remove), stringResource(R.string.rules_remove_named, title)) {
                set(defaults.without(index))
            }
        }
    }
    OutlinedButton(onClick = { set(defaults + DraftDefault()) }, enabled = defaults.size < RuleLimits.ENTRIES) {
        Text(stringResource(R.string.rules_add_default))
    }
}

@Composable
internal fun SignSection(form: Form) {
    val signs = form.draft.signs
    fun set(next: List<DraftSign>) = form.edit { it.copy(signs = next) }
    SectionTitle(stringResource(R.string.rules_section_signs))
    Hint(stringResource(R.string.rules_signs_hint))
    Problem(message(form, RulePlace.CurrencySigns))
    signs.forEachIndexed { index, row ->
        val title = stringResource(R.string.rules_sign, index + 1)
        // Without a currency, it is the choice below that something is missing at.
        val error = message(form, RulePlace.CurrencySignAt(index))
        val noMeaning = row.sign.isNotBlank() && row.currencyId == null
        Entry(title) {
            RuleField(
                row.sign,
                { next -> set(signs.replaced(index, row.copy(sign = lineInput(next, row.sign, RuleLimits.TEXT)))) },
                stringResource(R.string.rules_sign_written),
                error.takeUnless { noMeaning },
            )
            CurrencyPick(
                form,
                stringResource(R.string.rules_sign_means),
                row.currencyId,
                none = null,
                error = if (noMeaning && error != null) stringResource(R.string.rules_sign_choose) else null,
            ) {
                set(signs.replaced(index, row.copy(currencyId = it)))
            }
            NamedButton(stringResource(R.string.rules_remove), stringResource(R.string.rules_remove_named, title)) {
                form.rearrange()
                set(signs.without(index))
            }
        }
    }
    OutlinedButton(onClick = { set(signs + DraftSign()) }, enabled = signs.size < RuleLimits.ENTRIES) {
        Text(stringResource(R.string.rules_add_sign))
    }
}

private fun formatText(format: NumberFormat): Int = when (format) {
    NumberFormat.ASK -> R.string.rules_numbers_ask
    NumberFormat.DOT_DECIMAL -> R.string.rules_numbers_dot
    NumberFormat.COMMA_DECIMAL -> R.string.rules_numbers_comma
}

@Composable
internal fun NumberSection(form: Form) {
    val draft = form.draft
    val open = form.isOpen("numbers", Section.NUMBERS)
    val assumed = draft.assumedCurrency?.let {
        form.catalog.currencies[it]?.code ?: stringResource(R.string.rules_currency_unknown)
    }
    val summary = listOfNotNull(
        stringResource(formatText(draft.numbers)),
        assumed?.let { stringResource(R.string.rules_assumed_summary, it) },
        if (draft.signGivesType) stringResource(R.string.rules_sign_type_summary) else null,
    ).joinToString("; ")
    FoldHeader(stringResource(R.string.rules_section_numbers), summary, open) { form.toggle("numbers") }
    if (!open) return
    Column {
        for (format in NumberFormat.entries) {
            RadioRow(stringResource(formatText(format)), null, format == draft.numbers) {
                form.edit { it.copy(numbers = format) }
            }
        }
    }
    Problem(message(form, RulePlace.Numbers))
    CurrencyPick(
        form,
        stringResource(R.string.rules_assumed),
        draft.assumedCurrency,
        stringResource(R.string.rules_assumed_none),
        message(form, RulePlace.AssumedCurrency),
    ) { currency -> form.edit { it.copy(assumedCurrency = currency) } }
    CheckRow(stringResource(R.string.rules_sign_type), draft.signGivesType) { on ->
        form.edit { it.copy(signGivesType = on) }
    }
    Problem(message(form, RulePlace.SignGivesType))
}
