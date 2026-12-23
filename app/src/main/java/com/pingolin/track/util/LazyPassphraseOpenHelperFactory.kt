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

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * SQLCipher open-helper factory that defers passphrase decryption (a hardware
 * Keystore op) until the database is actually opened, not when the Hilt graph
 * is constructed.
 *
 * Why: a [DatabasePassphraseManager] key made by an earlier version with
 * setUnlockedDeviceRequired(true) stays in use until its first unlocked open
 * moves it. If the OS cold-launches the app while the phone is locked (after
 * an APK update, deep-doze kill, or reboot), eagerly calling
 * [DatabasePassphraseManager.getPassphrase] inside provideDatabase crashes the
 * app at start and tracking never recovers. Deferring the call lets the Hilt
 * graph finish so the foreground service can start; the first DB access may
 * still fail with [DeviceLockedException], but the app survives and resumes
 * once unlocked.
 */
class LazyPassphraseOpenHelperFactory internal constructor(
    private val passphraseManager: DatabasePassphraseManager,
    private val databaseKey: DatabaseKey,
    /** SQLCipher's helper, given the key it opens with (a seam for the tests, which have no native library). */
    private val helperWith: (ByteArray, SupportSQLiteOpenHelper.Configuration) -> SupportSQLiteOpenHelper,
) : SupportSQLiteOpenHelper.Factory {

    constructor(passphraseManager: DatabasePassphraseManager) : this(
        passphraseManager,
        DatabaseKey(passphraseManager),
        { key, configuration -> SupportOpenHelperFactory(key).create(configuration) },
    )

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        LazyOpenHelper(configuration)

    private inner class LazyOpenHelper(
        private val config: SupportSQLiteOpenHelper.Configuration
    ) : SupportSQLiteOpenHelper {

        @Volatile private var delegate: SupportSQLiteOpenHelper? = null
        @Volatile private var writeAheadLoggingEnabled: Boolean = false
        /** The array [delegate] opens every connection with. */
        private var key: ByteArray? = null

        override val databaseName: String?
            get() = config.name

        override val readableDatabase: SupportSQLiteDatabase
            get() = requireDelegate().readableDatabase

        override val writableDatabase: SupportSQLiteDatabase
            get() = requireDelegate().writableDatabase

        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            writeAheadLoggingEnabled = enabled
            delegate?.setWriteAheadLoggingEnabled(enabled)
        }

        override fun close() {
            synchronized(this) {
                delegate?.close()
                delegate = null
                key?.fill(0)
                key = null
            }
        }

        private fun requireDelegate(): SupportSQLiteOpenHelper {
            delegate?.let { return it }
            synchronized(this) {
                delegate?.let { return it }
                val passphrase = passphraseManager.getPassphrase()
                val opening = try {
                    databaseKey.opening(config.context.getDatabasePath(requireNotNull(config.name)), passphrase)
                } finally {
                    DatabasePassphraseManager.clearPassphraseBytes(passphrase)
                }
                // SQLCipher keeps this array, not a copy, and reads it again for every connection it opens. So it
                // stays as it is until the database is closed: [close] clears it, nothing earlier.
                key = opening
                val d = helperWith(opening, config)
                d.setWriteAheadLoggingEnabled(writeAheadLoggingEnabled)
                delegate = d
                return d
            }
        }
    }
}
