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

package com.pingolin.track.ui.circles

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.PersistableBundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.pingolin.track.R
import com.pingolin.track.data.local.entity.CircleMemberEntity
import com.pingolin.track.databinding.FragmentMemberDetailBinding
import com.pingolin.track.domain.repository.AvatarRepository
import com.pingolin.track.domain.repository.CircleRepository
import com.pingolin.track.ui.map.MapViewModel
import com.pingolin.track.ui.photo.MemberPicture
import com.pingolin.track.ui.photo.initialsOf
import com.pingolin.track.util.MemberVerificationStore
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * Member detail screen with safety number (SAS) verification.
 *
 * Required arguments (passed via [Bundle]):
 *  - `circle_id`: String
 *  - `user_id`: String
 *
 * The display name is read off the cached member list via the
 * repository; sharing/signing pubkeys come from the repo's per-circle
 * cache populated during [CircleRepository.refreshMembers].
 *
 * "Mark verified" is a local-only mark (MemberVerificationStore, by
 * circle and member): the SDK keeps no verification timestamps. So is
 * "Hide photo" (HiddenPhotoStore, by member).
 */
@AndroidEntryPoint
class MemberDetailFragment : Fragment() {

    @Inject
    lateinit var circleRepository: CircleRepository

    @Inject
    lateinit var sessionManager: com.pingolin.track.util.SessionManager

    @Inject
    lateinit var avatarRepository: com.pingolin.track.domain.repository.AvatarRepository

    @Inject
    lateinit var reportSender: com.pingolin.track.ui.report.ReportSender

    @Inject
    lateinit var soundSettings: com.pingolin.track.domain.sounds.SoundSettingsStore

    private var _binding: FragmentMemberDetailBinding? = null
    private val binding get() = _binding!!

