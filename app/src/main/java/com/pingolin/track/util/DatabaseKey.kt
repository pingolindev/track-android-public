/*
 * Copyright (c) 2026 Pingolin LLC
 * This file is part of Pingolin Track.
 *
 * Pingolin Track is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Pingolin Track is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Pingolin Track. If not, see <https://www.gnu.org/licenses/>.
 */

package com.pingolin.track.util

import android.system.Os
import android.system.OsConstants
import android.util.Log
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import java.io.File
import java.io.IOException

/**
 * The key the database on this phone is encrypted with, and how the database of an earlier version gets it.
 *
 * The passphrase is 32 random bytes, so SQLCipher is given it as the key itself (`x'<64 hex>'`). Given as a
 * passphrase it goes through 256,000 rounds of PBKDF2 for every connection, up to a second each on a slow phone, and
 * comes out no stronger: there is nothing in it to guess.
 *
 * A database from an earlier version has another key. It gets its own at its first open here, with everything in it.
 * That is done once: [Marker] remembers it, and a database made by this version has its key from the start.
 * The three steps:
 *
 * 1. Everything in it, its write-ahead log included, is copied into a new file beside it, under the key.
 * 2. The new file is read back and compared with the old one: the same tables, as many rows in each, the same version.
 * 3. The new file takes the old one's name, in one step.
 *
 * Until step 3 the old database stays whole, and after it the new one is, so a killed process or a full disk loses
 * nothing: the copy goes, this start uses the old database as it is, and the next start tries again.
 */
internal class DatabaseKey(
    private val marker: Marker,
    private val files: CipherFiles = SqlCipherFiles,
) {

    /** Remembers that the database is under its key, so only the first start has to find out. */
    interface Marker {
        var databaseHasItsKey: Boolean
    }

    /**
     * What opens [database] now. That is its key, except when an earlier version's database couldn't be given it
     * this time: then the key that version used.
     *
     * SQLCipher keeps the array: whoever hands it over must leave it as it is while the database is open.
     */
    fun opening(database: File, passphrase: ByteArray): ByteArray {
        val key = asKey(passphrase)
        if (marker.databaseHasItsKey) return key
        val copy = copyOf(database)
        // From a start that ended while it copied. The database itself is whole.
        copy.deleteWithLogs()
        if (!database.exists() || files.opens(database, key)) {
            marker.databaseHasItsKey = true
            return key
        }
        val zeros = ByteArray(passphrase.size)
        try {
            giveKey(database, zeros, copy, key)
        } catch (e: Throwable) {
            // The class only: a message could name a key.
            Log.w(TAG, "The database keeps its earlier key for now: ${e.javaClass.simpleName}")
            runCatching { copy.deleteWithLogs() }
            return zeros
        }
        marker.databaseHasItsKey = true
        Log.i(TAG, "The database is under its key now")
        return key
    }

    private fun giveKey(database: File, zeros: ByteArray, copy: File, key: ByteArray) {
        val folder = requireNotNull(database.parentFile)
        if (folder.usableSpace < 2 * (database.length() + database.log().length())) throw IOException("no room for a copy")
        val held = files.copy(database, zeros, copy, key)
        check(files.contents(copy, key) == held) { "the copy is not the same" }
        // A log beside the new file would be read as its own. The old one's is empty by now, or nothing is replaced.
        check(database.log().length() == 0L) { "the old database still has a log" }
        database.logs().forEach { check(!it.exists() || it.delete()) { "a log stayed" } }
        check(copy.renameTo(database)) { "the copy did not take its place" }
        // The new name has to survive a power cut before anything is written under it.
        runCatching {
            val open = Os.open(folder.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(open) } finally { Os.close(open) }
        }
    }

    companion object {
        private const val TAG = "DatabaseKey"

        /** The copy an earlier version's database is moved with; there only while it is made. */
        fun copyOf(database: File) = File(database.path + "-new")

        /** [passphrase] in the form SQLCipher takes as a key and derives nothing from. */
        internal fun asKey(passphrase: ByteArray): ByteArray {
            require(passphrase.size == KEY_BYTES) { "a key is $KEY_BYTES bytes" }
            val hex = "0123456789abcdef"
            // Written into the array, not through a String, which nothing could clear.
            val key = ByteArray(2 * KEY_BYTES + 3)
            key[0] = 'x'.code.toByte()
            key[1] = '\''.code.toByte()
            passphrase.forEachIndexed { i, b ->
                key[2 + 2 * i] = hex[(b.toInt() shr 4) and 15].code.toByte()
                key[3 + 2 * i] = hex[b.toInt() and 15].code.toByte()
            }
            key[key.size - 1] = '\''.code.toByte()
            return key
        }

        private const val KEY_BYTES = 32

        private fun File.log() = File("$path-wal")
        private fun File.logs() = listOf("-wal", "-shm", "-journal").map { File(path + it) }

        internal fun File.deleteWithLogs() {
            (logs() + this).forEach { if (it.exists()) it.delete() }
        }
    }
}

