package skobkin.bankrobber.storage

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.RandomAccessFile

/**
 * Zeroes the header size of the first record of [table]: SQLite then reads all its columns as NULL,
 * without an error. Nobody may have [file] open, and the records of [table] have to fit on one page.
 */
internal fun zeroFirstRecordHeader(file: File, table: String) = atFirstRecord(file, table) { it.write(0) }

/**
 * Changes the first character of the first column of the first record of [table], a short text, and no index
 * of it. The same limits as for [zeroFirstRecordHeader].
 */
internal fun damageFirstText(file: File, table: String) = atFirstRecord(file, table) {
    // The header holds its own length and the type of each column.
    val header = it.read()
    it.seek(it.filePointer + header - 1)
    it.write('z'.code)
}

/** Calls [damage] with [file] at the header of that record. */
private fun atFirstRecord(file: File, table: String, damage: (RandomAccessFile) -> Unit) {
    val (size, root) = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        DatabaseUtils.longForQuery(db, "PRAGMA page_size", null) to
            DatabaseUtils.longForQuery(db, "SELECT rootpage FROM sqlite_master WHERE name = '$table'", null)
    }
    RandomAccessFile(file, "rw").use {
        val page = (root - 1) * size
        // The pointers to the records follow the eight bytes of the header of a leaf page.
        it.seek(page + 8)
        it.seek(page + it.readUnsignedShort())
        // Before the record stand its length and its row number.
        repeat(2) { _ -> while (it.read() >= 128) {} }
        damage(it)
    }
}

/**
 * Zeroes the first page of [name], a table or an index, so that SQLite takes it for corrupt. Nobody may have
 * [file] open.
 */
internal fun zeroRootPage(file: File, name: String) {
    val (size, root) = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        DatabaseUtils.longForQuery(db, "PRAGMA page_size", null) to
            DatabaseUtils.longForQuery(db, "SELECT rootpage FROM sqlite_master WHERE name = '$name'", null)
    }
    RandomAccessFile(file, "rw").use {
        it.seek((root - 1) * size)
        it.write(ByteArray(size.toInt()))
    }
}
