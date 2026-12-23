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

package com.pingolin.track.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.pingolin.track.data.local.entity.DestinationEntity
import com.pingolin.track.data.local.entity.MemberNotSharingSeenEntity
import com.pingolin.track.data.local.entity.PendingChangeEntity
import com.pingolin.track.data.local.entity.PlaceAlertShownEntity
import com.pingolin.track.data.local.entity.SosAlertEntity
import com.pingolin.track.data.local.entity.sendsBatteryLevel
import com.pingolin.track.data.local.entity.sendsBubble
import com.pingolin.track.util.CheckInModes
import com.pingolin.track.util.InactivityWatches
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A phone with a version 38 database updates to this build: the migrations from 38
 * to 56 open the database it already has, data and all, the way the app opens it
 * (AppModule: the migrations, and a destructive fallback that would wipe
 * everything without a word if the path were missing). After migrating, Room
 * checks every table against this build's entities and refuses to open on any
 * difference, so a migration that doesn't make exactly Room's tables fails here,
 * not on phones.
 *
 * The version 38 database is made from Room's own statements for that version
 * (test resource room/track-38-schema.sql).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class TrackDatabaseUpgradeTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "upgrade-from-38.db"

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    private fun v38Statements(): List<String> =
        javaClass.classLoader!!.getResourceAsStream("room/track-38-schema.sql")!!.bufferedReader().use { it.readLines() }
            .filter { it.isNotBlank() && !it.startsWith("--") }

    /** A version 38 database: Room's version 38 tables, with a circle and a location kept
     * for it.
     */
    private fun makeVersion38() {
        val statements = v38Statements()
        assertTrue("version 38's identity hash", statements.last().endsWith("VALUES(42, 'd0d02e95edc05ee70458dffa98010ebc')"))
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(38) {
                    override fun onCreate(db: SupportSQLiteDatabase) = statements.forEach { db.execSQL(it) }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.apply {
            execSQL(
                "INSERT INTO circles (id, name, encryptedKey, createdAt, updatedAt, isOwner, keyRotationNeeded, keyVersion) " +
                    "VALUES ('c-1', 'Family', NULL, 1, 2, 1, 0, 3)"
            )
            execSQL(
                "INSERT INTO circle_members (circleId, userId, displayName, role, canSeeRealtime, canSeeHistory, joinedAt) " +
                    "VALUES ('c-1', '$ME', 'Sam', 'owner', 1, 1, 0)"
            )
            execSQL(
                "INSERT INTO queued_circle_locations (circleId, latitude, longitude, timestamp, createdAt) " +
                    "VALUES ('c-1', 51.5, -0.12, 1000, 1000)"
            )
            execSQL(
                "INSERT INTO locations (circleId, userId, deviceId, latitude, longitude, timestamp, isSynced, dayBucket) " +
                    "VALUES ('c-1', '$ME', 'dev-1', 51.5, -0.12, 5000, 1, 0)"
            )
            execSQL(
                "INSERT INTO privacy_settings (circleId, shareRealtime, shareHistory, shareBattery, sharingMode, " +
                    "approximateRadiusMiles, pausedUntil, primaryDeviceId, primaryDevicePseudonym, showAllDevices, updatedAt) " +
                    "VALUES ('c-1', 1, 1, 1, 'paused', 3, 9000, NULL, NULL, 0, 1)"
            )
            execSQL(
                "INSERT INTO destinations (id, userId, circleId, destName, destLatitude, destLongitude, etaDayBucket, " +
                    "notifyArrival, status, startedDayBucket, arrivedDayBucket, createdDayBucket, updatedDayBucket) " +
                    "VALUES ('d-1', '$ME', 'c-1', 'Gym', 51.5, -0.1, NULL, 1, 'active', 20000, NULL, 20000, 20000)"
            )
            execSQL(
                "INSERT INTO sos_alerts (id, circleId, userId, status, latitude, longitude, acknowledgedBy, createdAt, " +
                    "resolvedAt, acknowledgedByMe, dismissedByMe, dismissedAt, acknowledgmentCount) " +
                    "VALUES ('s-1', 'c-1', '$ME', 'active', 37.3349, -122.009, '', 7000, NULL, 0, 0, NULL, 1)"
            )
            execSQL(
                "INSERT INTO inactivity_alerts (id, userId, circleId, targetUserId, timeoutHours, isSelfAlert, notifyPush, " +
                    "notifyEmail, notifyOnReturn, cooldownMinutes, isActive, lastTriggeredDayBucket, dayBucket, clientOnly, targetUserIds) " +
                    "VALUES ('ia-1', '$ME', 'c-1', '$OTHER', 4, 0, 1, 0, 1, 60, 1, NULL, 20000, 0, NULL)"
            )
            execSQL(
                "INSERT INTO local_inactivity_events (id, inactivityAlertId, circleId, targetUserId, targetDisplayName, timeoutHours, " +
                    "inactiveSeconds, triggeredAt, triggeredDayBucket, resolvedAt) " +
                    "VALUES ('local-inact:ia-1:$OTHER:9000', 'ia-1', 'c-1', '$OTHER', 'Bo', 4, 18000, 9000, 0, NULL)"
            )
        }
        helper.close()
    }

    private fun identityHash(db: TrackDatabase): String =
        db.openHelper.readableDatabase.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { c ->
            c.moveToFirst()
            c.getString(0)
        }

    @Test
    fun `a version 38 database opens after the update, keeps its data and takes changes waiting to sync`() = runTest {
        makeVersion38()

        val db = Room.databaseBuilder(context, TrackDatabase::class.java, name)
            .fallbackToDestructiveMigration(true)
            .addMigrations(
                TrackDatabase.MIGRATION_38_39, TrackDatabase.MIGRATION_39_40, TrackDatabase.MIGRATION_40_41,
                TrackDatabase.MIGRATION_41_42, TrackDatabase.MIGRATION_42_43, TrackDatabase.MIGRATION_43_44,
                TrackDatabase.MIGRATION_44_45, TrackDatabase.MIGRATION_45_46, TrackDatabase.MIGRATION_46_47,
                TrackDatabase.MIGRATION_47_48, TrackDatabase.MIGRATION_48_49, TrackDatabase.MIGRATION_49_50,
                TrackDatabase.MIGRATION_50_51, TrackDatabase.MIGRATION_51_52, TrackDatabase.MIGRATION_52_53,
                TrackDatabase.MIGRATION_53_54, TrackDatabase.MIGRATION_54_55, TrackDatabase.MIGRATION_55_56,
            )
            .allowMainThreadQueries()
            .build()
        try {
            // Opening migrates and validates: a table Room doesn't expect throws here.
            assertEquals(56, db.openHelper.readableDatabase.version)
            assertNotEquals("the schema is this build's now", "d0d02e95edc05ee70458dffa98010ebc", identityHash(db))

            // What the version 38 database kept is still there (a destructive
            // fallback would wipe it).
            assertEquals("Family", db.circleDao().getById("c-1")?.name)
            assertEquals(3, db.circleDao().getById("c-1")?.keyVersion)
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM queued_circle_locations").use { c ->
                c.moveToFirst()
                assertEquals(1, c.getInt(0))
            }

            // And the new tables work.
            val change = PendingChangeEntity(
                id = "ch-1", account = "me", circleId = "c-1", kind = "CHECK_IN", inputs = "{}",
                createdAt = 1, expiresAt = 2, state = "waiting",
            )
            db.pendingChangeDao().insert(change)
            assertEquals(listOf(change), db.pendingChangeDao().forAccount("me"))

            // A destination kept from before v40 has no creator: it isn't this account's until a
            // list refresh fills it in, and then it is.
            val kept = db.destinationDao().getById("d-1")!!
            assertEquals("Gym", kept.destName)
            assertNull(kept.creatorId)
            assertEquals(DestinationEntity.Ownership.UNKNOWN, kept.ownership(ME))
            assertFalse(kept.isMine(ME))
            db.destinationDao().insert(kept.copy(creatorId = ME))
            assertTrue(db.destinationDao().getById("d-1")!!.isMine(ME))

            // A location kept from before v41 is history until a fetch decides it again: kept,
            // and never a marker.
            val cached = db.locationDao().getByTimeRange("c-1", 0, 10_000).single()
            assertFalse(cached.keyCurrent)
            assertEquals(emptyList<Any>(), db.locationDao().observeLatestByCircle("c-1").first())
            db.locationDao().insert(cached.copy(id = 0, timestamp = 6000, keyCurrent = true))
            assertEquals(listOf(6000L), db.locationDao().observeLatestByCircle("c-1").first().map { it.timestamp })

            // A member kept from before v42 is named by words that may be the server's until the next
            // member refresh decides it: no SOS alarm names them meanwhile.
            val member = db.circleMemberDao().get("c-1", ME)!!
            assertEquals("Sam", member.displayName)
            assertFalse(member.nameOpened)

            // A member kept from before v43 reads as sharing until the next member refresh says
            // otherwise, and a refresh's answer is kept.
            assertNull(member.locationSharing)
            assertNull(member.sharingPausedUntil)
            db.circleMemberDao().replaceForCircle("c-1", listOf(member.copy(locationSharing = "paused", sharingPausedUntil = 9_000L)))
            val paused = db.circleMemberDao().get("c-1", ME)!!
            assertEquals("paused", paused.locationSharing)
            assertEquals(9_000L, paused.sharingPausedUntil)

            // A member kept from before v48 shows their history until the next member refresh says
            // otherwise, and a refresh's answer is kept.
            assertNull(paused.historySharing)
            db.circleMemberDao().replaceForCircle("c-1", listOf(paused.copy(historySharing = "off")))
            assertEquals("off", db.circleMemberDao().get("c-1", ME)!!.historySharing)

            // A pause kept from before v44 goes back to exact until the next privacy sync says
            // which mode it held before, and a sync's answer is kept.
            val pause = db.privacySettingDao().get("c-1")!!
            assertEquals(3, pause.approximateRadiusMiles)
            assertNull(pause.modeBeforePause)
            assertFalse(pause.sendsBubble())
            db.privacySettingDao().insert(pause.copy(modeBeforePause = "approximate"))
            val synced = db.privacySettingDao().get("c-1")!!
            assertEquals("approximate", synced.modeBeforePause)
            assertTrue(synced.sendsBubble())

            // A privacy row kept from before v46 doesn't know "Allow alerts on me" yet: read as allowed,
            // so its battery switch alone decides, until a refresh says; and that is kept.
            assertNull(synced.allowAlertsOnMe)
            assertTrue(synced.sendsBatteryLevel())
            db.privacySettingDao().insert(synced.copy(allowAlertsOnMe = false))
            assertEquals(false, db.privacySettingDao().get("c-1")!!.allowAlertsOnMe)
            assertFalse(db.privacySettingDao().get("c-1")!!.sendsBatteryLevel())

            // An SOS kept from before v45 keeps its position, read as taken when it was sent, until a
            // refresh brings what was sealed; and that is kept.
            val sos = db.sosAlertDao().getById("s-1")!!
            assertEquals(37.3349, sos.latitude!!, 0.0)
            assertEquals(7000L, sos.createdAt)
            assertNull(sos.fixAt)
            assertNull(sos.accuracy)
            assertNull(sos.positionState)
            db.sosAlertDao().insert(sos.copy(fixAt = 6000L, accuracy = 12.0))
            assertEquals(6000L, db.sosAlertDao().getById("s-1")!!.fixAt)
            db.sosAlertDao().insert(sos.copy(latitude = null, longitude = null, positionState = SosAlertEntity.POSITION_PENDING))
            assertEquals(SosAlertEntity.POSITION_PENDING, db.sosAlertDao().getById("s-1")!!.positionState)

            // v47's notes of members not sharing start empty, and take one.
            assertNull(db.memberNotSharingSeenDao().get("c-1", ME))
            db.memberNotSharingSeenDao().put(MemberNotSharingSeenEntity("c-1", ME, 8000L))
            assertEquals(8000L, db.memberNotSharingSeenDao().get("c-1", ME))

            // v49's place-alert notifications in the shade start empty, take one, and pair it once.
            val shown = PlaceAlertShownEntity(
                notificationId = "n-1", kind = PlaceAlertShownEntity.KIND_SERVER, placeId = "p-1", userId = ME,
                transition = null, eventAt = 7000L, shownAt = 7100L, consumed = false,
            )
            assertEquals(emptyList<PlaceAlertShownEntity>(), db.placeAlertShownDao().unpaired(PlaceAlertShownEntity.KIND_SERVER, "p-1", ME))
            assertTrue(db.placeAlertShownDao().insert(shown) != -1L)
            assertEquals(-1L, db.placeAlertShownDao().insert(shown))
            assertEquals(listOf(shown), db.placeAlertShownDao().unpaired(PlaceAlertShownEntity.KIND_SERVER, "p-1", ME))
            db.placeAlertShownDao().consume("n-1")
            assertEquals(emptyList<PlaceAlertShownEntity>(), db.placeAlertShownDao().unpaired(PlaceAlertShownEntity.KIND_SERVER, "p-1", ME))

            // An inactivity alert kept from before v50 watches location updates, as every one did
            // then, and has no start; a check-in rule is kept with both.
            val rule = db.inactivityAlertDao().getById("ia-1")!!
            assertEquals(4, rule.timeoutHours)
            assertTrue(rule.notifyOnReturn)
            assertEquals(InactivityWatches.LOCATION, rule.watches)
            assertNull(rule.armedAt)
            db.inactivityAlertDao().insert(rule.copy(id = "ia-2", watches = InactivityWatches.CHECK_IN, armedAt = 8000L, notifyOnReturn = false))
            val checkIn = db.inactivityAlertDao().getById("ia-2")!!
            assertEquals(InactivityWatches.CHECK_IN, checkIn.watches)
            assertEquals(8000L, checkIn.armedAt)
            // And its lapse is a location one, still open; a missed check-in's is kept with its start.
            val lapse = db.localInactivityEventDao().getOpen("ia-1", OTHER)!!
            assertEquals(InactivityWatches.LOCATION, lapse.watches)
            assertNull(lapse.silentSince)
            db.localInactivityEventDao().insert(lapse.copy(id = "l-2", inactivityAlertId = "ia-2", watches = InactivityWatches.CHECK_IN, silentSince = 7000L))
            assertEquals(7000L, db.localInactivityEventDao().getOpen("ia-2", OTHER)!!.silentSince)

            // v51: a check-in rule kept from before says no kind (one-time) and has no schedule, and
            // doesn't follow the phone; a scheduled one is kept with its schedule, and a missed
            // check-in with its time as set.
            assertNull(checkIn.checkInMode)
            assertNull(checkIn.scheduleDays)
            assertNull(checkIn.scheduleTz)
            assertTrue(!checkIn.scheduleTzFollowsPhone)
            db.inactivityAlertDao().insert(
                checkIn.copy(
                    id = "ia-3", checkInMode = CheckInModes.SCHEDULED, scheduleDays = 0b001_1111, scheduleDueMinute = 21 * 60,
                    scheduleFromMinute = 18 * 60, scheduleTz = "America/New_York", scheduleTzFollowsPhone = true,
                )
            )
            val scheduled = db.inactivityAlertDao().getById("ia-3")!!
            assertEquals(CheckInModes.SCHEDULED, scheduled.checkInMode)
            assertEquals(0b001_1111, scheduled.scheduleDays)
            assertEquals(21 * 60, scheduled.scheduleDueMinute)
            assertEquals(18 * 60, scheduled.scheduleFromMinute)
            assertEquals("America/New_York", scheduled.scheduleTz)
            assertTrue(scheduled.scheduleTzFollowsPhone)
            assertNull(db.localInactivityEventDao().getOpen("ia-2", OTHER)!!.dueMinute)
            db.localInactivityEventDao().insert(lapse.copy(id = "l-3", inactivityAlertId = "ia-3", watches = InactivityWatches.CHECK_IN, silentSince = 7000L, dueMinute = 21 * 60))
            assertEquals(21 * 60, db.localInactivityEventDao().getOpen("ia-3", OTHER)!!.dueMinute)
            // The check-in rules' clean-up finds every open missed check-in, and no location lapse.
            assertEquals(setOf("l-2", "l-3"), db.localInactivityEventDao().getOpenByWatches(InactivityWatches.CHECK_IN).map { it.id }.toSet())

            // MIGRATION_51_52: a member's fix keeps its privacy zone mark; a fix without one reads null.
            val zoneFix = com.pingolin.track.data.local.entity.LocationEntity(
                circleId = "c-1", userId = OTHER, deviceId = "d-z", latitude = 52.52, longitude = 13.405,
                altitude = null, speed = null, heading = null, accuracy = 500.0, batteryLevel = null,
                timestamp = 9000L, zoneLocked = true,
            )
            db.locationDao().insertAll(listOf(zoneFix, zoneFix.copy(deviceId = "d-n", timestamp = 9001L, zoneLocked = null)))
            db.openHelper.readableDatabase.query("SELECT zoneLocked FROM locations WHERE deviceId IN ('d-z', 'd-n') ORDER BY timestamp").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
                assertTrue(c.moveToNext())
                assertTrue(c.isNull(0))
            }

            // MIGRATION_52_53: a member kept from before is neither hidden from this account nor hidden from by it,
            // until the next member refresh; a refreshed row keeps both.
            db.openHelper.readableDatabase.query("SELECT locationHiddenFromYou, yourLocationHidden FROM circle_members").use { c ->
                while (c.moveToNext()) {
                    assertEquals(0, c.getInt(0))
                    assertEquals(0, c.getInt(1))
                }
            }
            db.circleMemberDao().insert(
                com.pingolin.track.data.local.entity.CircleMemberEntity(
                    circleId = "c-1", userId = OTHER, displayName = "Kid", role = "member", joinedAt = 0,
                    locationHiddenFromYou = true, yourLocationHidden = false,
                )
            )
            db.circleMemberDao().setYourLocationHidden("c-1", OTHER, true)
            val kid = db.circleMemberDao().get("c-1", OTHER)!!
            assertTrue(kid.locationHiddenFromYou)
            assertTrue(kid.yourLocationHidden)

            // MIGRATION_53_54: a member kept from before has no moment their history starts from until the
            // next member refresh; a refreshed row keeps the one the server sent.
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM circle_members WHERE historyShownFrom IS NOT NULL AND userId != '$OTHER'").use { c ->
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
            }
            assertEquals(null, kid.historyShownFrom)
            db.circleMemberDao().insert(kid.copy(historyShownFrom = "2026-12-13T09:14:05.120Z"))
            assertEquals("2026-12-13T09:14:05.120Z", db.circleMemberDao().get("c-1", OTHER)!!.historyShownFrom)

            // MIGRATION_54_55: a place can say when it moved, and none has until this phone sees it move.
            val place = com.pingolin.track.data.local.entity.PlaceEntity(
                id = "p-new", circleId = "self", name = "Home", address = null, latitude = 1.0, longitude = 2.0, radius = 150,
                icon = null, color = null, createdAt = 0, updatedAt = 0,
            )
            db.placeDao().upsert(place)
            assertNull(db.placeDao().getById("p-new")!!.movedAt)
            db.placeDao().upsert(place.copy(movedAt = 1_800_000_000_000L))
            assertEquals(1_800_000_000_000L, db.placeDao().getById("p-new")!!.movedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun `the app opens with every migration from version 38 to this build's`() {
        // AppModule's list, read from its source: a migration left out of it is the destructive
        // fallback on every phone that updates.
        val module = java.io.File("src/main/java/com/pingolin/track/di/AppModule.kt").readText()
        for (from in 38 until 56) {
            assertTrue("MIGRATION_${from}_${from + 1}", module.contains("TrackDatabase.MIGRATION_${from}_${from + 1}"))
        }
        val database = java.io.File("src/main/java/com/pingolin/track/data/local/TrackDatabase.kt").readText()
        assertTrue(database.contains("    version = 56,"))
    }

    @Test
    fun `this phone's place rows from before say their crossing after the update, and no other row does`() {
        val own = "local-place:$OTHER:$ME:enter:1700000000000"
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context).name(null)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(55) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) =
                        db.execSQL("CREATE TABLE notifications (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL)")
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build(),
        )
        helper.writableDatabase.use { db ->
            for (id in listOf(own, "local-place-moved:p:1", "local-inact:a:b:1", "n-1")) db.execSQL("INSERT INTO notifications VALUES ('$id', 't')")
            TrackDatabase.MIGRATION_55_56.migrate(db)
            db.query("SELECT id, crossings, dismissed FROM notifications").use { c ->
                while (c.moveToNext()) {
                    assertEquals(if (c.getString(0) == own) "$OTHER,$ME,enter,1700000000000" else null, c.getString(1))
                    assertEquals(0, c.getInt(2))
                }
            }
        }
        assertEquals(
            com.pingolin.track.domain.placealerts.CrossingKey(OTHER, ME, true, 1_700_000_000_000L),
            com.pingolin.track.domain.placealerts.CrossingKey.read("$OTHER,$ME,enter,1700000000000").single(),
        )
    }

    private companion object {
        const val ME = "a1b2c3d4-0000-4000-8000-00000000000e"
        const val OTHER = "b0b00000-0000-4000-8000-00000000b0b0"
    }
}
