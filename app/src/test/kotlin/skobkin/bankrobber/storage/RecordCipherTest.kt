package skobkin.bankrobber.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.spec.SecretKeySpec

class RecordCipherTest {
    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = RecordCipher(newKey())
    private val plain = "Оплата 100\u00a0₽".toByteArray()

    private fun seal() = cipher.encrypt(plain, RecordPurpose.PAYLOAD, "a")

    @Test
    fun roundTrips() {
        assertArrayEquals(plain, cipher.decrypt(seal(), RecordPurpose.PAYLOAD, "a"))
        val empty = cipher.encrypt(ByteArray(0), RecordPurpose.COMMENT, "a")
        assertArrayEquals(ByteArray(0), cipher.decrypt(empty, RecordPurpose.COMMENT, "a"))
    }

    @Test
    fun usesAFreshNonceEveryTime() {
        val first = seal()
        val second = seal()
        assertFalse(first.copyOfRange(2, 14).contentEquals(second.copyOfRange(2, 14)))
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun rejectsTampering() {
        val blob = seal()
        for (index in listOf(2, 14, blob.size - 1)) {
            val changed = blob.clone().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows(AEADBadTagException::class.java) { cipher.decrypt(changed, RecordPurpose.PAYLOAD, "a") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            cipher.decrypt(blob.copyOf(5), RecordPurpose.PAYLOAD, "a")
        }
    }

    @Test
    fun treatsDamagedLengthsAsABadRecord() {
        val blob = seal()
        val wrongNonceLength = blob.clone().also { it[1] = 13 }
        for (damaged in listOf(wrongNonceLength, blob.copyOf(2 + 12 + 15))) {
            assertThrows(IllegalArgumentException::class.java) {
                cipher.decrypt(damaged, RecordPurpose.PAYLOAD, "a")
            }
        }
    }

    @Test
    fun bindsToEventPurposeAndKey() {
        val blob = seal()
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(blob, RecordPurpose.PAYLOAD, "b") }
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(blob, RecordPurpose.COMMENT, "a") }
        assertThrows(AEADBadTagException::class.java) {
            RecordCipher(newKey()).decrypt(blob, RecordPurpose.PAYLOAD, "a")
        }
    }

    /** Stored events must stay readable: these values were written by the first released cipher. */
    @Test
    fun decryptsEventValuesWrittenEarlier() {
        val fixed = RecordCipher(SecretKeySpec(ByteArray(32) { it.toByte() }, "AES"))
        val id = "7f1c2a9e-3b4d-4c5e-8f60-112233445566"
        val blobs = mapOf(
            RecordPurpose.PAYLOAD to
                "010c70e42023229cf7351cd2d2d45af5969189d91e7bdb4f34941a6652adcdd77c8c0040f59da41897dad7d5f3b5ddbdf1d4d6",
            RecordPurpose.COMMENT to
                "010ca81fa02fa17a646835aa8089147ed406688a245d127b40f67d70f7716e549c8c72de084bfc1e2fda9679aeaccd7e4e6b03",
        )
        for ((purpose, hex) in blobs) {
            val blob = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            assertArrayEquals(plain, fixed.decrypt(blob, purpose, id))
        }
    }

    @Test
    fun bindsFinanceValuesToTheirEntityType() {
        val kinds = listOf(
            RecordPurpose.INSTITUTION,
            RecordPurpose.ACCOUNT,
            RecordPurpose.CARD,
            RecordPurpose.CURRENCY,
            RecordPurpose.TRANSACTION,
            RecordPurpose.PROCESSING,
            RecordPurpose.DECISION,
        )
        for (written in kinds) {
            val blob = cipher.encrypt(plain, written, "a")
            assertArrayEquals(plain, cipher.decrypt(blob, written, "a"))
            for (read in RecordPurpose.entries - written) {
                assertThrows(AEADBadTagException::class.java) { cipher.decrypt(blob, read, "a") }
            }
        }
    }
}
