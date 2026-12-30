package skobkin.bankrobber.ui.finance.rules

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Placeholder
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.lineInput

private fun testText(test: ConditionTest): Int = when (test) {
    ConditionTest.PRESENT -> R.string.rules_test_present
    ConditionTest.ABSENT -> R.string.rules_test_absent
    ConditionTest.EQUALS -> R.string.rules_test_equals
    ConditionTest.CONTAINS -> R.string.rules_test_contains
    ConditionTest.STARTS_WITH -> R.string.rules_test_starts_with
    ConditionTest.PATTERN -> R.string.rules_test_pattern
}

private fun groupText(group: FieldGroup): Int = when (group) {
    FieldGroup.TITLE -> R.string.rules_group_title
    FieldGroup.MESSAGE -> R.string.rules_group_message
    FieldGroup.SMALL -> R.string.rules_group_small
    FieldGroup.CHANNEL -> R.string.rules_group_channel
    FieldGroup.MERCHANT -> R.string.rules_group_merchant
}

/** Where to look. Only an addition can look at the shop that was found. */
@Composable
internal fun FieldChips(
    fields: Set<SourceField>,
    groups: List<FieldGroup>,
    addition: Boolean,
    onChange: (Set<SourceField>) -> Unit,
) {
    Chips(
        stringResource(R.string.rules_look_in),
        groups.filter { it != FieldGroup.MERCHANT || addition },
        { fields.has(it) },
        { stringResource(groupText(it)) },
    ) { group -> onChange(fields.toggled(group, !fields.has(group))) }
}

@Composable
internal fun ConditionSection(form: Form) {
    SectionTitle(stringResource(R.string.rules_section_conditions))
    Problem(messages(form.errorAt(RulePlace.Conditions)) { true })
    Conditions(form, negated = false)
    Conditions(form, negated = true)
    SwitchRow(stringResource(R.string.rules_advanced), form.advanced, form.onAdvanced)
    if (form.advanced) {
        val addition = form.draft.purpose == Purpose.ADDITION
        val names = Placeholder.entries.filterNot { addition && (it.isMoney || it.isName) }.joinToString(", ") { it.key }
        Hint(stringResource(R.string.rules_advanced_hint, names))
    }
}

@Composable
private fun Conditions(form: Form, negated: Boolean) {
    val conditions = if (negated) form.draft.none else form.draft.all
    fun change(next: List<Condition>) = form.edit { if (negated) it.copy(none = next) else it.copy(all = next) }

    Text(stringResource(if (negated) R.string.rules_conditions_none else R.string.rules_conditions_all))
    conditions.forEachIndexed { index, condition ->
        val title = stringResource(if (negated) R.string.rules_exception else R.string.rules_condition, index + 1)
        fun replace(next: Condition) = change(conditions.replaced(index, next))
        val takesTexts = condition.test != ConditionTest.PRESENT && condition.test != ConditionTest.ABSENT
        Entry(title) {
            FieldChips(condition.fields, FieldGroup.entries, form.draft.purpose == Purpose.ADDITION) {
                replace(condition.copy(fields = it))
            }
            // What is wrong with the condition as a whole is mostly about where it looks.
            Problem(messages(form.errorAt(RulePlace.ConditionAt(negated, index))) { true })
            val tests = ConditionTest.entries.filter {
                it != ConditionTest.PATTERN || form.advanced || condition.test == it
            }
            Menu(stringResource(R.string.rules_test), condition.test, tests, { stringResource(testText(it)) }) { test ->
                val needs = test != ConditionTest.PRESENT && test != ConditionTest.ABSENT
                val texts = condition.texts.ifEmpty { if (needs) listOf("") else emptyList() }
                replace(condition.copy(test = test, texts = texts))
            }
            if (takesTexts) {
                val limit = if (condition.test == ConditionTest.PATTERN) RuleLimits.PATTERN else RuleLimits.TEXT
                condition.texts.forEachIndexed { at, text ->
                    val place = RulePlace.ConditionAt(negated, index, at)
                    val hint = form.draft.hints().find { it.place == RulePlace.ConditionAt(negated, index, at) }
                    RuleField(
                        text,
                        { next ->
                            replace(condition.copy(texts = condition.texts.replaced(at, lineInput(next, text, limit))))
                        },
                        stringResource(if (at == 0) R.string.rules_words else R.string.rules_words_or),
                        messages(form.errorAt(place)) { true },
                        supporting = hint?.let { stringResource(outerSpaceText(it, condition.test)) },
                    )
                    if (condition.texts.size > 1) {
                        NamedButton(
                            stringResource(R.string.rules_remove_words),
                            stringResource(R.string.rules_remove_words_named, at + 1, title),
                        ) {
                            form.rearrange()
                            replace(condition.copy(texts = condition.texts.without(at)))
                        }
                    }
                }
                NamedButton(
                    stringResource(R.string.rules_add_words),
                    stringResource(R.string.rules_add_words_named, title),
                    enabled = condition.texts.size < RuleLimits.ENTRIES,
                ) { replace(condition.copy(texts = condition.texts + "")) }
                if (form.advanced || condition.caseSensitive) {
                    CheckRow(stringResource(R.string.rules_case_sensitive), condition.caseSensitive) {
                        replace(condition.copy(caseSensitive = it))
                    }
                }
            }
            NamedButton(
                stringResource(R.string.rules_remove),
                stringResource(R.string.rules_remove_named, title),
            ) {
                form.rearrange()
                change(conditions.without(index))
            }
        }
    }
    OutlinedButton(
        onClick = { change(conditions + Condition(FieldGroup.MESSAGE.fields, ConditionTest.CONTAINS, listOf(""))) },
        enabled = form.draft.all.size + form.draft.none.size < RuleLimits.CONDITIONS,
    ) {
        Text(stringResource(if (negated) R.string.rules_add_exception else R.string.rules_add_condition))
    }
}

/** A space in words to be found also matches a line break and, except in a regex, the edge of the text. */
private fun outerSpaceText(hint: OuterSpace, test: ConditionTest): Int = when (test) {
    ConditionTest.STARTS_WITH -> R.string.rules_space_after_start
    ConditionTest.CONTAINS -> when {
        hint.atStart && hint.atEnd -> R.string.rules_space_both
        hint.atStart -> R.string.rules_space_start
        else -> R.string.rules_space_end
    }
    else -> R.string.rules_space_pattern
}
