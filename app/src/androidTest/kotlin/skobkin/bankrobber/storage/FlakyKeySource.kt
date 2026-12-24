package skobkin.bankrobber.storage

import java.security.KeyStoreException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Lets the next lookups fail, the two ways the platform does: no key, or an exception. The key can
 * also be found but [unusable]. A replacement by [create] ends the last two, unless it fails as well.
 */
internal class FlakyKeySource(private val real: KeySource) : KeySource {
    @Volatile var missing = 0

    @Volatile var failing = 0

    @Volatile var lookups = 0

    @Volatile var created = 0

    @Volatile var unusable = false

    @Volatile var createFails = false

    /** Makes [create] return a key that is unusable too. */
    @Volatile var createsUnusable = false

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
        return if (unusable) broken else real.find()
    }

    override fun create(): SecretKey {
        created++
        if (createFails) throw KeyStoreException("unavailable")
        val key = real.create()
        failing = 0
        unusable = createsUnusable
        return if (unusable) broken else key
    }

    override fun delete() = real.delete()

    // Not a length AES has, so no cipher accepts it.
    private val broken = SecretKeySpec(ByteArray(7), "AES")
}
