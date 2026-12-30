package skobkin.bankrobber.ui.finance.rules

import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Fragment
import skobkin.bankrobber.finance.rules.MONEY
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.Placeholder
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.SourceText
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.storage.HistorySnapshot

/** The source fields as the editor offers them: the ones that hold versions of one text go together. */
enum class FieldGroup(val fields: Set<SourceField>) {
    TITLE(setOf(SourceField.TITLE, SourceField.TITLE_BIG)),
    MESSAGE(setOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)),
    SMALL(setOf(SourceField.SUB_TEXT)),
    CHANNEL(setOf(SourceField.CHANNEL_ID)),

    /** For additions only. */
    MERCHANT(setOf(SourceField.FOUND_MERCHANT)),
}

internal fun Set<SourceField>.has(group: FieldGroup) = group.fields.any { it in this }

internal fun Set<SourceField>.toggled(group: FieldGroup, on: Boolean): Set<SourceField> =
    if (on) this + group.fields else this - group.fields

internal fun <T> List<T>.moved(index: Int, by: Int): List<T> {
    val to = index + by
    if (index !in indices || to !in indices) return this
    return toMutableList().also { it.add(to, it.removeAt(index)) }
}

internal fun <T> List<T>.replaced(index: Int, value: T): List<T> =
    mapIndexed { at, old -> if (at == index) value else old }

internal fun <T> List<T>.without(index: Int): List<T> = filterIndexed { at, _ -> at != index }

/** A part of a line that the result was read from. */
data class Mark(val start: Int, val end: Int, val value: Value, val unclear: Boolean = false)

data class SampleLine(val text: String, val marks: List<Mark>) {
    override fun toString(): String = "SampleLine"
}

/** Fields of the notification with the same content, which is shown once. */
data class SampleBlock(val fields: List<SourceField>, val lines: List<SampleLine>) {
    override fun toString(): String = "SampleBlock"
}

internal fun sampleBlocks(
    event: CapturedEvent,
    marks: List<Pair<Fragment, Value>>,
    unclear: List<Pair<Fragment, Value>> = emptyList(),
): List<SampleBlock> {
    val fields = SourceField.entries.mapNotNull { field ->
        val parts = SourceText.raw(field, event)?.takeIf { parts -> parts.any { it.isNotBlank() } }
        parts?.let { field to it }
    }
    return fields.groupBy({ it.second }, { it.first }).map { (parts, same) ->
        val lines = parts.flatMapIndexed { part, text ->
            var start = 0
            text.split('\n').map { line ->
                val shown = line.removeSuffix("\r")
                val from = start
                start += line.length + 1
                fun own(all: List<Pair<Fragment, Value>>, unsure: Boolean) =
                    all.filter { (fragment, _) -> fragment.field in same && (fragment.line ?: 0) == part }
                        .mapNotNull { (fragment, value) ->
                            val begin = (fragment.start - from).coerceAtLeast(0)
                            val end = (fragment.end - from).coerceAtMost(shown.length)
                            if (begin < end) Mark(begin, end, value, unsure) else null
                        }
                val own = (own(marks, false) + own(unclear, true)).distinct().sortedBy { it.start }
                SampleLine(shown, own)
            }
        }
        SampleBlock(same, lines)
    }
}

private fun Read.empty() = options.indexOfFirst { it.pattern.template?.isBlank() == true }

/**
 * The draft with [line] of a notification put to use: as words that have to be there for an exclusion or a
 * channel, which cannot be read, else as a way to read, in the place of an empty one or as a new thing to
 * read. Null if the line is longer than that may be: nothing is cut.
 */
