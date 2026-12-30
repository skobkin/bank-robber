package skobkin.bankrobber.finance.rules

import com.google.re2j.Matcher
import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What rules rely on in RE2/J itself. Run on the JVM and on a device, which fold case with their own code. */
abstract class Re2jChecks {
    @Test
    fun ignoresCaseOfCyrillicAndArmenianLetters() {
        assertTrue(ignoringCase("покупка", "ПОКУПКА"))
        assertTrue(ignoringCase("ПОКУПКА", "покупка"))
        assertTrue(ignoringCase("ё", "Ё"))
        assertTrue(ignoringCase("գնում", "ԳՆՈՒՄ"))
        assertTrue(ignoringCase("և", "և"))
        // Russian, the other Kazakh letters and Armenian, letter by letter.
        val capitals = ('\u0410'..'\u042F') + 'Ё' + "ӘҒҚҢӨҰҮҺІ".toList() + ('\u0531'..'\u0556')
        for (capital in capitals) {
            val small = capital.lowercaseChar().toString()
            assertTrue(small, ignoringCase(small, capital.toString()))
            assertTrue(small, ignoringCase(capital.toString(), small))
        }
        // A range is folded too, but а-я has never held ё.
        assertTrue(ignoringCase("[а-яё]+", "ЖЁЛТЫЙ"))
        assertTrue(!ignoringCase("[а-я]+", "Ё"))
    }

    @Test
    fun characterClassesKnowTheseSigns() {
        fun matched(characterClass: String, candidates: String): String {
            val pattern = Pattern.compile(characterClass)
            return candidates.filter { pattern.matcher(it.toString()).matches() }
        }

        val signs = "₸₽$€֏₾"
        // The library's tables are older than the other three signs: rules have to list signs themselves.
        assertEquals("₸$€", matched("\\p{Sc}", signs))
        assertEquals("", matched("\\p{L}", signs))
        assertEquals("aЖёՁ", matched("\\p{L}", "aЖёՁ1 "))
        assertEquals("Жё", matched("\\p{Cyrillic}", "aЖёՁ1 "))
        val spaces = " \u00A0\u2009\u202F\u3000"
        assertEquals(spaces, matched("\\p{Zs}", "$spaces\t\n\u200B"))
        val format = "\u00AD\u200B\u200E\u2060\uFEFF"
        assertEquals(format, matched("\\p{Cf}", "$format \u00A0"))
    }

    @Test
    fun namedGroupsGiveUtf16OffsetsOfTheOriginalText() {
        for (regex in listOf("(?P<n>\\d+) (?<m>x+)", "(?<n>\\d+) (?P<m>x+)")) {
            val pattern = Pattern.compile(regex)
            assertEquals(mapOf("n" to 1, "m" to 2), pattern.namedGroups())
            val matcher = pattern.matcher("😀😀 12 xx")
            assertTrue(matcher.find())
            assertEquals(listOf(5, 10), listOf(matcher.start(), matcher.end()))
            assertEquals(listOf(5, 7), listOf(matcher.start("n"), matcher.end("n")))
            assertEquals(listOf(8, 10), listOf(matcher.start(2), matcher.end(2)))
        }
        val unused = Pattern.compile("(?P<n>a)|b").matcher("b")
        assertTrue(unused.find())
        assertEquals(-1, unused.start("n"))
        assertNull(unused.group("n"))
    }

    @Test
    fun choosesAlternativesAndRepetitionsAsPerlDoes() {
        assertEquals("a", found("a|ab", "ab").group())
        assertEquals("ab", found("ab|a", "ab").group())
        assertEquals("a", found("a+?", "aaa").group())
        val lazy = found("(a+?)(a*)", "aaa")
        assertEquals(listOf("a", "aa"), listOf(lazy.group(1), lazy.group(2)))
    }

    @Test
    fun refusesWhatItCannotMatchInLinearTime() {
        val refused = listOf(
            "a(?=b)", "a(?!b)", "(?<=a)b", "(?<!a)b", "(a)\\1", "(?<n>a)\\k<n>",
            "a++", "a*+", "a?+", "a{2}+", "a{1001}", "(a{1000}){1000}",
        )
        for (regex in refused) {
            assertThrows(regex, PatternSyntaxException::class.java) { Pattern.compile(regex) }
        }
        Pattern.compile("a{1000}")
    }

    @Test
    fun tellsTheSizeOfACompiledPattern() {
        val sizes = mapOf(
            "abc" to 5,
            "Покупка: (?P<booked>.+)" to 15,
            "[0-9 .,]{1,40}" to 81,
            "((a{0,100}){0,100})" to 20_304,
        )
        assertEquals(sizes, sizes.mapValues { Pattern.compile(it.key).programSize() })
    }

    @Test
    fun nestedRepetitionsFinishOnALongLine() {
        val text = "a".repeat(10_000) + "!"
        var slowest = 0L
        var slowestPattern = ""
        for (regex in listOf("(a+)+$", "((a*)*)*$", "(a|a)*$", "(a|aa)+$", "((a{0,10}){0,10})$")) {
            val start = System.nanoTime()
            // Those that need an a before the end find nothing, as the ! is there. The others match empty.
            assertEquals(regex, regex != "(a+)+$" && regex != "(a|aa)+$", Pattern.compile(regex).matcher(text).find())
            val took = System.nanoTime() - start
            if (took > slowest) {
                slowest = took
                slowestPattern = regex
            }
        }
        println("RE2/J slowest: $slowestPattern, ${slowest / 1_000_000} ms")
    }

    @Test
    fun loneSurrogatesDoNotThrow() {
        val text = "a\uD800b c\uDC00 \uD83D"
        for (regex in listOf(".+", "\\p{L}+", "(?P<n>a.b)", "\uD800", "x*")) {
            val matcher = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(text)
            while (matcher.find()) matcher.group()
        }
        assertEquals(3, found("a.b", text).end())
    }

    @Test
    fun theDeepestNestingOfALongestPatternFitsAThreadStack() {
        var failure: Throwable? = null
        val thread = Thread {
            failure = runCatching { found("(".repeat(249) + "a" + ")".repeat(249), "a") }.exceptionOrNull()
        }
        thread.start()
        thread.join()
        assertNull(failure)
    }

    private fun ignoringCase(regex: String, text: String) =
        Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(text).matches()

    private fun found(regex: String, text: String): Matcher =
        Pattern.compile(regex).matcher(text).also { assertTrue(regex, it.find()) }
}
