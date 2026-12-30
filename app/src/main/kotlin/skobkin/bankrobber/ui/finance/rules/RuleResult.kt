package skobkin.bankrobber.ui.finance.rules

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Fragment
import skobkin.bankrobber.finance.rules.OriginKind
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.transactions.accountText
import skobkin.bankrobber.ui.finance.transactions.cardText
import skobkin.bankrobber.ui.finance.transactions.currentLocale
import skobkin.bankrobber.ui.finance.transactions.decimalSeparator
import skobkin.bankrobber.ui.finance.transactions.moneyText
import skobkin.bankrobber.ui.finance.transactions.referenceText

/**
 * The result of the draft, by itself and among the other rules; [preview] is null while it is being made.
 * [noSample] is why there is no notification to read.
 */
@Composable
internal fun ResultDialog(
    preview: PreviewResult?,
    @StringRes noSample: Int?,
    missingInstitution: Boolean,
    tried: Boolean,
    onDismiss: () -> Unit,
) {
    FullDialog(stringResource(R.string.rules_result_title), onDismiss) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ResultBody(preview, noSample, missingInstitution, tried)
        }
    }
}

@Composable
private fun ResultBody(
    preview: PreviewResult?,
    @StringRes noSample: Int?,
    missingInstitution: Boolean,
    tried: Boolean,
) {
    val alone = preview?.alone
    val together = preview?.together
    when {
        noSample != null -> Text(stringResource(noSample))
        missingInstitution -> Text(stringResource(R.string.rules_result_no_institution))
        preview?.failed == true -> Text(stringResource(R.string.rules_result_failed))
        preview == null || alone == null || together == null -> Text(stringResource(R.string.rules_result_checking))
        else -> {
            val draft = preview.input.draft.id
            val catalog = preview.input.catalog
            val names = preview.input.rules.rules.associate { it.rule.id to it.rule.name }
            val unfinished = unfinished(preview.errors, tried)
            fun words(evaluation: Evaluation, only: Boolean) = report(evaluation, draft, only, names, unfinished)
            val own = words(alone, true)
            val all = words(together, false)
            if (!preview.input.draft.enabled) Hint(stringResource(R.string.rules_result_disabled))
            if (preview.errors.isNotEmpty()) {
                val why = if (unfinished) R.string.rules_result_unfinished else R.string.rules_result_not_savable
                Hint(stringResource(why))
            }
            sampleNotice(preview)?.let { Text(say(it)) }
            SectionTitle(stringResource(R.string.rules_result_alone))
            ReportView(own, catalog)
            HorizontalDivider()
            SectionTitle(stringResource(R.string.rules_result_together))
            // Twice the same would only hide where the two differ.
            if (own == all) Text(stringResource(R.string.rules_result_same)) else ReportView(all, catalog)
        }
    }
}

@Composable
internal fun ReportView(
    report: Report,
    catalog: FinanceCatalog,
    missingText: @Composable (String) -> String = { stringResource(R.string.rules_result_missing, it) },
) {
    val or = stringResource(R.string.rules_result_or)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(say(report.headline), style = MaterialTheme.typography.bodyLarge)
        report.detail?.let { Text(say(it)) }
        for (value in report.values) {
            Column {
                val shown = value.shown.map { shownText(it, catalog) }.joinToString(", ")
                Text(stringResource(R.string.rules_line, say(value.label), shown))
                Hint(value.origins.map { say(it) }.joinToString("; "))
            }
        }
        for (point in report.points) {
            Entry(point.value?.let { say(it) } ?: stringResource(R.string.rules_result_open)) {
                Text(say(point.text))
                for (raw in point.raw) Text(stringResource(R.string.rules_result_found, raw))
                val found = point.found.map { shownText(it, catalog) }.distinct()
                if (found.isNotEmpty()) {
                    val text = if (point.alternatives) {
                        stringResource(R.string.rules_result_could_be, found.joinToString(or))
                    } else {
                        stringResource(R.string.rules_result_not_used_value, found.joinToString(", "))
                    }
                    Text(text)
                }
                if (point.rules.isNotEmpty()) {
                    Hint(stringResource(R.string.rules_result_from, point.rules.map { say(it) }.joinToString(", ")))
                }
                point.hint?.let { Text(say(it)) }
            }
        }
        if (report.missing.isNotEmpty()) {
            val missing = report.missing.map { stringResource(it) }.joinToString(", ")
            Text(missingText(missing))
        }
        if (report.unfit.isNotEmpty()) {
            val unfit = report.unfit.map { stringResource(it) }.joinToString(", ")
            Text(stringResource(R.string.rules_result_unfit, unfit))
        }
        if (report.excluding.isNotEmpty()) {
            val excluding = report.excluding.map { say(it) }.joinToString(", ")
            Text(stringResource(R.string.rules_result_excluding, excluding))
        }
        for (unused in report.unused) {
            Hint(stringResource(R.string.rules_result_unused, say(unused.rule), say(unused.reason)))
        }
    }
}

@Composable
private fun shownText(shown: Shown, catalog: FinanceCatalog): String = when (shown) {
    is Shown.Of -> say(shown.words)
    is Shown.Plain -> shown.text
    is Shown.Money -> moneyText(shown.money, catalog) ?: stringResource(R.string.transaction_no_amount)
    is Shown.Reading -> {
        val number = shown.amount?.toPlainString()?.replace('.', decimalSeparator(currentLocale()))
        val code = shown.currencyId?.let { catalog.currencies[it]?.code }
        listOfNotNull(number, code).joinToString(" ")
    }
    is Shown.Account -> accountText(shown.id, catalog)
    is Shown.Card -> cardText(shown.id, catalog)
    is Shown.Item -> referenceText(shown.ref)
}

/** The fragments of the sample that the draft read, with the value each gave. */
internal fun marksOf(preview: PreviewResult?, draft: RuleId): List<Pair<Fragment, Value>> =
    preview?.alone?.origins.orEmpty().flatMap { (value, origins) ->
        origins.filter { it.rule == draft && it.kind == OriginKind.TEXT }
            .flatMap { origin -> origin.fragments.map { it to value } }
    }
