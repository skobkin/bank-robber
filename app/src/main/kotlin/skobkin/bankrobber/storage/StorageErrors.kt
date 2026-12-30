package skobkin.bankrobber.storage

import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import javax.crypto.AEADBadTagException

/** Records exist but their key is gone. */
class KeyLostException : IllegalStateException("The encryption key is missing")

/** The Android Keystore failed; the records themselves are not known to be bad. */
class KeystoreUnavailableException(cause: Throwable) : IllegalStateException("The Keystore failed", cause)

/** The database cannot be changed, or not even be opened for it: no space, I/O, a read-only file or a lock. */
class NotWritableException(cause: Throwable) : IllegalStateException("The database cannot be written", cause)

internal fun problemOf(error: Exception): StorageProblem = when (error) {
    is KeyLostException -> StorageProblem.KEY_LOST
    is KeystoreUnavailableException -> StorageProblem.KEYSTORE_UNAVAILABLE
    is NotWritableException -> StorageProblem.NOT_WRITABLE
    else -> StorageProblem.DATABASE_UNAVAILABLE
}

/** Tells a failure of the key apart from a bad record, which is left to the caller. */
internal inline fun <T> keystore(block: () -> T): T = try {
    block()
} catch (e: AEADBadTagException) {
    throw e
} catch (e: IllegalArgumentException) {
    throw e
} catch (e: Exception) {
    throw KeystoreUnavailableException(e)
}

/** No space, I/O, a read-only file or a lock: nothing is wrong with what the database holds. */
internal fun SQLiteException.failsToWrite(): Boolean = this is SQLiteFullException ||
    this is SQLiteDiskIOException || this is SQLiteReadOnlyDatabaseException || this is SQLiteDatabaseLockedException

/** Other errors, such as corruption, leave the database unavailable rather than read-only. */
internal inline fun <T> writing(block: () -> T): T = try {
    block()
} catch (e: SQLiteException) {
    throw if (e.failsToWrite()) NotWritableException(e) else e
}
