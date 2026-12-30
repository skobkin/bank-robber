package skobkin.bankrobber.ui.about

import androidx.annotation.RawRes
import androidx.annotation.StringRes
import skobkin.bankrobber.R

enum class Licence(val key: String, @StringRes val title: Int, @RawRes val text: Int) {
    APACHE_2_0("apache-2.0", R.string.licence_apache_2_0, R.raw.license_apache_2_0),
    THREETENBP("threetenbp", R.string.licence_bsd_3_clause, R.raw.license_threetenbp),
    RE2J("re2j", R.string.licence_re2j, R.raw.license_re2j),
}

/** Names of libraries and holders are not translated. */
class Library(val name: String, val holder: String, val licence: Licence)

/** What is shipped in the app. No versions: they would go stale. */
val libraries = listOf(
    Library("AndroidX and Jetpack Compose", "The Android Open Source Project", Licence.APACHE_2_0),
    Library("Material Icons", "Google", Licence.APACHE_2_0),
    Library("Kotlin standard library, coroutines and serialization", "JetBrains and contributors", Licence.APACHE_2_0),
    Library(
        "ThreeTenBP (part of the Kotlin standard library)",
        "Stephen Colebourne & Michael Nascimento Santos",
        Licence.THREETENBP,
    ),
    Library("JetBrains annotations", "JetBrains", Licence.APACHE_2_0),
    Library("Guava ListenableFuture", "Google", Licence.APACHE_2_0),
    Library("JSpecify", "The JSpecify Authors", Licence.APACHE_2_0),
    Library("RE2/J", "The Go Authors", Licence.RE2J),
)
