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

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * What is in the database file, with SQLCipher itself: it is encrypted with the passphrase, and a database from
 * an earlier version comes out of its first open whole and under its key. The steps and what may go wrong at
 * each: DatabaseKeyTest.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseKeyOnAndroidTest {

    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(app.noBackupFilesDir, "database-key-test")

    /** The app's own database and the key it is sealed with are never touched: everything is in [folder]. */
    private val context = object : ContextWrapper(app) {
        override fun getApplicationInfo() = ApplicationInfo(super.getApplicationInfo()).apply { dataDir = folder.path }
        override fun getDatabasePath(name: String) = File(File(folder, "databases").apply { mkdirs() }, name)
        override fun getApplicationContext(): Context = this
    }
    private val database get() = context.getDatabasePath("tracks_database")
    private val zeros = ByteArray(32)

    private object Vault : DbKeyVault {
        val keys = mutableMapOf<String, SecretKey>()
        override fun key(alias: String) = keys[alias]
        override fun create(alias: String): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { keys[alias] = it }
        override fun delete(alias: String) { keys.remove(alias) }
    }
    private object Unlocked : ScreenLock { override val isLocked = false }

    private fun manager() = DatabasePassphraseManager(
        context, { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }, Vault, Unlocked,
    )

    private val callback = object : SupportSQLiteOpenHelper.Callback(56) {
        override fun onCreate(db: SupportSQLiteDatabase) = fill(db)
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            throw AssertionError("the version was lost: $oldVersion")
    }

    private fun configuration() = SupportSQLiteOpenHelper.Configuration.builder(context).name("tracks_database").callback(callback).build()

    /** As the app opens its database. */
    private fun opened(): SupportSQLiteOpenHelper =
        LazyPassphraseOpenHelperFactory(manager()).create(configuration()).apply { setWriteAheadLoggingEnabled(true) }

    /**
     * As a phone with an earlier version has it: a passphrase stored, and the database under that version's key.
     * One row says it is that database, not one made again.
     */
    private fun earlierVersions(): SupportSQLiteOpenHelper {
        manager().getPassphrase()
        val helper = SupportOpenHelperFactory(ByteArray(32)).create(configuration()).apply { setWriteAheadLoggingEnabled(true) }
        helper.writableDatabase.execSQL("INSERT INTO \"pending \"\"change\" VALUES('made by', 'the earlier version')")
        return helper
    }

    private fun assertTheEarlierOne(db: SupportSQLiteDatabase) =
        assertEquals("the earlier version", db.answer("SELECT v FROM \"pending \"\"change\" WHERE k = 'made by'"))

    /** Something of each kind a database can hold. */
    private fun fill(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE location(id INTEGER PRIMARY KEY AUTOINCREMENT, circle TEXT NOT NULL, body BLOB, at INTEGER)")
        db.execSQL("CREATE INDEX location_at ON location(circle, at DESC)")
        db.execSQL("CREATE TABLE \"pending \"\"change\"(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID")
        db.execSQL("CREATE TABLE seen(id INTEGER)")
        db.execSQL("CREATE TRIGGER location_seen AFTER INSERT ON location BEGIN INSERT INTO seen VALUES(new.id); END")
        db.execSQL("CREATE VIEW newest AS SELECT max(at) AS at FROM location")
        db.beginTransaction()
        repeat(500) { db.execSQL("INSERT INTO location(circle, body, at) VALUES(?, ?, ?)", arrayOf<Any?>("c${it % 3}", ByteArray(it % 50) { b -> b.toByte() }, 1000 + it)) }
        db.execSQL("INSERT INTO \"pending \"\"change\" VALUES('crossing', 'waiting é 東京')")
        db.execSQL("DELETE FROM location WHERE id = 500")
        db.setTransactionSuccessful()
        db.endTransaction()
        db.execSQL("ANALYZE")
    }

    private fun SupportSQLiteDatabase.answer(query: String): String? = query(query).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun assertWhole(db: SupportSQLiteDatabase) {
        assertEquals("499", db.answer("SELECT count(*) FROM location"))
        assertEquals("500", db.answer("SELECT count(*) FROM seen"))
        assertEquals("waiting é 東京", db.answer("SELECT v FROM \"pending \"\"change\" WHERE k = 'crossing'"))
        assertEquals("1498", db.answer("SELECT at FROM newest"))
        assertEquals("000102", db.answer("SELECT hex(body) FROM location WHERE id = 54"))
        assertEquals("56", db.answer("PRAGMA user_version"))
        assertEquals("ok", db.answer("PRAGMA integrity_check"))
    }

    @Before @After fun nothingLeft() {
        folder.deleteRecursively()
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        Vault.keys.clear()
    }

    private fun assertUnderItsKey() {
        assertFalse("the earlier key opens the database", SqlCipherFiles.opens(database, zeros))
        assertTrue(SqlCipherFiles.opens(database, DatabaseKey.asKey(manager().getPassphrase())))
        val first = database.inputStream().use { it.readNBytesOf(16) }
        assertFalse("not encrypted at all", String(first, Charsets.US_ASCII).startsWith("SQLite format"))
    }

    private fun java.io.InputStream.readNBytesOf(n: Int) = ByteArray(n).also { read(it) }

    @Test
    fun a_new_database_is_encrypted_with_the_passphrase() {
        opened().use { helper ->
            assertWhole(helper.writableDatabase)
            // Beside a write that is still open, a read takes a connection of its own, made with the same array.
            var beside: String? = null
            helper.writableDatabase.beginTransaction()
            Thread { beside = helper.readableDatabase.answer("SELECT count(*) FROM location") }.apply { start(); join(20_000) }
            helper.writableDatabase.endTransaction()
            assertEquals("499", beside)
        }
        assertUnderItsKey()
    }

    @Test
    fun an_earlier_versions_database_comes_out_whole_and_under_its_key() {
        earlierVersions().use { assertWhole(it.writableDatabase) }
        assertTrue("made as earlier versions made it", SqlCipherFiles.opens(database, zeros))
        repeat(2) { // the first open, and those after it
            opened().use { assertWhole(it.writableDatabase); assertTheEarlierOne(it.writableDatabase) }
            assertUnderItsKey()
            assertEquals("nothing under the earlier key is left beside it", listOf("tracks_database"), database.parentFile!!.list()!!.sorted())
        }
    }

    @Test
    fun the_rows_a_killed_app_left_in_its_log_come_too() {
        val old = earlierVersions()
        old.writableDatabase.answer("PRAGMA wal_autocheckpoint = 0")
        old.writableDatabase.execSQL("INSERT INTO location(circle, body, at) VALUES('late', x'07', 9000)")
        // The files as a killed process leaves them: the database, and the last rows only in its log.
        val left = File(folder, "left").apply { mkdirs() }
        listOf("", "-wal", "-shm").forEach { File(database.path + it).copyTo(File(left, "tracks_database$it")) }
        assertTrue(File(left, "tracks_database-wal").length() > 0)
        old.close()
        left.listFiles()!!.forEach { it.copyTo(File(database.parentFile, it.name), overwrite = true) }

        opened().use {
            assertEquals("9000", it.writableDatabase.answer("SELECT at FROM newest"))
            assertTheEarlierOne(it.writableDatabase)
        }
        assertUnderItsKey()
    }

    @Test
    fun a_damaged_database_is_not_replaced_and_not_deleted() {
        earlierVersions().use { it.writableDatabase.answer("PRAGMA wal_checkpoint(TRUNCATE)") }
        val damaged = database.readBytes()
        // One page in the middle: the copy stops there.
        for (i in 0 until 4096) damaged[(damaged.size / 4096 / 2) * 4096 + i] = 0x55
        database.writeBytes(damaged)
        val manager = manager()
        assertTrue("what it opens with is still what the earlier version used", zeros.contentEquals(DatabaseKey(manager).opening(database, manager.getPassphrase())))
        assertTrue(damaged.contentEquals(database.readBytes()))
        assertEquals(listOf("tracks_database"), database.parentFile!!.list()!!.sorted())
        assertFalse(manager.databaseHasItsKey)
    }

    @Test
    fun a_sign_out_leaves_the_open_database_working_for_the_next_account() {
        val manager = manager()
        val helper = LazyPassphraseOpenHelperFactory(manager).create(configuration()).apply { setWriteAheadLoggingEnabled(true) }
        helper.use {
            val db = it.writableDatabase
            // As a sign-out does it: the rows go and the passphrase with its key, the database stays open.
            db.execSQL("DELETE FROM location")
            manager.clearPassphrase()
            // Then connections nobody has opened yet, all at once, beside a write.
            db.beginTransaction()
            db.execSQL("INSERT INTO location(circle, body, at) VALUES('next account', x'01', 1)")
            val together = java.util.concurrent.CyclicBarrier(3)
            val answers = java.util.Collections.synchronizedList(mutableListOf<String?>())
            val readers = List(3) {
                Thread {
                    helper.readableDatabase.query("SELECT count(*) FROM location").use { rows ->
                        rows.moveToFirst()
                        together.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        answers += rows.getString(0)
                    }
                }.apply { start() }
            }
            readers.forEach { reader -> reader.join() }
            assertEquals(listOf("0", "0", "0"), answers)
            db.setTransactionSuccessful()
            db.endTransaction()
            assertEquals("1", helper.readableDatabase.answer("SELECT count(*) FROM location"))
        }
    }

    @Test
    fun a_database_that_opens_with_neither_is_left_alone() {
        manager().getPassphrase()
        database.writeBytes(ByteArray(8192) { (it * 31).toByte() })
        val before = database.readBytes()
        val e = runCatching { opened().use { it.writableDatabase } }.exceptionOrNull()
        assertTrue("$e", e is SQLiteException && DatabaseUnavailable.isUnavailable(e))
        assertTrue(before.contentEquals(database.readBytes()))
    }

    private companion object { const val PREFS = "database_key_test" }
}
