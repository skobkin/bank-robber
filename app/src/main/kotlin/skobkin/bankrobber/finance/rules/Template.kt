package skobkin.bankrobber.finance.rules

/** What a template or a named group of a regex can stand for. [key] is how it is written. */
enum class Placeholder(val key: String) {
    BOOKED("booked"),
    RECEIVED("received"),
    ORIGINAL("original"),
    ACCOUNT("account"),
    CARD("card"),
    TO_ACCOUNT("toAccount"),
    TO_CARD("toCard"),
    MERCHANT("merchant"),
    DESCRIPTION("description"),
    DATE("date"),
    TIME("time"),
    ANY("any"),
    ;

    val isMoney: Boolean get() = this == BOOKED || this == RECEIVED || this == ORIGINAL
    val isName: Boolean get() = this == ACCOUNT || this == CARD || this == TO_ACCOUNT || this == TO_CARD
    val isText: Boolean get() = this == MERCHANT || this == DESCRIPTION || this == ANY

    /** Whether the digits it takes are its own, and so no part of an amount beside them. */
    val accountsForDigits: Boolean get() = isName || this == DATE || this == TIME
}

enum class PatternProblem {
    UNKNOWN_PLACEHOLDER,
    UNCLOSED_BRACE,

    /** A `}` without a `{`; a literal one is written twice. */
    STRAY_BRACE,
    REPEATED_PLACEHOLDER,
    NO_PLACEHOLDER,

    /** A placeholder for money or an account in a rule that may not set them. */
    PLACEHOLDER_NOT_FOR_PURPOSE,
    INVALID,
    TOO_LONG,
    TOO_LARGE,
}

/** [position] is where in the template the problem starts, null for a regex or the whole pattern. */
data class PatternError(val problem: PatternProblem, val position: Int? = null)

internal sealed interface TemplatePart {
    /** Normalized like the texts it is searched in. */
    class Literal(val text: String) : TemplatePart
    class Slot(val placeholder: Placeholder) : TemplatePart
}

internal class ParsedTemplate(val parts: List<TemplatePart>, val errors: List<PatternError>)

/** `{name}` is a placeholder, `{{` and `}}` are braces. */
internal fun parseTemplate(template: String): ParsedTemplate {
    val parts = ArrayList<TemplatePart>()
    val errors = ArrayList<PatternError>()
    val literal = StringBuilder()
    val used = HashSet<Placeholder>()
    fun endLiteral() {
        val text = normalizedText(literal.toString())
        if (text.isNotEmpty()) parts += TemplatePart.Literal(text)
        literal.clear()
    }
    var index = 0
    while (index < template.length) {
        val char = template[index]
        when {
            (char == '{' || char == '}') && template.getOrNull(index + 1) == char -> {
                literal.append(char)
                index += 2
            }
            char == '{' -> {
                val end = template.indexOf('}', index + 1)
                val next = template.indexOf('{', index + 1)
                if (end < 0 || next in 0 until end) {
                    errors += PatternError(PatternProblem.UNCLOSED_BRACE, index)
                    index++
                    continue
                }
                val name = template.substring(index + 1, end)
                val placeholder = Placeholder.entries.find { it.key == name }
                when {
                    placeholder == null -> errors += PatternError(PatternProblem.UNKNOWN_PLACEHOLDER, index)
                    !used.add(placeholder) -> errors += PatternError(PatternProblem.REPEATED_PLACEHOLDER, index)
                    else -> {
                        endLiteral()
                        parts += TemplatePart.Slot(placeholder)
                    }
                }
                index = end + 1
            }
            char == '}' -> {
                errors += PatternError(PatternProblem.STRAY_BRACE, index)
                index++
            }
            else -> {
                literal.append(char)
                index++
            }
        }
    }
    endLiteral()
    // Nobody sees a space at the end, and with it a text there would no longer take the rest of the line.
    if ((parts.lastOrNull() as? TemplatePart.Literal)?.text?.all { it == ' ' } == true) parts.removeAt(parts.lastIndex)
    if (errors.isEmpty() && used.isEmpty()) errors += PatternError(PatternProblem.NO_PLACEHOLDER)
    return ParsedTemplate(parts, errors)
}