internal fun RuleDraft.withLine(line: String, from: List<SourceField>): RuleDraft? {
    val fields = FieldGroup.entries.filter { group -> from.any { it in group.fields } }
        .flatMapTo(LinkedHashSet()) { it.fields }
    if (purpose == Purpose.EXCLUSION || fields == FieldGroup.CHANNEL.fields) {
        val words = line.trim()
        if (words.length > RuleLimits.TEXT) return null
        val condition = Condition(fields, ConditionTest.CONTAINS, listOf(words))
        val empty = all.indexOfFirst { it.test == ConditionTest.CONTAINS && it.texts.all(String::isBlank) }
        return copy(all = if (empty < 0) all + condition else all.replaced(empty, condition))
    }
    val readable = fields - FieldGroup.CHANNEL.fields
    val pattern = Pattern(template = templateOfLine(line))
    if (pattern.template!!.length > RuleLimits.PATTERN) return null
    // A read with other ways to it goes on looking where it does, so the line has to stand there too.
    val index = reads.indexOfFirst { read ->
        read.empty() >= 0 && (read.options.size == 1 || read.fields.any { it in readable })
    }
    if (index >= 0) {
        val read = reads[index]
        val options = read.options.replaced(read.empty(), read.options[read.empty()].copy(pattern = pattern))
        val looks = if (read.options.size == 1) readable else read.fields
        return copy(reads = reads.replaced(index, read.copy(fields = looks, options = options)))
    }
    // A wording that was added for this line goes to the new read with what is set for it.
    val other = reads.indexOfFirst { it.empty() >= 0 }
    if (other < 0) return copy(reads = reads + Read(readable, listOf(Option(pattern))))
    val waiting = reads[other].options[reads[other].empty()]
    val left = reads.replaced(other, reads[other].copy(options = reads[other].options - waiting))
    return copy(reads = left + Read(readable, listOf(waiting.copy(pattern = pattern))))
}

/** [template] with [placeholder] at [at]; null inside a placeholder or a written brace. */
internal fun insertPlaceholder(template: String, at: Int, placeholder: Placeholder): String? {
    if (at !in 0..template.length || isWithinToken(template, at)) return null
    return template.substring(0, placeholderStart(template, at)) + "{${placeholder.key}}" + template.substring(at)
}

/** The parts that name an account or card of another institution, which changing the institution leaves. */
internal fun RuleDraft.foreignSections(catalog: FinanceCatalog): Set<Section> {
    fun other(owner: InstitutionId?) = owner != null && owner != institutionId
    fun account(id: AccountId?) = other(id?.let(catalog.accounts::get)?.institutionId)
    fun card(id: CardId?) = other(id?.let(catalog.cards::get)?.institutionId)
    if (purpose != Purpose.OPERATION || institutionId == null) return emptySet()
    val transfer = values.type != TransactionType.EXPENSE && values.type != TransactionType.INCOME
    return buildSet {
        if (account(values.account) || transfer && account(values.toAccount)) add(Section.OPERATION)
        if (card(values.card) || transfer && card(values.toCard)) add(Section.DETAILS)
        if (shownDefaults().any { account(it.value.accountId) || account(it.value.onlyIfDestination) }) {
            add(Section.DEFAULTS)
        }
    }
}

private val FOR_TRANSFER = listOf(Placeholder.RECEIVED, Placeholder.TO_ACCOUNT, Placeholder.TO_CARD)

private fun oneSided(purpose: Purpose, type: TransactionType?) =
    purpose == Purpose.OPERATION && (type == TransactionType.EXPENSE || type == TransactionType.INCOME)

/** [common] are shown at once, [more] on request: all of them would bury the few that most rules need. */
internal data class PlaceholderChoices(val common: List<Placeholder>, val more: List<Placeholder>)

/** The placeholders that a way of reading can still take; each can be used once. */
internal fun placeholderChoices(purpose: Purpose, type: TransactionType?, template: String): PlaceholderChoices {
    val addition = purpose == Purpose.ADDITION
    val usual = when {
        addition -> listOf(Placeholder.MERCHANT, Placeholder.DESCRIPTION, Placeholder.ANY)
        type == TransactionType.TRANSFER ->
            listOf(Placeholder.BOOKED, Placeholder.ACCOUNT, Placeholder.TO_ACCOUNT, Placeholder.ANY)
        else -> listOf(Placeholder.BOOKED, Placeholder.CARD, Placeholder.MERCHANT, Placeholder.ANY)
    }
    val (common, more) = Placeholder.entries
        .filter { !(addition && (it.isMoney || it.isName)) && !(oneSided(purpose, type) && it in FOR_TRANSFER) }
        .filter { "{${it.key}}" !in template }
        .partition { it in usual }
    return PlaceholderChoices(usual.filter { it in common }, more)
}

/** What a pattern reads that only a transfer has, while its type is fixed to something else. */
internal fun transferOnly(purpose: Purpose, type: TransactionType?, pattern: String): List<String> {
    if (!oneSided(purpose, type)) return emptyList()
    return FOR_TRANSFER.filter { "{${it.key}}" in pattern || "<${it.key}>" in pattern }.map { "{${it.key}}" }
}

/** Removed or moved rows would leave errors of [before] at the wrong ones. */
private fun <T> rearranged(before: List<T>, now: List<T>): Boolean = now.size < before.size ||
    before != now && before.groupingBy { it }.eachCount() == now.groupingBy { it }.eachCount()

