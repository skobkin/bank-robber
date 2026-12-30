package skobkin.bankrobber.finance.rules

import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException

/** UTF-16 indexes in the searched text, [end] not included. */
data class Span(val start: Int, val end: Int)

/** [groups] has the named groups that took part in the match. */
data class PatternMatch(val span: Span, val groups: Map<String, Span>) {
    override fun toString(): String = "PatternMatch"
}

/**
 * What the searches for one event may still cost, shared by all its patterns. The cost of a search is
 * the program size times the characters it may look at.
 */
class MatchBudget(private var remaining: Long = LIMIT) {
    /** False, and nothing is taken, if [work] is more than what is left. */
    internal fun take(work: Long): Boolean {
        if (work > remaining) return false
        remaining -= work
        return true
    }

    companion object {
        /** A starting value, to be tuned by measurement. */
        const val LIMIT = 100_000_000L
    }
}

sealed interface Matches {
    data class Found(val matches: List<PatternMatch>) : Matches

    /** More than asked for; none are given, as a cut list would mislead. */
    data object TooMany : Matches

    /** The budget did not cover the next search, so what the text holds is not known. */
    data object TooMuchWork : Matches
}

/**
 * A pattern of bounded length and size. One search takes time that grows linearly with the text; finding
 * all matches takes many searches, which is what [MatchBudget] bounds. The only user of RE2/J, whose
 * messages quote the pattern and therefore go no further.
 */
class SafePattern private constructor(private val pattern: Pattern) {
    enum class Problem { INVALID, TOO_LONG, TOO_LARGE }

    sealed interface Compiled {
        class Ready(val pattern: SafePattern) : Compiled
        data class Refused(val problem: Problem) : Compiled
    }

    private val groups: Map<String, Int> = pattern.namedGroups()

    val groupNames: Set<String> get() = groups.keys

    /** In instructions: one search costs at most this much per character. */
    val programSize: Int get() = pattern.programSize()

    /**
     * The matches in [text], one after another. Those that split a surrogate pair are left out, and so
     * are such groups. [check] runs before each search and may throw to cancel. [again] says where inside
     * a match to look for the next one, if not behind it: such a match is none.
     */
    fun matches(
        text: String,
        atMost: Int,
        budget: MatchBudget,
        check: () -> Unit,
        again: (PatternMatch) -> Int? = { null },
    ): Matches {
        val matcher = pattern.matcher(text)
        val found = ArrayList<PatternMatch>()
        var from = 0
        var inside: Int? = null
        while (true) {
            check()
            if (!budget.take(programSize.toLong() * (text.length - from + 1))) return Matches.TooMuchWork
            if (!(inside?.let(matcher::find) ?: matcher.find())) return Matches.Found(found)
            inside = null
            from = matcher.end()
            val span = Span(matcher.start(), matcher.end())
            if (span.splitsPair(text)) continue
            if (found.size == atMost) return Matches.TooMany
            val named = buildMap {
                for ((name, index) in groups) {
                    if (matcher.start(index) < 0) continue
                    val group = Span(matcher.start(index), matcher.end(index))
                    if (!group.splitsPair(text)) put(name, group)
                }
            }
            val match = PatternMatch(span, named)
            inside = again(match)?.takeIf { it > span.start && it < span.end }
            if (inside == null) found += match else from = inside
        }
    }

    /** Whether there is a match, by one search unless it splits a surrogate pair. Null if too much work. */
    fun occurs(text: String, budget: MatchBudget, check: () -> Unit): Boolean? {
        val matcher = pattern.matcher(text)
        var from = 0
        while (true) {
            check()
            if (!budget.take(programSize.toLong() * (text.length - from + 1))) return null
            if (!matcher.find()) return false
            if (!Span(matcher.start(), matcher.end()).splitsPair(text)) return true
            from = matcher.end()
        }
    }

    private fun Span.splitsPair(text: String): Boolean = listOf(start, end).any {
        it > 0 && it < text.length && text[it - 1].isHighSurrogate() && text[it].isLowSurrogate()
    }

    override fun toString(): String = "SafePattern"

    companion object {
        const val MAX_LENGTH = 500
        const val MAX_PROGRAM_SIZE = 2_000

        /** [maxLength] is for what a template expands to; its own length is checked with the rule. */
        fun compile(regex: String, ignoreCase: Boolean, maxLength: Int = MAX_LENGTH): Compiled {
            if (regex.length > maxLength) return Compiled.Refused(Problem.TOO_LONG)
            val pattern = try {
                Pattern.compile(regex, if (ignoreCase) Pattern.CASE_INSENSITIVE else 0)
            } catch (error: PatternSyntaxException) {
                // The library refuses some huge repetitions itself, before there is a size to look at.
                val huge = error.description == "expression too large"
                return Compiled.Refused(if (huge) Problem.TOO_LARGE else Problem.INVALID)
            }
            if (pattern.programSize() > MAX_PROGRAM_SIZE) return Compiled.Refused(Problem.TOO_LARGE)
            return Compiled.Ready(SafePattern(pattern))
        }
    }
}
