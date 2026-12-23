package skobkin.bankrobber.storage

import java.security.KeyStoreException
import javax.crypto.SecretKey

/** Lets the next lookups fail, the two ways the platform does: no key, or an exception. */
internal class FlakyKeySource(private val real: KeySource) : KeySource {
    @Volatile var missing = 0

    @Volatile var failing = 0

    @Volatile var lookups = 0

    @Volatile var created = 0

    override fun find(): SecretKey? {
        lookups++
        if (missing > 0) {
            missing--
            return null
        }
        if (failing > 0) {
            failing--
            throw KeyStoreException("unavailable")
        }
        return real.find()
    }

    override fun create(): SecretKey {
        created++
        return real.create()
    }

    override fun delete() = real.delete()
}