/** The [errors] found in [before] whose rows are still the ones they were about. */
internal fun stillPlaced(errors: List<DraftError>, before: RuleDraft, now: RuleDraft): List<DraftError> =
    errors.filterNot { error ->
        when (val place = error.place()) {
            is RulePlace.ConditionAt -> {
                val old = if (place.negated) before.none else before.all
                val new = if (place.negated) now.none else now.all
                rearranged(old, new) || place.text != null &&
                    rearranged(old.getOrNull(place.index)?.texts.orEmpty(), new.getOrNull(place.index)?.texts.orEmpty())
            }
            is RulePlace.ReadAt -> {
                val old = before.reads.getOrNull(place.read)?.options.orEmpty()
                val new = now.reads.getOrNull(place.read)?.options.orEmpty()
                // A read is the same one if only what it holds changed.
                now.reads.size < before.reads.size || place.option != null && rearranged(old, new)
            }
            is RulePlace.IgnoredLineAt -> rearranged(before.ignoredLines, now.ignoredLines)
            is RulePlace.LabelAt -> rearranged(before.values.labels, now.values.labels)
            is RulePlace.DefaultAt -> rearranged(before.defaults, now.defaults)
            is RulePlace.CurrencySignAt -> rearranged(before.signs, now.signs)
            else -> false
        }
    }

// The open panels of a wording are kept by where it is: "way 0 1" and "more 0 1".

private fun List<String>.mapWordings(change: (read: Int, at: Int) -> Pair<Int, Int>?): List<String> = mapNotNull { key ->
    val parts = key.split(' ')
    if (parts.size != 3) return@mapNotNull key
    val (read, at) = change(parts[1].toInt(), parts[2].toInt()) ?: return@mapNotNull null
    "${parts[0]} $read $at"
}

internal fun List<String>.waysSwapped(read: Int, a: Int, b: Int): List<String> = mapWordings { r, at ->
    r to if (r != read) at else if (at == a) b else if (at == b) a else at
}

internal fun List<String>.wayRemoved(read: Int, at: Int): List<String> = mapWordings { r, old ->
    if (r != read) r to old else if (old == at) null else r to if (old > at) old - 1 else old
}

internal fun List<String>.readRemoved(read: Int): List<String> = mapWordings { r, at ->
    if (r == read) null else (if (r > read) r - 1 else r) to at
}

/** After [withLine] has made [next] of [before]: a wording that it took to a new read keeps its panels. */
internal fun List<String>.lineUsed(before: RuleDraft, next: RuleDraft): List<String> {
    val read = before.reads.indices.firstOrNull { before.reads[it].options.size > next.reads[it].options.size }
        ?: return this
    val taken = before.reads[read].empty()
    return mapWordings { r, at ->
        if (r == read && at == taken) next.reads.lastIndex to 0 else r to if (r == read && at > taken) at - 1 else at
    }
}

/**
 * Whose marks the sample shows: while a preview is made, those of the [last] one stay, so that the form does
 * not jump at every pause. Marks of another notification would be at wrong places.
 */
internal fun markSource(preview: PreviewResult?, last: PreviewResult?, sampleId: String?): PreviewResult? =
    (preview ?: last)?.takeIf { it.input.event?.id == sampleId }

/** Where the amounts that the draft read but could not settle are. */
internal fun unclearMarks(evaluation: Evaluation?, draft: RuleDraft): List<Pair<Fragment, Value>> =
    evaluation?.openPoints.orEmpty()
        .filter { it.value in MONEY && draft.id in it.rules }
        .flatMap { point -> point.places.map { it to point.value!! } }
        .distinct()

/** What a chooser of recorded notifications has to say about itself; [nothing] that it offers none. */
internal fun chooserNotes(history: HistorySnapshot, nothing: Boolean, app: String): List<Int> = listOfNotNull(
    when {
        // After a database error the load never ends.
        history.stopped -> R.string.rules_history_stopped
        history.loading -> R.string.history_loading
        !nothing -> null
        app.isNotBlank() && history.events.isNotEmpty() -> R.string.rules_sample_none_of_app
        else -> R.string.rules_sample_none
    },
)

/** Without the default accounts that saving drops: what has no effect is not shown. */
internal fun RuleDraft.shownDefaults(): List<IndexedValue<DraftDefault>> =
    defaults.withIndex().filterNot { oneSided(purpose, values.type) && it.value.role == SideRole.DESTINATION }