/** The pattern of a read, with what the evaluator needs to know about how it was written. */
internal class ReadPattern(
    val safe: SafePattern,
    /** False for a regex, whose literal characters cannot be told from its wildcards. */
    val isTemplate: Boolean,
    /** Money placeholders that a literal of the template leads to, so that no word is expected there. */
    val literalBefore: Set<Placeholder>,
    /**
     * The template cut off after its first amount, if a word of it leads there. Searched by itself, it
     * finds a second operation that a placeholder for the rest of a line would hide.
     */
    val opening: SafePattern?,
    /** The word of the template that leads to its first amount, with a number directly behind it. */
    val leading: SafePattern?,
    /** A word of the template stands directly before `{any}`, and so names what comes first there. */
    val anyIsNamed: Boolean,
    /** Texts that nothing but spaces parts from another one, so that nothing says where the first one ends. */
    val endless: Set<Placeholder>,
    /**
     * [safe] for a text with the currency in front of an amount. There a word behind the number belongs to what
     * follows in the template, if that fits. Null if there is no such pattern.
     */
    currencyFirst: Lazy<SafePattern?>,
) {
    val currencyFirst: SafePattern? by currencyFirst

    val placeholders: List<Placeholder> = Placeholder.entries.filter { it.key in safe.groupNames }
}

internal class CompiledRead(val pattern: ReadPattern?, val errors: List<PatternError>)

/** [signs] are the currency signs of the rule, which may stand before a number. */
internal fun compileRead(pattern: Pattern, signs: Collection<String>): CompiledRead {
    fun refused(errors: List<PatternError>) = CompiledRead(null, errors)
    val template = pattern.template
    val parts: List<TemplatePart>
    val compiled = if (template != null) {
        val parsed = parseTemplate(template)
        if (parsed.errors.isNotEmpty()) return refused(parsed.errors)
        parts = parsed.parts
        SafePattern.compile(expression(parts, signs), ignoreCase = true, maxLength = Int.MAX_VALUE)
    } else {
        parts = emptyList()
        SafePattern.compile(normalizedText(pattern.regex.orEmpty()), ignoreCase = true)
    }
    val safe = when (compiled) {
        is SafePattern.Compiled.Refused -> return refused(listOf(PatternError(compiled.problem.asPatternProblem())))
        is SafePattern.Compiled.Ready -> compiled.pattern
    }
    if (template == null) {
        val known = Placeholder.entries.map { it.key }.toSet()
        if (safe.groupNames.any { it !in known }) {
            return refused(listOf(PatternError(PatternProblem.UNKNOWN_PLACEHOLDER)))
        }
        if (safe.groupNames.isEmpty()) return refused(listOf(PatternError(PatternProblem.NO_PLACEHOLDER)))
    }
    val anyIsNamed = parts.zipWithNext().any { (part, next) ->
        (next as? TemplatePart.Slot)?.placeholder == Placeholder.ANY &&
            part is TemplatePart.Literal && part.text.any(Char::isLetter)
    }
    val read = ReadPattern(
        safe, template != null, literalBefore(parts), opening(parts, signs), leading(parts, signs),
        anyIsNamed, endless(parts), lazy { currencyFirst(parts, signs) },
    )
    return CompiledRead(read, emptyList())
}

internal fun SafePattern.Problem.asPatternProblem() = when (this) {
    SafePattern.Problem.INVALID -> PatternProblem.INVALID
    SafePattern.Problem.TOO_LONG -> PatternProblem.TOO_LONG
    SafePattern.Problem.TOO_LARGE -> PatternProblem.TOO_LARGE
}

private fun endless(parts: List<TemplatePart>): Set<Placeholder> =
    parts.filterNot { part -> part is TemplatePart.Literal && part.text.all { it == ' ' } }
        .map { (it as? TemplatePart.Slot)?.placeholder }
        .zipWithNext { first, next -> listOfNotNull(first, next).filter { it.isText } }
        .filter { it.size == 2 }.flatten().toSet()

private fun opening(parts: List<TemplatePart>, signs: Collection<String>): SafePattern? {
    val first = parts.indexOfFirst { it is TemplatePart.Slot && it.placeholder.isMoney }
    if (first < 0) return null
    val worded = parts.take(first).any { it is TemplatePart.Literal && it.text.any(Char::isLetter) }
    if (!worded) return null
    return smaller(parts.take(first + 1), signs)
}

private fun leading(parts: List<TemplatePart>, signs: Collection<String>): SafePattern? {
    val first = parts.indexOfFirst { it is TemplatePart.Slot && it.placeholder.isMoney }
    if (first < 0) return null
    val words = parts.take(first).filterIsInstance<TemplatePart.Literal>()
        .lastOrNull { it.text.any(Char::isLetter) } ?: return null
    val text = words.text.substring(words.text.indexOfFirst(Char::isLetter))
    return smaller(listOf(TemplatePart.Literal(text), parts[first]), signs)
}

/** A part of a template that has compiled as a whole. */
private fun smaller(parts: List<TemplatePart>, signs: Collection<String>): SafePattern {
    val compiled = SafePattern.compile(expression(parts, signs), true, Int.MAX_VALUE)
    return (compiled as SafePattern.Compiled.Ready).pattern
}

