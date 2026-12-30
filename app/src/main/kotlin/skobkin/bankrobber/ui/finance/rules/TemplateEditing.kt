package skobkin.bankrobber.ui.finance.rules

import skobkin.bankrobber.finance.rules.Placeholder

// Changes of a template as the editor makes them. "{name}" is a placeholder, "{{" and "}}" are braces.

/** A template that fits [line] as it is. */
fun templateOfLine(line: String): String = escapedBraces(line.trim())

/**
 * [template] with [placeholder] in the place of what is selected. A selected half of a written brace takes
 * the other half with it. Null if nothing is selected or the selection touches a placeholder.
 */
fun replaceSelection(template: String, start: Int, end: Int, placeholder: Placeholder): String? {
    val from = minOf(start, end)
    val to = maxOf(start, end)
    val selected = tokens(template).filter { it.start < to && it.end > from }
    if (from == to || selected.isEmpty() || selected.any { it.name != null }) return null
    val first = placeholderStart(template, selected.first().start)
    return template.replaceRange(first, selected.last().end, "{${placeholder.key}}")
}

/** [template] with [text] in the place of [placeholder]; unchanged if it has none. */
fun placeholderToText(template: String, placeholder: Placeholder, text: String): String {
    val token = tokens(template).find { it.name == placeholder.key } ?: return template
    return template.replaceRange(token.start, token.end, escapedBraces(text))
}

/** Whether [at] is between the braces of a token of [template]. */
internal fun isWithinToken(template: String, at: Int): Boolean = tokens(template).any { at > it.start && at < it.end }

/** Where a placeholder put at [at] begins: a `{` typed right before it is a part of it, as two mean the sign itself. */
internal fun placeholderStart(template: String, at: Int): Int {
    val typed = template.getOrNull(at - 1) == '{' && tokens(template).any { it.start == at - 1 && it.end == at }
    return if (typed) at - 1 else at
}

private fun escapedBraces(text: String): String = text.replace("{", "{{").replace("}", "}}")

/** A character, a written brace or, with a [name], a placeholder. [end] is exclusive. */
private class Token(val start: Int, val end: Int, val name: String? = null)

private fun tokens(template: String): List<Token> = buildList {
    var index = 0
    while (index < template.length) {
        val char = template[index]
        val close = if (char == '{') template.indexOf('}', index + 1) else -1
        val open = if (char == '{') template.indexOf('{', index + 1) else -1
        val token = when {
            (char == '{' || char == '}') && template.getOrNull(index + 1) == char -> Token(index, index + 2)
            close >= 0 && (open < 0 || open > close) ->
                Token(index, close + 1, template.substring(index + 1, close))
            else -> Token(index, index + 1)
        }
        add(token)
        index = token.end
    }
}
