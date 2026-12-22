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

package com.pingolin.track.ui.report

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.pingolin.track.R
import com.pingolin.track.databinding.DialogReportBinding
import kotlinx.coroutines.launch

/**
 * The Report form: "What's wrong?" (one choice), the support line at once for the categories that
 * need it, the reporter's own words, and "Send a copy" (on) when there is something to copy. Then
 * "Sent." with the reference and the time Pingolin aims to decide in. Nothing is kept on the
 * phone: no list of sent reports anyone else holding the phone could find.
 */
object ReportDialog {

    fun show(context: Context, owner: LifecycleOwner, sender: ReportSender, subject: ReportSubject) {
        val binding = DialogReportBinding.inflate(LayoutInflater.from(context))
        var chosen: ReportCategory? = null
        val buttons = ReportCategory.entries.map { category ->
            MaterialRadioButton(context).apply {
                id = View.generateViewId()
                setText(category.label)
                minHeight = (48 * context.resources.displayMetrics.density).toInt()
                tag = category
            }
        }
        buttons.forEach { binding.rgReportCategory.addView(it) }

        val hasCopy = subject.hasCopy
        binding.switchReportCopy.visibility = if (hasCopy) View.VISIBLE else View.GONE
        binding.tvReportCopyHint.visibility = if (hasCopy) View.VISIBLE else View.GONE
        binding.switchReportCopy.setText(subject.kind.copyLabel)

        // The child helpline for this phone's region, its numbers and site tappable.
        binding.tvReportSupport.text = Helplines.text(context)
        binding.tvReportSupport.movementMethod = android.text.method.LinkMovementMethod.getInstance()

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.report_title)
            .setView(binding.root)
            .setPositiveButton(R.string.report_send, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val send = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            send.isEnabled = false
            binding.rgReportCategory.setOnCheckedChangeListener { group, checkedId ->
                chosen = group.findViewById<View>(checkedId)?.tag as? ReportCategory
                binding.tvReportSupport.visibility = if (chosen?.showsSupport == true) View.VISIBLE else View.GONE
                send.isEnabled = chosen != null
            }
            send.setOnClickListener {
                val category = chosen ?: return@setOnClickListener
                val request = Reports.request(
                    subject = subject,
                    category = category,
                    details = binding.etReportDetails.text?.toString().orEmpty(),
                    sendCopy = hasCopy && binding.switchReportCopy.isChecked,
                )
                send.isEnabled = false
                owner.lifecycleScope.launch {
                    when (val outcome = sender.send(request)) {
                        is ReportSender.Outcome.Sent -> {
                            dialog.dismiss()
                            MaterialAlertDialogBuilder(context)
                                .setMessage(context.getString(R.string.report_sent, outcome.reference))
                                .setPositiveButton(R.string.ok, null)
                                .show()
                        }
                        ReportSender.Outcome.TooMany -> {
                            send.isEnabled = true
                            Toast.makeText(context, R.string.report_too_many, Toast.LENGTH_LONG).show()
                        }
                        ReportSender.Outcome.Failed -> {
                            send.isEnabled = true
                            Toast.makeText(context, R.string.report_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }
}
