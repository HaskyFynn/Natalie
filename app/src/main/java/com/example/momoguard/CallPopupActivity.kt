package com.example.momoguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.ContactsContract
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class CallPopupActivity : AppCompatActivity() {

    private lateinit var analyzer: MomoGuardAnalyzer
    private lateinit var ivCallStatus: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvNumber: TextView
    private lateinit var tvCallerBadge: TextView
    private lateinit var popupRiskPanel: LinearLayout
    private lateinit var tvPopupRisk: TextView
    private lateinit var tvPopupReason: TextView
    private lateinit var tvPopupModel: TextView
    private lateinit var btnActivate: Button
    private lateinit var btnIgnore: Button
    private lateinit var btnTrustCaller: Button
    private lateinit var btnBlockCaller: Button
    private var analysisText: String = ""
    private var threadAddress: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_call_popup)

        analyzer = MomoGuardAnalyzer(applicationContext)
        bindViews()

        val phoneNumber = intent.getStringExtra("phone_number") ?: "Unknown number"
        val mode = intent.getStringExtra("mode") ?: "real"
        val attemptCount = intent.getIntExtra("attempt_count", 1)
        analysisText = intent.getStringExtra("analysis_text").orEmpty()
        threadAddress = phoneNumber

        tvNumber.text = phoneNumber

        val vault = FraudVaultStore.reputation(applicationContext, phoneNumber)
        val isKnown = when (vault?.status) {
            VaultStatus.Trusted -> true
            VaultStatus.Watch, VaultStatus.Blocked -> false
            null -> when (mode) {
                "demo_known" -> true
                "demo_unknown" -> false
                else -> isNumberInContacts(phoneNumber)
            }
        }

        renderCallerState(isKnown, attemptCount, phoneNumber, vault)
        bindActions()
        runModelCheckIfPossible(isKnown)
    }

    override fun onDestroy() {
        analyzer.close()
        super.onDestroy()
    }

    private fun bindViews() {
        ivCallStatus = findViewById(R.id.ivCallStatus)
        tvTitle = findViewById(R.id.tvTitle)
        tvNumber = findViewById(R.id.tvNumber)
        tvCallerBadge = findViewById(R.id.tvCallerBadge)
        popupRiskPanel = findViewById(R.id.popupRiskPanel)
        tvPopupRisk = findViewById(R.id.tvPopupRisk)
        tvPopupReason = findViewById(R.id.tvPopupReason)
        tvPopupModel = findViewById(R.id.tvPopupModel)
        btnActivate = findViewById(R.id.btnActivate)
        btnIgnore = findViewById(R.id.btnIgnore)
        btnTrustCaller = findViewById(R.id.btnTrustCaller)
        btnBlockCaller = findViewById(R.id.btnBlockCaller)
    }

    private fun renderCallerState(isKnown: Boolean, attemptCount: Int, phoneNumber: String, vault: VaultReputation?) {
        val patternTitle = intent.getStringExtra("pattern_title").orEmpty()
        val patternDetail = intent.getStringExtra("pattern_detail").orEmpty()
        val patternScore = intent.getIntExtra("pattern_score", 0)
        val patternLabel = runCatching {
            RiskLabel.valueOf(intent.getStringExtra("pattern_label").orEmpty())
        }.getOrNull()

        if (!patternTitle.isBlank() && patternLabel != null) {
            tvTitle.text = patternTitle
            tvCallerBadge.text = if (patternScore > 0) "$patternScore% scam risk" else "Pattern noticed"
            tvCallerBadge.setBackgroundResource(
                if (patternLabel == RiskLabel.Danger) R.drawable.bg_pill_danger else R.drawable.bg_pill_warning
            )
            tvCallerBadge.setTextColor(
                color(if (patternLabel == RiskLabel.Danger) R.color.guard_danger else R.color.guard_warning)
            )
            popupRiskPanel.setBackgroundResource(
                if (patternLabel == RiskLabel.Danger) R.drawable.bg_result_danger else R.drawable.bg_result_warning
            )
            tvPopupRisk.text = if (patternLabel == RiskLabel.Danger) {
                "Likely scam call"
            } else {
                "Possible scam follow-up"
            }
            tvPopupRisk.setTextColor(
                color(if (patternLabel == RiskLabel.Danger) R.color.guard_danger else R.color.guard_warning)
            )
            tvPopupReason.text = patternDetail
            tvPopupModel.text = "Guard matched this call with a recent suspicious message from $phoneNumber."
            ivCallStatus.setColorFilter(
                color(if (patternLabel == RiskLabel.Danger) R.color.guard_danger else R.color.guard_warning)
            )
            return
        }

        when {
            vault?.status == VaultStatus.Blocked -> {
                tvTitle.text = "Blocked caller"
                tvCallerBadge.text = "Blocked in fraud vault"
                tvCallerBadge.setBackgroundResource(R.drawable.bg_pill_danger)
                tvCallerBadge.setTextColor(color(R.color.guard_danger))
                popupRiskPanel.setBackgroundResource(R.drawable.bg_result_danger)
                tvPopupRisk.text = "Call rejected"
                tvPopupRisk.setTextColor(color(R.color.guard_danger))
                tvPopupReason.text = vault.latestReason.ifBlank { "You blocked this number in the fraud vault." }
                ivCallStatus.setColorFilter(color(R.color.guard_danger))
            }

            vault?.status == VaultStatus.Watch -> {
                tvTitle.text = "Watched caller"
                tvCallerBadge.text = vault.score.toString() + "% reputation risk"
                tvCallerBadge.setBackgroundResource(R.drawable.bg_pill_warning)
                tvCallerBadge.setTextColor(color(R.color.guard_warning))
                popupRiskPanel.setBackgroundResource(R.drawable.bg_result_warning)
                tvPopupRisk.text = "Verify this caller"
                tvPopupRisk.setTextColor(color(R.color.guard_warning))
                tvPopupReason.text = vault.latestReason.ifBlank { "This number has prior risk evidence in your fraud vault." }
                ivCallStatus.setColorFilter(color(R.color.guard_warning))
            }

            isKnown -> {
                tvTitle.text = "Saved contact"
                tvCallerBadge.text = "Known number"
                tvCallerBadge.setBackgroundResource(R.drawable.bg_pill_safe)
                tvCallerBadge.setTextColor(color(R.color.guard_safe))
                popupRiskPanel.setBackgroundResource(R.drawable.bg_result_safe)
                tvPopupRisk.text = "Lower call risk"
                tvPopupRisk.setTextColor(color(R.color.guard_safe))
                tvPopupReason.text = "This number matches your contacts. Stay cautious only if the caller asks for a PIN, OTP, password, or urgent transfer."
                ivCallStatus.setColorFilter(color(R.color.guard_safe))
            }

            attemptCount > 1 -> {
                tvTitle.text = "Repeated unknown caller"
                tvCallerBadge.text = "$attemptCount recent attempts"
                tvCallerBadge.setBackgroundResource(R.drawable.bg_pill_warning)
                tvCallerBadge.setTextColor(color(R.color.guard_warning))
                popupRiskPanel.setBackgroundResource(R.drawable.bg_result_warning)
                tvPopupRisk.text = "Pattern noticed"
                tvPopupRisk.setTextColor(color(R.color.guard_warning))
                tvPopupReason.text = "This number has tried to reach you multiple times recently. Let it go to voicemail unless you were expecting it, and verify any money-related request elsewhere."
                ivCallStatus.setColorFilter(color(R.color.guard_warning))
            }

            else -> {
                tvTitle.text = "Unknown caller"
                tvCallerBadge.text = "Not in contacts"
                tvCallerBadge.setBackgroundResource(R.drawable.bg_pill_warning)
                tvCallerBadge.setTextColor(color(R.color.guard_warning))
                popupRiskPanel.setBackgroundResource(R.drawable.bg_result_warning)
                tvPopupRisk.text = "Take the call carefully"
                tvPopupRisk.setTextColor(color(R.color.guard_warning))
                tvPopupReason.text = "If the caller asks for reversal approval, security codes, or transfer confirmation, hang up and verify through an official number."
                ivCallStatus.setColorFilter(color(R.color.guard_warning))
            }
        }
    }

    private fun bindActions() {
        btnActivate.setOnClickListener {
            val intent = if (threadAddress.matches(Regex("^[+0-9]{3,}$"))) {
                Intent(this, MessageThreadActivity::class.java).apply {
                    putExtra("address", threadAddress)
                }
            } else {
                Intent(this, GuardToolsActivity::class.java).apply {
                    if (analysisText.isNotBlank()) putExtra("prefill_message", analysisText)
                }
            }
            intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            startActivity(intent)
            finish()
        }

        btnIgnore.setOnClickListener {
            finish()
        }

        btnTrustCaller.setOnClickListener {
            FraudVaultStore.markTrusted(
                applicationContext,
                threadAddress,
                PhoneDirectory.displayName(this, threadAddress),
                "Marked trusted from a call alert."
            )
            Toast.makeText(this, "Caller marked trusted.", Toast.LENGTH_SHORT).show()
            finish()
        }

        btnBlockCaller.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Block this caller?")
                .setMessage("Incoming calls from this number will be rejected while live screening is enabled.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Block") { _, _ ->
                    FraudVaultStore.block(
                        applicationContext,
                        threadAddress,
                        PhoneDirectory.displayName(this, threadAddress),
                        "Blocked from a suspicious call alert."
                    )
                    Toast.makeText(this, "Caller blocked.", Toast.LENGTH_SHORT).show()
                    finish()
                }
                .show()
        }
    }

    private fun runModelCheckIfPossible(isKnown: Boolean) {
        if (analysisText.isBlank()) {
            tvPopupModel.text = if (isKnown) {
                "Message review stays ready if this contact follows up by SMS."
            } else {
                "If this caller follows up by SMS, the message screen will review it automatically."
            }
            return
        }

        tvPopupModel.text = "Reviewing the shared transcript..."
        Thread {
            val outcome = runCatching { analyzer.analyze(analysisText) }
            runOnUiThread {
                outcome
                    .onSuccess { renderPopupAnalysis(it, isKnown) }
                    .onFailure {
                        tvPopupModel.text = "Transcript review was unavailable for this check."
                    }
            }
        }.start()
    }

    private fun renderPopupAnalysis(analysis: FraudAnalysis, isKnown: Boolean) {
        val colorRes = when (analysis.label) {
            RiskLabel.Safe -> R.color.guard_safe
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Danger -> R.color.guard_danger
        }
        val backgroundRes = when (analysis.label) {
            RiskLabel.Safe -> R.drawable.bg_result_safe
            RiskLabel.Watch -> R.drawable.bg_result_warning
            RiskLabel.Danger -> R.drawable.bg_result_danger
        }

        if (!isKnown || analysis.label != RiskLabel.Safe) {
            popupRiskPanel.setBackgroundResource(backgroundRes)
            tvPopupRisk.setTextColor(color(colorRes))
            tvPopupRisk.text = when (analysis.label) {
                RiskLabel.Safe -> "Transcript looked normal"
                RiskLabel.Watch -> "Transcript worth checking"
                RiskLabel.Danger -> "Transcript needs review"
            }
            tvPopupReason.text = analysis.tags.joinToString(separator = "\n") { "- $it" }
        }
        tvPopupModel.text = "On-device review finished in ${analysis.latencyMs} ms"
    }

    private fun isNumberInContacts(number: String): Boolean {
        if (number.isBlank()) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }

        val uri = android.net.Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            android.net.Uri.encode(number)
        )

        val projection = arrayOf(ContactsContract.PhoneLookup._ID)

        contentResolver.query(uri, projection, null, null, null).use { cursor ->
            if (cursor != null && cursor.moveToFirst()) {
                return true
            }
        }
        return false
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)
}
