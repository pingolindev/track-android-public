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

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * The database is encrypted with its passphrase, and a database from an earlier version gets that key without
 * losing anything, whatever goes wrong on the way. The same with SQLCipher itself: DatabaseKeyOnAndroidTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DatabaseKeyTest {

    @get:Rule val folder = TemporaryFolder()

    private val passphrase = ByteArray(32) { (it * 7 + 200).toByte() }
    private val key = DatabaseKey.asKey(passphrase)
    private val zeros = ByteArray(32)
    private val marker = object : DatabaseKey.Marker {
        override var databaseHasItsKey = false
    }
    private lateinit var database: File
    private val copy get() = DatabaseKey.copyOf(database)
    private fun log(of: File = database) = File(of.path + "-wal")

    /** Files standing in for encrypted ones: the key in hex, a line for the version, a line for the rows; a log's rows count too. */
    private inner class FakeFiles : CipherFiles {
        val opened = mutableListOf<String>()
        /** Thrown at the step of this name: "attach", "half" (the copy half written), "log", "read". */
        var failsAt: String? = null
        var failure: Throwable = IOException("no space left")
        var otherContents = false
        var versionNotSet = false
        var logStays = false

        private fun reach(step: String) { if (failsAt == step) throw failure }
        private fun hex(key: ByteArray) = key.joinToString("") { "%02x".format(it) }
        fun make(file: File, key: ByteArray, version: Int, rows: String) = file.writeText("${hex(key)}\n$version\n$rows")
        private fun held(file: File, key: ByteArray): DatabaseContents {
            val (used, version, rows) = file.readText().split("\n")
            if (used != hex(key)) throw IllegalArgumentException("file is not a database")
            val all = rows + (if (file.logText().isEmpty()) "" else "," + file.logText())
            return DatabaseContents(version, listOf("table location"), mapOf("location" to all))
        }
        private fun File.logText() = log(this).takeIf { it.exists() }?.readText().orEmpty()

        override fun opens(file: File, key: ByteArray): Boolean {
            opened += file.name
            return file.readText().lineSequence().first() == hex(key)
        }

        override fun copy(old: File, oldKey: ByteArray, copy: File, key: ByteArray): DatabaseContents {
            reach("attach")
            val held = held(old, oldKey)
            copy.writeText("half")
            File(copy.path + "-journal").writeText("half")
            reach("half")
            File(copy.path + "-journal").delete()
            make(copy, key, if (versionNotSet) 0 else held.version!!.toInt(), held.rows.getValue("location")!!)
            reach("log")
            // The log back into the old database.
            if (!logStays && log(old).exists()) { make(old, oldKey, held.version!!.toInt(), held.rows.getValue("location")!!); log(old).delete() }
            return held
        }

        override fun contents(file: File, key: ByteArray): DatabaseContents {
            reach("read")
            return held(file, key).let { if (otherContents) it.copy(rows = mapOf("location" to "fewer")) else it }
        }

        fun rows(file: File, key: ByteArray) = held(file, key).rows.getValue("location")
    }

    private val files = FakeFiles()
    private fun opening() = DatabaseKey(marker, files).opening(database, passphrase)
    private fun old() {
        files.make(database, zeros, 56, "a,b")
        log().writeText("c")
    }

    @Before fun setUp() { database = File(folder.root, "tracks_database") }

    @Test
    fun `the key is the passphrase in the form SQLCipher derives nothing from`() {
        assertEquals("x'" + passphrase.joinToString("") { "%02x".format(it) } + "'", String(key, Charsets.US_ASCII))
        assertThrows(IllegalArgumentException::class.java) { DatabaseKey.asKey(ByteArray(31)) }
    }

    @Test
    fun `a new database is made with its key`() {
        assertArrayEquals(key, opening())
        assertTrue(marker.databaseHasItsKey)
        assertEquals(emptyList<String>(), files.opened)
    }

    @Test
    fun `an earlier version's database gets its key, the rows still in its log included`() {
        old()
        assertArrayEquals(key, opening())
        assertEquals("a,b,c", files.rows(database, key))
        assertEquals("one file, and nothing under the earlier key left beside it", listOf("tracks_database"), folder.root.list()!!.sorted())
        assertTrue(marker.databaseHasItsKey)
    }

    @Test
    fun `once it has its key nothing is tried again`() {
        old()
        opening()
        files.opened.clear()
        files.failsAt = "attach"
        assertArrayEquals(key, opening())
        assertEquals(emptyList<String>(), files.opened)
    }

    @Test
    fun `a database that has its key is told by opening it when nothing remembers`() {
        files.make(database, key, 56, "a")
        files.failsAt = "attach"
        assertArrayEquals(key, opening())
        assertTrue(marker.databaseHasItsKey)
        assertEquals("a", files.rows(database, key))
    }

    @Test
    fun `a failure at any step keeps the old database, whole, and the next start tries again`() {
        for (step in listOf("attach", "half", "log", "read")) for (failure in listOf(IOException("full"), OutOfMemoryError("full"))) {
            marker.databaseHasItsKey = false
            old()
            files.failsAt = step
            files.failure = failure
            assertArrayEquals("$step: what opens it is still the old key", zeros, opening())
            assertEquals("$step: nothing lost", "a,b,c", files.rows(database, zeros))
            assertFalse("$step: no copy left", copy.exists() || File(copy.path + "-journal").exists())
            assertFalse("$step: not remembered as done", marker.databaseHasItsKey)
            files.failsAt = null
            assertArrayEquals("$step: the next start does it", key, opening())
            assertEquals("a,b,c", files.rows(database, key))
            database.delete()
        }
    }

    @Test
    fun `a copy that isn't the same never takes the database's place`() {
        old()
        files.otherContents = true
        assertArrayEquals(zeros, opening())
        assertEquals("a,b,c", files.rows(database, zeros))
        assertFalse(copy.exists())
    }

    @Test
    fun `a copy without the version is thrown away - Room would empty it as a database of version 0`() {
        old()
        files.versionNotSet = true
        assertArrayEquals(zeros, opening())
        assertFalse(copy.exists())
        assertEquals("a,b,c", files.rows(database, zeros))
        assertEquals("56", files.contents(database, zeros).version)
    }

    @Test
    fun `nothing is replaced while the old database has a log`() {
        old()
        files.logStays = true
        assertArrayEquals(zeros, opening())
        assertEquals("a,b,c", files.rows(database, zeros))
        assertEquals("c", log().readText())
    }

    @Test
    fun `what a killed start left of its copy is thrown away, never used`() {
        old()
        files.make(copy, key, 56, "older rows")
        File(copy.path + "-journal").writeText("half")
        assertArrayEquals(key, opening())
        assertEquals("a,b,c", files.rows(database, key))
        assertEquals(listOf("tracks_database"), folder.root.list()!!.sorted())
    }

    @Test
    fun `no room for a copy - nothing is copied`() {
        files.make(database, zeros, 56, "a")
        val full = object : File(database.path) {
            override fun getParentFile() = object : File(folder.root.path) { override fun getUsableSpace() = 10L }
        }
        files.failsAt = "half"
        files.failure = AssertionError("copied on a full disk")
        assertArrayEquals(zeros, DatabaseKey(marker, files).opening(full, passphrase))
        assertFalse(copy.exists())
        assertEquals("a", files.rows(database, zeros))
    }

    @Test
    fun `a look at the database that fails for now is not an answer`() {
        old()
        val busy = object : CipherFiles by files {
            override fun opens(file: File, key: ByteArray): Boolean = throw IOException("disk")
        }
        assertThrows(IOException::class.java) { DatabaseKey(marker, busy).opening(database, passphrase) }
        assertFalse(marker.databaseHasItsKey)
        assertEquals("a,b,c", files.rows(database, zeros))
    }

    // What SQLCipher is given

    /** SQLCipher's helper as it is: it keeps the array it was given and reads it at every connection. */
    private class KeepsTheArray(val given: ByteArray) : SupportSQLiteOpenHelper {
        val used = mutableListOf<String>()
        override val databaseName = "tracks_database"
        override val writableDatabase get() = connect()
        override val readableDatabase get() = connect()
        private fun connect(): androidx.sqlite.db.SupportSQLiteDatabase { used += String(given, Charsets.US_ASCII); return mockk() }
        override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
        override fun close() = Unit
    }

    private val made = mutableListOf<KeepsTheArray>()

    private fun helper(manager: DatabasePassphraseManager): SupportSQLiteOpenHelper {
        // The database of these tests, wherever the context keeps its own.
        val context = object : android.content.ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getDatabasePath(name: String) = File(folder.root, name)
        }
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("tracks_database")
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        return LazyPassphraseOpenHelperFactory(manager, DatabaseKey(marker, files)) { given, _ -> KeepsTheArray(given).also { made += it } }
            .create(configuration)
    }

    @Test
    fun `while the phone is locked nothing is touched, and the first open after it goes on`() {
        old()
        var locked = true
        val manager = mockk<DatabasePassphraseManager> {
            every { getPassphrase() } answers { if (locked) throw DeviceLockedException("Unlock the phone", IllegalStateException()) else passphrase.copyOf() }
        }
        val helper = helper(manager)
        repeat(3) { assertThrows(DeviceLockedException::class.java) { helper.writableDatabase } }
        assertEquals("a,b,c", files.rows(database, zeros))
        assertEquals(emptyList<String>(), files.opened)
        locked = false
        helper.writableDatabase
        assertEquals(String(key, Charsets.US_ASCII), made.single().used.single())
        assertEquals("a,b,c", files.rows(database, key))
    }

    @Test
    fun `a copy that fails is tried once in a process, not at every open`() {
        old()
        files.failsAt = "half"
        val helper = helper(mockk { every { getPassphrase() } answers { passphrase.copyOf() } })
        repeat(5) { helper.readableDatabase }
        assertEquals(1, files.opened.size)
        assertTrue("the old database is what is open", made.single().given.all { it == 0.toByte() })
    }

    @Test
    fun `every connection is opened with the key, and the array is cleared once the database is closed`() {
        val helper = helper(mockk { every { getPassphrase() } answers { passphrase.copyOf() } })
        assertEquals("nothing before the first open", 0, made.size)
        helper.writableDatabase
        helper.readableDatabase
        assertEquals(List(2) { String(key, Charsets.US_ASCII) }, made.single().used)
        helper.close()
        assertTrue("cleared once it is closed", made.single().given.all { it == 0.toByte() })
        helper.writableDatabase
        assertEquals("opened again with the key", listOf(String(key, Charsets.US_ASCII)), made.last().used)
    }
}
