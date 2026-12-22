/*
 * Copyright (c) 2026 Pingolin LLC
 *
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

package com.pingolin.track.ui.map

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.pingolin.track.R
import com.pingolin.track.databinding.ItemWhoCanSeeCircleBinding
import com.pingolin.track.databinding.SheetWhoCanSeeYouBinding
import com.pingolin.track.domain.whocansee.SignCircle
import com.pingolin.track.domain.whocansee.SignState
import com.pingolin.track.ui.circles.CirclesFragment
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/**
 * What the map's sign opens: who can see this account's location now, circle by circle, what each circle sees
 * (where you are now or roughly, where you've been or not), and whether it may set alerts about you. Who set
 * alerts, and for which places, stays private to them, so the sheet says only whether alerts are allowed. Each
 * circle opens its own privacy settings. Reads the map's [WhoCanSeeYouViewModel], so it moves with the pill.
 */
@AndroidEntryPoint
class WhoCanSeeYouSheet : BottomSheetDialogFragment() {

    private val viewModel: WhoCanSeeYouViewModel by viewModels(ownerProducer = { requireParentFragment() })

    /** The distance unit the person chose (km or mi), for the bubble's size. */
    @javax.inject.Inject
    lateinit var sessionManager: com.pingolin.track.util.SessionManager

    private var _binding: SheetWhoCanSeeYouBinding? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        SheetWhoCanSeeYouBinding.inflate(inflater, container, false).also { _binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // In code, not in the layout: the attribute is ignored before Android 9.
        _binding?.let { androidx.core.view.ViewCompat.setAccessibilityHeading(it.tvSignTitle, true) }
        viewModel.aboutUrl?.let { url ->
            _binding?.btnSignWhatHappens?.apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    try {
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()))
                    } catch (e: android.content.ActivityNotFoundException) {
                        android.widget.Toast.makeText(requireContext(), R.string.recovery_no_browser, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.sign.collect { sign -> if (sign != null) bind(sign) }
            }
        }
    }

    private fun bind(sign: Sign) {
        val b = _binding ?: return
        WhoCanSeeYouSheetContent.bind(b, sign, layoutInflater, sessionManager.useMiles(), ::allowAllTheTime, ::openPrivacy)
    }

    /**
     * Android's own question for "Allow all the time" (from Android 11 it opens the app's location page). When
     * Android won't ask any more, the app's settings page, where Location is.
     */
    private val allTheTimeRequest = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted && !shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            openAppSettings()
        }
    }

    private fun allowAllTheTime() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        try {
            allTheTimeRequest.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } catch (e: android.content.ActivityNotFoundException) {
            openAppSettings()
        }
    }

    /** The app's own settings page, reachable on every device. */
    private fun openAppSettings() {
        val context = context ?: return
        try {
            startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData("package:${context.packageName}".toUri()),
            )
        } catch (_: Exception) {
            runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) }
        }
    }

    /** The circle's own privacy settings, on the Circles tab, as the bottom bar opens it. */
    private fun openPrivacy(circleId: String) {
        val nav = requireParentFragment().findNavController()
        dismiss()
        nav.navigate(
            R.id.circlesFragment,
            bundleOf(CirclesFragment.ARG_OPEN_PRIVACY to circleId),
            NavOptions.Builder()
                .setPopUpTo(R.id.nav_graph, inclusive = false, saveState = false)
                .setLaunchSingleTop(true)
                .setRestoreState(false)
                .build(),
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "WhoCanSeeYouSheet"
    }
}

/** The sheet's words and cards for a [Sign]: kept out of the fragment so a test can lay them out. */
internal object WhoCanSeeYouSheetContent {