private fun currencyFirst(parts: List<TemplatePart>, signs: Collection<String>): SafePattern? {
    if (parts.none { it is TemplatePart.Slot && it.placeholder.isMoney }) return null
    val compiled = SafePattern.compile(expression(parts, signs, currencyFirst = true), true, Int.MAX_VALUE)
    return (compiled as? SafePattern.Compiled.Ready)?.pattern
}

private fun literalBefore(parts: List<TemplatePart>): Set<Placeholder> {
    val result = HashSet<Placeholder>()
    var literal = false
    for (part in parts) {
        when (part) {
            is TemplatePart.Literal -> if (part.text.isNotBlank()) literal = true
            is TemplatePart.Slot -> {
                if (literal && part.placeholder.isMoney) result += part.placeholder
                literal = false
            }
        }
    }
    return result
}

/**
 * The expression only finds the place. What an amount and its currency are is decided by the code that
 * reads the text there, so a money group takes more than a valid amount.
 */
private fun expression(
    parts: List<TemplatePart>,
    signs: Collection<String>,
    currencyFirst: Boolean = false,
): String = buildString {
    val own = signs.map { normalizedText(it) }.filter { it.isNotBlank() }
        .sortedWith(compareByDescending<String> { it.length }.thenBy { it })
        .map(::escaped)
    val symbol = "[$CURRENCY_SIGN_CLASS]"
    val front = (own + symbol + "(?-i:\\p{Lu}\\p{Lu}+)").joinToString("|")
    val behind = (own + "(?:\\p{L}|$symbol)+\\.?").joinToString("|")
    val sign = "(?:[$SIGN_CLASS] *)?"
    val number = "[0-9]+(?:[ .,'\u2019]+[0-9]+)*"
    val money = if (currencyFirst) {
        "(?:$sign(?:$front) *$sign$number(?: *(?:$behind))??|$sign$number(?: *(?:$behind))?)"
    } else {
        "$sign(?:(?:$front) *)?$sign$number(?: *(?:$behind))?"
    }
    // Only what can be a date: in "APTEKA 36.6 22.12.2026" it stands behind the shop.
    val day = "(?:[12][0-9]|3[01]|0?[1-9])"
    val month = "(?:1[0-2]|0?[1-9])"
    val date = "(?:$month[./-]$day|$day[./-]$month)(?:[./-](?:[0-9]{4}|[0-9][0-9]))?"
    // A mask behind a name is a part of it, and stars are a name only if nothing else is.
    val mask = "[*\u2022]+ *[0-9]{4}"
    fun name(end: String) = " +?|[^\\n]*?[^\\n *\u2022][ *\u2022]*?$end *?|[ *\u2022]+?"

    parts.forEachIndexed { index, part ->
        val last = index == parts.lastIndex
        when (part) {
            is TemplatePart.Literal -> append(literalExpression(part.text, last))
            is TemplatePart.Slot -> {
                val placeholder = part.placeholder
                val body = when {
                    placeholder.isMoney -> money
                    placeholder == Placeholder.DATE -> date
                    placeholder == Placeholder.TIME -> "(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?"
                    placeholder == Placeholder.ANY -> if (last) "[^\\n]*" else "[^\\n]*?"
                    last -> "[^\\n]+"
                    // In "{account} {card}" the mask is the card.
                    placeholder.isName -> name(if (parts.nameFollows(index)) "" else "(?: *(?:$mask|\\($mask\\)))?")
                    else -> "[^\\n]+?"
                }
                append("(?P<").append(placeholder.key).append('>').append(body).append(')')
                // "BAR 7.77 22.12" has no date 7.7: no digit may follow. A letter may, as in "22.12T14:05".
                if (last && (placeholder == Placeholder.DATE || placeholder == Placeholder.TIME)) append("(?:\\b|[a-z_])")
            }
        }
    }
}

private fun List<TemplatePart>.nameFollows(index: Int): Boolean {
    val next = drop(index + 1).firstOrNull { it !is TemplatePart.Literal || it.text.isNotBlank() }
    return next is TemplatePart.Slot && next.placeholder.isName
}

/**
 * A space fits any run of spaces, a line break only a line break, with or without spaces around it. A space
 * behind the [last] word or mark also fits the end of the line, as nobody sees it in the template.
 */
private fun literalExpression(text: String, last: Boolean): String {
    val written = text.replace(AROUND_BREAK, "\n").replace(SPACES, " ")
    return if (last && written.endsWith(' ')) escaped(written.dropLast(1)) + "(?: +|(?m:$))" else escaped(written)
}

private val AROUND_BREAK = Regex(" *\n *")
private val SPACES = Regex(" +")

private fun escaped(text: String): String = buildString {
    for (char in text) {
        when {
            char == ' ' -> append(" +")
            char == '\n' -> append(" *\\n *")
            char.code < 128 && !char.isLetterOrDigit() -> append('\\').append(char)
            else -> append(char)
        }
    }
}
