package skobkin.bankrobber.storage

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The names are part of what is authenticated, so they must never change. */
enum class RecordPurpose { PAYLOAD, COMMENT, INSTITUTION, ACCOUNT, CARD, CURRENCY, TRANSACTION, RULE, PROCESSING, DECISION }

/**
 * AES-GCM for single database values. A value only decrypts for the record and purpose it was written
 * for. Blob layout: version, nonce length, nonce, ciphertext with tag.
 */
class RecordCipher(private val key: SecretKey) {
    fun encrypt(plaintext: ByteArray, purpose: RecordPurpose, recordId: String): ByteArray {
        // No parameters: the provider generates the nonce, as Keystore keys require.
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad(purpose, recordId))
        val ciphertext = cipher.doFinal(plaintext)
        val iv = cipher.iv
        return byteArrayOf(VERSION, iv.size.toByte()) + iv + ciphertext
    }

    /**
     * Throws [javax.crypto.AEADBadTagException] or [IllegalArgumentException] when the value itself
     * is bad. Anything else means the key could not be used.
     */
    fun decrypt(blob: ByteArray, purpose: RecordPurpose, recordId: String): ByteArray {
        require(blob.size > HEADER && blob[0] == VERSION) { "Unknown record format" }
        val ivLength = blob[1].toInt()
        // Checked here because the Keystore reports these like a failure of its own.
        require(ivLength == IV_BYTES && blob.size >= HEADER + IV_BYTES + TAG_BITS / 8) { "Damaged record" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, HEADER, ivLength))
        cipher.updateAAD(aad(purpose, recordId))
        return cipher.doFinal(blob, HEADER + ivLength, blob.size - HEADER - ivLength)
    }

    private fun aad(purpose: RecordPurpose, recordId: String): ByteArray =
        "bankrobber/v1|${purpose.name}|$recordId".toByteArray(Charsets.UTF_8)

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val HEADER = 2
        const val TAG_BITS = 128
        const val IV_BYTES = 12
    }
}