/** What [DatabaseKey] asks of SQLCipher (a seam for the tests, which have no native library). */
internal interface CipherFiles {
    /** Whether [key] opens [file]. False only for the wrong key; any other failure is thrown. */
    fun opens(file: File, key: ByteArray): Boolean

    /**
     * Copies everything in [old] into the new file [copy], under [key], and answers what [old] holds. [old] stays as
     * it is, but for its log, which goes back into it.
     */
    fun copy(old: File, oldKey: ByteArray, copy: File, key: ByteArray): DatabaseContents

    /** What [file] holds, every page of it read. */
    fun contents(file: File, key: ByteArray): DatabaseContents
}

/** A database's version, its tables, indices and triggers as they were declared, and how many rows each table has. */
internal data class DatabaseContents(val version: String?, val declared: List<String?>, val rows: Map<String, String?>)

/** SQLCipher's own. */
internal object SqlCipherFiles : CipherFiles {
    private const val FLAGS = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or
        // No collation of the phone's language to rebuild: nothing here sorts.
        SQLiteDatabase.NO_LOCALIZED_COLLATORS

    /** The library's own handler deletes a database it finds damaged. */
    private val leaveIt = DatabaseErrorHandler { _, _ -> }

    private fun open(file: File, key: ByteArray, flags: Int): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file.path, key, null, flags, leaveIt, null)

    override fun opens(file: File, key: ByteArray): Boolean = try {
        // With the log on, as the app opens it: without, opening would take the database out of that mode.
        open(file, key, FLAGS or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { it.answer("SELECT count(*) FROM sqlite_master") }
        true
    } catch (e: SQLiteNotADatabaseException) {
        false
    }

    override fun copy(old: File, oldKey: ByteArray, copy: File, key: ByteArray): DatabaseContents =
        open(copy, key, FLAGS).use { db ->
            // The new file is the one opened and the old one is attached to it, so the old one is only read.
            db.execSQL("ATTACH DATABASE ? AS old KEY ?", arrayOf<Any>(old.path, oldKey))
            db.answer("SELECT sqlcipher_export('main', 'old')")
            db.execSQL("PRAGMA main.user_version = ${db.answer("PRAGMA old.user_version")!!.toInt()}")
            val held = db.contents("old")
            // Its log back into it, whole: 0 says nobody else had it open.
            check(db.answer("PRAGMA old.wal_checkpoint(TRUNCATE)") == "0") { "the old database is in use" }
            db.execSQL("DETACH DATABASE old")
            held
        }

    override fun contents(file: File, key: ByteArray): DatabaseContents = open(file, key, FLAGS).use { db ->
        val read = db.answer("PRAGMA quick_check(1)")
        check(read == "ok") { "the copy can't be read" }
        db.contents("main")
    }

    private fun SQLiteDatabase.contents(name: String): DatabaseContents {
        val tables = answers("SELECT name FROM $name.sqlite_master WHERE type = 'table' ORDER BY name").filterNotNull()
        return DatabaseContents(
            version = answer("PRAGMA $name.user_version"),
            declared = answers("SELECT type || ' ' || name || ' ' || coalesce(sql, '') FROM $name.sqlite_master ORDER BY 1"),
            rows = tables.associateWith { answer("SELECT count(*) FROM $name.\"${it.replace("\"", "\"\"")}\"") },
        )
    }

    private fun SQLiteDatabase.answers(query: String): List<String?> = rawQuery(query, null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    private fun SQLiteDatabase.answer(query: String): String? = answers(query).firstOrNull()
}
