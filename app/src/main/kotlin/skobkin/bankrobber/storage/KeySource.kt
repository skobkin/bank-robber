package skobkin.bankrobber.storage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Where the record key lives. Functions throw when the key store fails, [find] not reliably so. */
interface KeySource {
    /**
     * Null when there is no such key, on Android 11 and older possibly also when the key store could
     * not be asked. Never creates one.
     */
    fun find(): SecretKey?

    /** Replaces any existing key, so only call it when nothing encrypted with that key is left. */
    fun create(): SecretKey

    fun delete()
}

/** A non-exportable Android Keystore key, usable while the device is locked. */
class KeystoreKeySource(private val alias: String) : KeySource {
    override fun find(): SecretKey? = keyStore().getKey(alias, null) as SecretKey?

    override fun create(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun delete() = keyStore().deleteEntry(alias)

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
    }
}
