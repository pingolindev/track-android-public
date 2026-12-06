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

package com.pingolin.track.ui.start

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pingolin.track.R
import com.pingolin.track.data.remote.api.TrackApi
import com.pingolin.track.domain.repository.AuthRepository
import com.pingolin.track.ui.auth.AuthActivity
import com.pingolin.track.ui.main.MainActivity
import com.pingolin.track.util.TrackSuspension
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In place of the app while Pingolin has suspended this account's Track access after a report
 * (TrackSuspension): what happened, where to appeal, and Sign Out. It asks Track again at once
 * and then every minute while it is on screen, and opens the app once Track answers again.
 */
class TrackSuspendedActivity : AppCompatActivity() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Deps {
        fun authRepository(): AuthRepository
        fun trackApi(): TrackApi
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        setContentView(R.layout.activity_track_suspended)
        androidx.core.view.ViewCompat.setAccessibilityHeading(findViewById(R.id.tvSuspendedTitle), true)

        val looking = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    // Any answer goes through TrackSuspensionInterceptor, which lifts the mark on a 2xx.
                    runCatching { deps.trackApi().getQuota() }
                    if (!TrackSuspension.suspended.value) {
                        openFresh(MainActivity::class.java)
                        return@repeatOnLifecycle
                    }
                    delay(LOOK_EVERY_MS)
                }
            }
        }
        val signOut = findViewById<Button>(R.id.btnSuspendedSignOut)
        signOut.setOnClickListener {
            signOut.isEnabled = false
            looking.cancel()
            lifecycleScope.launch {
                withContext(NonCancellable) { deps.authRepository().logout() }
                TrackSuspension.clear()
                openFresh(AuthActivity::class.java)
            }
        }
    }

    private fun openFresh(target: Class<out Activity>) {
        applicationContext.startActivity(
            Intent(applicationContext, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        finish()
    }

    companion object {
        internal const val LOOK_EVERY_MS = 60_000L

        fun show(activity: Activity) {
            activity.startActivity(
                Intent(activity, TrackSuspendedActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            activity.finish()
        }
    }
}
