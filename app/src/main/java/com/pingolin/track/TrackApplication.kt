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

package com.pingolin.track

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.pingolin.track.util.ConnectivityMonitor
import com.pingolin.track.util.CrashReporter
import com.pingolin.track.util.SessionManager
import com.pingolin.track.util.storeRefusal
import com.pingolin.track.worker.PushTokenSyncWorker
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import uniffi.pingolin_mobile.LogLevel
import uniffi.pingolin_mobile.initLogging
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class TrackApplication : Application(), Configuration.Provider, SingletonImageLoader.Factory {

    // Every root here is dagger.Lazy. Eagerly injecting them puts their
    // whole transitive construction inside super.onCreate(), most of
    // bindApplication on a slow phone. Of all of them, exactly one
    // (mapLibreClient) is needed synchronously in onCreate; the rest are
    // on-demand or already behind a Handler.post, so Lazy stops startup
    // building what it never uses. Re-measure with `atrace -a <pkg>` and
    // Trace.beginSection markers added just for the measurement; do not
    // leave those in the build.
    @Inject
    lateinit var imageLoader: dagger.Lazy<ImageLoader>

    // Coil 3 hands this a PlatformContext (a Context typealias on Android).
    // On demand: Coil asks the first time something loads an image, which is
    // never during startup.
    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoader.get()


    @Inject
    lateinit var sessionManager: dagger.Lazy<SessionManager>

    // AlertHandler is deliberately not injected here: it is a @Singleton
    // with no init block, and TrackUnifiedPushReceiver gets its own through
    // an @EntryPoint when a push actually arrives, so injecting it at
    // startup would only add to what startup pays for.

    @Inject
    lateinit var crashReporter: dagger.Lazy<CrashReporter>

    @Inject
    lateinit var connectivityMonitor: dagger.Lazy<ConnectivityMonitor>

    // Only ever touched inside the force-logout callback below.
    @Inject
    lateinit var locationRepository: dagger.Lazy<com.pingolin.track.domain.repository.LocationRepository>

    // Changes waiting to sync: the gate's watch starts after onCreate, and the
    // force-logout callback stops their job.
    @Inject
    lateinit var pendingChangeTriggers: dagger.Lazy<com.pingolin.track.domain.pending.PendingChangeTriggers>

    @Inject
    lateinit var pendingChangeScheduler: dagger.Lazy<com.pingolin.track.domain.pending.PendingChangeScheduler>

    /** A phone with no push token yet goes on asking for it. */
    @Inject
    lateinit var pushTokenRetry: dagger.Lazy<com.pingolin.track.util.PushTokenRetry>

    /** A help request that hasn't gone: taken up at start, and forgotten at a forced sign-out. */
    @Inject
    lateinit var sosDispatcher: dagger.Lazy<com.pingolin.track.domain.sos.SosDispatcher>

    /** Only for the start-up look at an account's review that this build has never read. */
    @Inject
    lateinit var authRepository: dagger.Lazy<com.pingolin.track.domain.repository.AuthRepository>

    /** Only for the forced sign-out: the opened pictures. */
    @Inject
    lateinit var avatarRepository: dagger.Lazy<com.pingolin.track.domain.repository.AvatarRepository>

    /** That look: off the main thread, and never in a start's way. */
    private val reviewScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Inject
    @Named("mapLibreClient")
    lateinit var mapLibreClient: dagger.Lazy<OkHttpClient>

    // Read only by [workManagerConfiguration], which WorkManager calls on its
    // own first use, not during startup.
    @Inject
    lateinit var workerFactory: dagger.Lazy<HiltWorkerFactory>

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory.get())
            .build()

    companion object {
        /**
         * MapLibre ambient tile cache cap. Matches the iOS app's
         * MapCacheConfig.maximumCacheBytes so the two platforms hold a
         * comparable working set; 256 MiB pushed peak memory past the
         * foreground budget on older hardware, so both use 128 MiB.
         */
        private const val MAP_AMBIENT_CACHE_BYTES = 128L * 1024 * 1024

        const val LOCATION_CHANNEL_ID = "location_tracking"
        const val ALERTS_CHANNEL_ID = "alerts"
        const val SOS_CHANNEL_ID = "sos_emergency"

        /**
         * Place crossings, whichever path found them: the server's push, and the named copy this device
         * makes from its own evaluation (PlaceAlertEvaluator), which replaces the push in place. One channel,
         * so the sound a person picks for place alerts is the one they hear first. The
         * id keeps its old name: a channel's id never changes, or the person's settings
         * are lost. Which path posted is in the notification's extras, `AlertHandler.EXTRA_LOCAL_EVALUATED`,
         * which `adb shell dumpsys notification --noredact` shows.
         */
        const val PLACE_ALERTS_LOCAL_CHANNEL_ID = "place_alerts_local"

        init {
            // Both load on the main thread, at class-init, before onCreate. They
            // are 13 MB together, but their pages are already warm by then: loading
            // them takes about 10 ms on a slow phone. On another thread it would
            // gain nothing, and whatever touches the database or the SDK first would
            // have to wait for it.
            // Load SQLCipher native library (required for sqlcipher-android 4.6.1+)
            System.loadLibrary("sqlcipher")
            System.loadLibrary("pingolin_mobile")
        }

        /** Call whenever the theme preference changes. */
        fun applyThemeMode(themeMode: String) {
            val mode = when (themeMode) {
                SessionManager.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                SessionManager.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    override fun onCreate() {
        // The words PlainText and ApiErrors say, in the phone's language, before anything can fail.
        com.pingolin.track.util.AppWords.install(com.pingolin.track.util.ContextWords(this))
        // super.onCreate() is where Hilt builds the graph and populates the
        // @Inject fields above, not a formality, and the reason those
        // fields are Lazy.
        super.onCreate()
        // SECURITY (privacy): the native SDK logs plaintext coordinates at INFO
        // (e.g. geocoding tracing), and R8 only strips android.util.Log.d/v, not
        // native tracing, so INFO in a release build would leak coordinates into
        // logcat. Gate the SDK log level to WARN in release; keep INFO in debug.
        initLogging(if (BuildConfig.DEBUG) LogLevel.INFO else LogLevel.WARN)
        createNotificationChannels()
        // Retired stores (RetiredStores) go, off the main thread; a purge that fails is
        // tried again at the next launch and sign-in.
        Thread({ com.pingolin.track.util.RetiredStores.purge(this) }, "retired-stores").start()

        // Injected fields are only populated once super.onCreate() has returned and
        // Hilt has run, so every use of an @Inject field in onCreate goes through a
        // post to the main looper.
        android.os.Handler(mainLooper).post {
            crashReporter.get().initialize()
        }

        // Must precede both the first map view and setOkHttpClient below.
        MapLibre.getInstance(this)

        HttpRequestUtil.setOkHttpClient(mapLibreClient.get())

        // Size MapLibre's ambient cache, where the tile bytes actually live.
        // Without this call MapLibre Native runs on its built-in default; the
        // iOS app pins the same 128 MiB (MapCacheConfig.maximumCacheBytes).
        //
        // It matters more than it looks: production serves individual .mvt
        // tiles, so MapLibre's ambient cache is the only layer retaining tile
        // bytes across map opens.
        //
        // Must run before any map view sets a style, or MapLibre trims against
        // the old size while the new request is in flight (the iOS app
        // documents the same constraint). Async with a callback, so failure is
        // logged rather than silently swallowed.
        try {
            OfflineManager.getInstance(this)
                .setMaximumAmbientCacheSize(MAP_AMBIENT_CACHE_BYTES, object : OfflineManager.FileSourceCallback {
                    override fun onSuccess() {
                        android.util.Log.i(
                            "TrackApplication",
                            "MapLibre ambient cache cap=${MAP_AMBIENT_CACHE_BYTES / 1024 / 1024} MiB",
                        )
                    }
                    override fun onError(message: String) {
                        android.util.Log.w("TrackApplication", "ambient cache cap failed: $message")
                    }
                })
        } catch (e: Exception) {
            android.util.Log.w("TrackApplication", "ambient cache cap threw", e)
        }

        // Registered from here rather than from AuthRepository to avoid a circular
        // dependency between SessionManager and AuthRepository.
        android.os.Handler(mainLooper).post {
            sessionManager.get().setForceLogoutStopCallback {
                // The forced-sign-out teardown: stop, do not wipe.
                //
                // A forced sign-out means the server refused one refresh. That is
                // usually a rotation race or a revoked session, not the end of the
                // account on this device, so the keys, the database and the cached
                // files deliberately survive it, signing in again then restores
                // the device instead of re-importing it.
                // SessionManager.clearCredentialsOnly carries the full reasoning,
                // including why keeping the stored user id is safe:
                // AuthRepository's account-switch check runs clearLocalData before
                // a different user's keys are imported, on both the login and the
                // register path.
                //
                // What is left here is everything that would otherwise keep
                // running against a session that no longer exists. Each item is a
                // live process, an armed alarm or a posted notification, not
                // stored state.
                //
                // Sharing first, and all that brings it back by itself, or calls
                // Track with this session: the service (nothing it samples can be
                // uploaded), its keep-alive and geofence, the heartbeat, the
                // watchdog, the queue's sync and the notification poll. The chosen
                // sign-out stops the same list, and so does an account an admin
                // hasn't approved.
                com.pingolin.track.service.TrackingStop.all(this@TrackApplication)
                // Releases the in-memory location stream and its listeners. Not a
                // wipe, the cached rows stay; this stops the repository fanning out
                // fixes that nothing can upload.
                runCatching { locationRepository.get().cleanup() }
                // Every other background path has to be cancelled too: an uncancelled one
                // survives logout forever because nothing else ever calls its cancel().
                //  - PushTokenSyncWorker: retry-with-backoff worker that keeps waking to
                //    POST push settings for a now-dead token.
                runCatching { PushTokenSyncWorker.cancel(this@TrackApplication) }
                //  - The changes waiting to sync: kept with the database, like
                //    the keys, so the same person signing back in finds them, but
                //    nothing runs them against a session that no longer exists.
                runCatching { pendingChangeScheduler.get().cancel() }
                //  - A help request waiting for a connection: it never goes out,
                //    or shows, after its account's session ended.
                runCatching { sosDispatcher.get().forgetAccount() }
                //  - The opened profile pictures: in memory only, so there is nothing to keep.
                runCatching { avatarRepository.get().wipeInMemory() }
                //  - A store check's younger-age hold: the sign-in that follows asks the store again. A change
                //    awaiting a parent stays (the Google account's consent).
                runCatching { com.pingolin.track.domain.storeage.StoreAgeMarks.of(this@TrackApplication).releaseYounger() }
                //  - Whether this phone is in Vermont, and the kinds turned on.
                runCatching { com.pingolin.track.domain.vermont.VermontStatus.forget(this@TrackApplication) }
                // Posted notifications: alert/check-in/emergency/destination pushes
                // render decrypted title and body into the status bar. They are stale
                // the moment the session ends, and a notification tapped after a
                // sign-out opens a screen with nothing behind it.
                runCatching { NotificationManagerCompat.from(this@TrackApplication).cancelAll() }
            }
        }

        // Start monitoring connectivity so the pending queue flushes the moment
        // the network comes back, instead of waiting for the 15-min periodic tick.
        android.os.Handler(mainLooper).post {
            connectivityMonitor.get().start()
        }

        // A phone signed in without a push token goes on asking for it, whether or not the app is opened. After the
        // monitor above, which knows the network by now. A sign-in starts this in MainActivity, once its checks are through.
        android.os.Handler(mainLooper).post {
            if (sessionManager.get().storeRefusal() == null && sessionManager.get().isLoggedIn()) pushTokenRetry.get().start()
        }

        // Changes waiting to sync go out once this phone catches up.
        android.os.Handler(mainLooper).post {
            pendingChangeTriggers.get().start()
        }

        // A help request this account left pending when the process ended: it goes on
        // waiting for a connection, or the person is told it may not have gone.
        android.os.Handler(mainLooper).post {
            // A session store that can't be opened now has nothing to resume, and no crash.
            if (sessionManager.get().storeRefusal() == null && sessionManager.get().isLoggedIn()) {
                runCatching { sosDispatcher.get().resumePending() }
            }
        }

        android.os.Handler(mainLooper).post {
            // A session store that can't be opened now: the phone's own theme, no crash.
            if (sessionManager.get().storeRefusal() == null) applyThemeMode(sessionManager.get().getThemeMode())
        }

        // What brings the location service back should it die without a word: held at
        // every start while sharing is wanted, asked of the store first.
        android.os.Handler(mainLooper).post {
            val session = sessionManager.get()
            if (session.storeRefusal() == null && session.shouldBeTracking()) {
                com.pingolin.track.service.LocationKeepAlive.register(
                    this, session.isBatterySaverEnabled(), session.getBatterySaverInterval(),
                )
            }
        }

        // An account whose review this build has never read: looked at once, in the background, never
        // before a start, which mustn't wait on the network. Data from an earlier version has no review
        // state, so an account an admin hasn't approved can still have its sharing restored by an update
        // (BootReceiver); the answer stops it all (SessionManager.keepRegistrationReview), whether or not
        // the app is ever opened. Until a look gets an answer, each start asks again.
        android.os.Handler(mainLooper).post {
            val session = sessionManager.get()
            if (session.storeRefusal() == null && session.isLoggedIn() && !session.isRegistrationReviewRead()) {
                reviewScope.launch { runCatching { authRepository.get().lookAtReview() } }
            }
        }

        // The session's post-quantum readiness, said again at each start (AuthRepository
        // .reportPqReadsAtStart): an update may have brought a bit it has not reported yet.
        android.os.Handler(mainLooper).post {
            val session = sessionManager.get()
            if (session.storeRefusal() == null && session.isLoggedIn()) {
                reviewScope.launch { runCatching { authRepository.get().reportPqReadsAtStart() } }
            }
        }
    }

    private fun createNotificationChannels() {
        com.pingolin.track.domain.sounds.NotificationChannelSetup.ensure(this)
    }
}
