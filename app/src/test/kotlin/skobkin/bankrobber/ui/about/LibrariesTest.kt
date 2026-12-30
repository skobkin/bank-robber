package skobkin.bankrobber.ui.about

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.R

class LibrariesTest {
    private fun text(licence: Licence): String {
        val name = R.raw::class.java.fields.first { it.getInt(null) == licence.text }.name
        return File("src/main/res/raw/$name.txt").readText()
    }

    @Test
    fun theLicenceOfRe2jHoldsWhatABinaryCopyMustCarry() {
        val words = text(Licence.RE2J).replace(Regex("\\s+"), " ")
        listOf(
            "Copyright (c) 2009 The Go Authors. All rights reserved.",
            "Redistributions of source code must retain the above copyright notice",
            "Redistributions in binary form must reproduce the above copyright notice",
            "Neither the name of Google Inc. nor the names of its contributors",
            "THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS \"AS IS\"",
            "EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.",
        ).forEach { assertTrue(it, it in words) }
    }

    @Test
    fun theLicenceOfThreeTenBpHoldsWhatABinaryCopyMustCarry() {
        val words = text(Licence.THREETENBP).replace(Regex("\\s+"), " ")
        listOf(
            "Copyright (c) 2007-present, Stephen Colebourne & Michael Nascimento Santos.",
            "Redistributions of source code must retain the above copyright notice",
            "Redistributions in binary form must reproduce the above copyright notice",
            "Neither the name of JSR-310 nor the names of its contributors",
            "THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS \"AS IS\"",
            "EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.",
        ).forEach { assertTrue(it, it in words) }
    }

    @Test
    fun onlyThreeTenBpAndRe2jAreNotUnderTheApacheLicence() {
        assertEquals(
            listOf(
                "ThreeTenBP (part of the Kotlin standard library)" to Licence.THREETENBP,
                "RE2/J" to Licence.RE2J,
            ),
            libraries.filter { it.licence != Licence.APACHE_2_0 }.map { it.name to it.licence },
        )
    }

    @Test
    fun theApacheTextIsTheApacheLicence() {
        val words = text(Licence.APACHE_2_0).replace(Regex("\\s+"), " ")
        listOf(
            "Apache License Version 2.0, January 2004",
            "TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION",
            "END OF TERMS AND CONDITIONS",
        ).forEach { assertTrue(it, it in words) }
    }
}