    private lateinit var circleId: String
    private lateinit var userId: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        circleId = requireArguments().getString(ARG_CIRCLE_ID)
            ?: throw IllegalStateException("circle_id required")
        userId = requireArguments().getString(ARG_USER_ID)
            ?: throw IllegalStateException("user_id required")
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentMemberDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.toolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }

        binding.btnCopy.setOnClickListener {
            val number = binding.tvSafetyNumber.text?.toString() ?: return@setOnClickListener
            val clipboard = requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(getString(R.string.member_detail_safety_number), number).apply {
                // SECURITY: flag the clip sensitive so Android 13+ omits the cleartext
                // preview in the clipboard UI and keeps the safety number out of clipboard
                // history. EXTRA_IS_SENSITIVE is a compile-time String constant (inlined),
                // harmlessly ignored on pre-33 devices (minSdk 26).
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboard.setPrimaryClip(clip)
            Toast.makeText(requireContext(), R.string.member_detail_copied, Toast.LENGTH_SHORT).show()
        }

        binding.btnTechnicalDetails.setOnClickListener {
            val nowVisible = binding.groupTechnicalDetails.visibility != View.VISIBLE
            binding.groupTechnicalDetails.visibility = if (nowVisible) View.VISIBLE else View.GONE
            binding.btnTechnicalDetails.setText(
                if (nowVisible) R.string.member_detail_hide_technical_details
                else R.string.member_detail_show_technical_details
            )
        }

        // The "verified" switch is bound once the member's keys are known, below: a
        // mark vouches for exactly the keys that were compared.
        binding.switchVerified.isEnabled = false

        bindHidePhoto()
        bindReport()

        // Their picture, or their initials, as the map has them.
        viewLifecycleOwner.lifecycleScope.launch {
            combine(circleRepository.observeMembers(circleId), avatarRepository.pictures) { members, pictures -> members to pictures }
                .collect { (members, pictures) -> renderPhoto(members, pictures) }
        }

        // Resolve member display name + keys from the repo, then compute SAS.
        viewLifecycleOwner.lifecycleScope.launch {
            circleRepository.observeMembers(circleId).collect { members ->
                val member = members.firstOrNull { it.userId == userId } ?: return@collect
                renderHeader(member.displayName)

                val sharingHex = circleRepository.cachedMemberSharingPubkey(circleId, userId).orEmpty()
                val signingHex = circleRepository.cachedMemberSigningPubkey(circleId, userId).orEmpty()
                renderTechnicalDetails(sharingHex, signingHex)
                bindVerifiedSwitch(sharingHex, signingHex)

                val sas = if (sharingHex.isNotEmpty() && signingHex.isNotEmpty()) {
                    circleRepository.computeSafetyNumber(userId, sharingHex, signingHex)
                } else {
                    null
                }
                binding.tvSafetyNumber.text = sas ?: getString(R.string.member_detail_code_unavailable)
                // The line under the heading speaks of a code: only while one is shown.
                binding.tvSafetyNumberHint.visibility = if (sas != null) View.VISIBLE else View.GONE
            }
        }
    }

    private fun renderHeader(displayName: String) {
        val name = displayName.ifBlank { getString(R.string.member_unknown) }
        binding.tvDisplayName.text = name
        // One line under the code, and nothing about comparing: those who check a code
        // know what to do with it.
        binding.tvSafetyNumberHint.text =
            getString(R.string.member_detail_safety_number_hint, name)
    }

    private fun renderPhoto(members: List<CircleMemberEntity>, pictures: AvatarRepository.Pictures) {
        val index = members.indexOfFirst { it.userId == userId }
        val member = members.getOrNull(index) ?: return
        MemberPicture.bind(
            view = binding.tvMemberPhoto,
            initials = initialsOf(member.displayName),
            color = MapViewModel.MEMBER_COLORS[index % MapViewModel.MEMBER_COLORS.size],
            picture = pictures.of(circleId, userId),
            live = MemberSharing.status(member, System.currentTimeMillis()) == SharingStatus.On,
            ringDp = 3f,
        )
    }

    /** "Hide photo": this account's own choice on this phone, about another member only. */
    private fun bindHidePhoto() {
        val another = !com.pingolin.track.util.AccountIds.same(userId, sessionManager.getUserId())
        binding.switchHidePhoto.visibility = if (another) View.VISIBLE else View.GONE
        if (!another) return
        binding.switchHidePhoto.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            // The state first, then the listener: the other order would write it back.
            binding.switchHidePhoto.isChecked = avatarRepository.isHidden(userId)
            binding.switchHidePhoto.isEnabled = true
            binding.switchHidePhoto.setOnCheckedChangeListener { _, hide -> avatarRepository.setHidden(userId, hide) }
        }
    }

    /**
     * "Report" and "Report photo", for another member only: what this screen shows of them (their
     * name, their photo) is what a copy holds.
     */
    private fun bindReport() {
        val another = !com.pingolin.track.util.AccountIds.same(userId, sessionManager.getUserId())
        binding.layoutReport.visibility = if (another) View.VISIBLE else View.GONE
        // Their sound on this phone: another member only, as alerts about oneself take none.
        binding.rowPersonSound.root.visibility = if (another) View.VISIBLE else View.GONE
        if (another) {
            com.pingolin.track.ui.settings.SoundPicker.bindPersonRow(
                binding.rowPersonSound, userId, soundSettings,
                generic = sessionManager.getNotificationDetailLevel() == com.pingolin.track.util.SessionManager.NOTIF_DETAIL_GENERIC,
            )
        }
        if (!another) return
        binding.btnReportMember.setOnClickListener {
            com.pingolin.track.ui.report.ReportDialog.show(
                requireContext(),
                viewLifecycleOwner,
                reportSender,
                com.pingolin.track.ui.report.ReportSubject(
                    kind = com.pingolin.track.ui.report.ReportSubject.Kind.MEMBER,
                    circleId = circleId,
                    reportedUserId = userId,
                    subjectId = null,
                    copyText = binding.tvDisplayName.text?.toString(),
                ),
            )
        }
        viewLifecycleOwner.lifecycleScope.launch {
            avatarRepository.pictures.collect { pictures ->
                val picture = pictures.of(circleId, userId)
                binding.btnReportPhoto.visibility = if (picture != null) View.VISIBLE else View.GONE
                binding.btnReportPhoto.setOnClickListener {
                    val shown = pictures.of(circleId, userId) ?: return@setOnClickListener
                    com.pingolin.track.ui.report.ReportDialog.show(
                        requireContext(),
                        viewLifecycleOwner,
                        reportSender,
                        com.pingolin.track.ui.report.ReportSubject(
                            kind = com.pingolin.track.ui.report.ReportSubject.Kind.AVATAR,
                            circleId = circleId,
                            reportedUserId = userId,
                            subjectId = shown.avatarId,
                            copyText = binding.tvDisplayName.text?.toString(),
                            copyImage = com.pingolin.track.ui.report.Reports.jpegOf(shown.bitmap),
                        ),
                    )
                }
            }
        }
    }

    private fun renderTechnicalDetails(sharingHex: String, signingHex: String) {
        binding.tvSharingPubkey.text = sharingHex.ifBlank { "—" }
        binding.tvSigningPubkey.text = signingHex.ifBlank { "—" }
    }

    /**
     * Local-only "verified" marker for the keys on screen, persisted through the
     * shared MemberVerificationStore so the approve-key-change path clears it from the
     * same source of truth. Bound to [sharingHex] and [signingHex]: once the member's
     * keys change the switch reads off, however the mark survived (marks are kept
     * across a sign-out of the same account).
     */
    private fun bindVerifiedSwitch(sharingHex: String, signingHex: String) {
        val owner = sessionManager.getUserId().orEmpty()
        val canVerify = owner.isNotEmpty() && sharingHex.isNotEmpty() && signingHex.isNotEmpty()
        binding.switchVerified.setOnCheckedChangeListener(null)
        val verifiedAt = if (canVerify) {
            MemberVerificationStore.getVerifiedAt(requireContext(), owner, circleId, userId, sharingHex, signingHex)
        } else {
            0L
        }
        binding.switchVerified.isChecked = verifiedAt > 0L
        binding.switchVerified.isEnabled = canVerify
        renderVerifiedSubtitle(verifiedAt)
        binding.switchVerified.setOnCheckedChangeListener { _, checked ->
            val now = if (checked) System.currentTimeMillis() else 0L
            if (checked) {
                MemberVerificationStore.setVerified(
                    requireContext(), owner, circleId, userId, sharingHex, signingHex, now
                )
            } else {
                MemberVerificationStore.clearVerified(requireContext(), owner, circleId, userId)
            }
            renderVerifiedSubtitle(now)
        }
    }

    private fun renderVerifiedSubtitle(verifiedAt: Long) {
        binding.tvVerifiedSubtitle.text = if (verifiedAt > 0L) {
            val formatter = SimpleDateFormat(
                android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMdyyyy"),
                Locale.getDefault(),
            )
            getString(R.string.member_detail_verified_on, formatter.format(Date(verifiedAt)))
        } else {
            getString(R.string.member_detail_not_verified)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_CIRCLE_ID = "circle_id"
        const val ARG_USER_ID = "user_id"
    }
}
