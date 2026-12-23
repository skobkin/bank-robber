package skobkin.bankrobber.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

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
}