    /** [useMiles]: the distance unit the person chose, for the bubble's size. [allowAllTheTime]: the Limited state's button. */
    fun bind(
        b: SheetWhoCanSeeYouBinding,
        sign: Sign,
        inflater: LayoutInflater,
        useMiles: Boolean,
        allowAllTheTime: () -> Unit = {},
        openPrivacy: (String) -> Unit,
    ) {
        val res = b.root.resources
        val state = sign.state
        b.tvSignSummary.text = when (state) {
            is SignState.Sharing -> res.getQuantityString(R.plurals.sign_sheet_sharing, state.count, state.count)
            is SignState.Limited -> res.getQuantityString(R.plurals.sign_sheet_sharing, state.count, state.count)
            SignState.Paused -> res.getString(R.string.sign_sheet_paused)
            SignState.NotSending -> res.getString(R.string.sign_sheet_not_sending)
            SignState.OnlyYou -> res.getString(R.string.sign_sheet_only_you)
        }
        // Only while Track runs: what happens when Android stops it, and the way to "Allow all the time".
        val limited = state is SignState.Limited
        b.tvSignLimited.isVisible = limited
        b.btnSignAllowAllTheTime.isVisible = limited
        b.btnSignAllowAllTheTime.setOnClickListener { allowAllTheTime() }
        // A known minor whose notifications are off: said under the state, nothing asked.
        b.tvSignNotifications.isVisible = sign.notificationsOff
        val zone = when (state) {
            is SignState.Sharing -> state.zoneName
            is SignState.Limited -> state.zoneName
            else -> null
        }
        b.tvSignZone.isVisible = zone != null
        if (zone != null) {
            b.tvSignZone.text =
                if (zone.isBlank()) res.getString(R.string.sign_sheet_zone_unnamed) else res.getString(R.string.sign_sheet_zone_named, zone)
        }
        b.signCircles.removeAllViews()
        for (circle in sign.circles) b.signCircles.addView(card(b, circle, inflater, useMiles, openPrivacy))
    }

    private fun card(b: SheetWhoCanSeeYouBinding, circle: SignCircle, inflater: LayoutInflater, useMiles: Boolean, openPrivacy: (String) -> Unit): View {
        val res = b.root.resources
        val item = ItemWhoCanSeeCircleBinding.inflate(inflater, b.signCircles, false)
        item.tvSignCircleName.text = circle.name
        item.tvSignCircleMode.setText(
            when {
                circle.paused -> R.string.sign_chip_paused
                circle.approximateMiles != null -> R.string.sign_chip_approximate
                else -> R.string.sign_chip_exact
            },
        )
        item.tvSignViewers.text = android.icu.text.ListFormatter.getInstance().format(circle.viewerNames)
        val miles = circle.approximateMiles
        when {
            circle.paused -> row(item.tvSignSees, res.getString(R.string.sign_row_paused), R.drawable.ic_sign_pause)
            miles != null -> row(
                item.tvSignSees,
                res.getString(
                    R.string.sign_row_roughly_within,
                    com.pingolin.track.ui.places.formatMileRadius(miles, useMiles, com.pingolin.track.util.uiLocale(b.root.context)),
                ),
                R.drawable.ic_sign_eye,
            )
            else -> row(item.tvSignSees, res.getString(R.string.sign_row_now), R.drawable.ic_sign_eye)
        }
        if (circle.historyVisible) row(item.tvSignHistory, res.getString(R.string.sign_row_history), R.drawable.ic_sign_history)
        else row(item.tvSignHistory, res.getString(R.string.sign_row_no_history), R.drawable.ic_sign_history_off)
        if (circle.alertsAllowed) row(item.tvSignAlerts, res.getString(R.string.sign_row_alerts), R.drawable.ic_sign_bell)
        else row(item.tvSignAlerts, res.getString(R.string.sign_row_no_alerts), R.drawable.ic_sign_bell_off)
        item.btnSignPrivacy.setOnClickListener { openPrivacy(circle.circleId) }
        return item.root
    }

    private fun row(view: TextView, text: String, @DrawableRes icon: Int) {
        view.text = text
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        TextViewCompat.setCompoundDrawableTintList(view, view.textColors)
    }
}
