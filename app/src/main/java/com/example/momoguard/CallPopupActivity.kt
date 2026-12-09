package com.example.momoguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.ContactsContract
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton

/**
 * Caller check pop-up, designed for a 3-second read (Slide 6 + Proposals 1 & 3).
 *
 * - Pinned to the top of the screen and non-modal so Answer / Decline stay tappable underneath.
 * - Proposal 1: varies the Danger icon by [ScamType] (Stop hand / Phone off / Warning triangle)
 *   while keeping the constant MoMoGuard shield in the primary Open Guard action.
 * - Proposal 3: replaces raw "%" scores with local scam names (Fake Reversal, PIN or OTP request,
 *   Fake Prize, Family Emergency, SIM Block Threat) and offers a 1-tap Twi audio alert on Danger.
 */
class CallPopupActivity : AppCompatActivity() {

    private enum class PopupTone(
        @ColorRes val accent: Int,
        @ColorRes val soft: Int,
        @DrawableRes val icon: Int,
        @DrawableRes val pill: Int,
        @DrawableRes val panel: Int
    ) {
        Safe(
            R.color.guard_safe, R.color.guard_safe_soft, R.drawable.ic_shield_check,
            R.drawable.bg_pill_safe, R.drawable.bg_verdict_safe
        ),
        Watch(
            R.color.guard_warning, R.color.guard_warning_soft, R.drawable.ic_warning,
            R.drawable.bg_pill_warning, R.drawable.bg_verdict_warning
        ),
        Danger(
            R.color.guard_danger, R.color.guard_danger_soft, R.drawable.ic_danger,
            R.drawable.bg_pill_danger, R.drawable.bg_verdict_danger
        );

        companion object {
            fun from(label: RiskLabel): PopupTone = when (label) {
                RiskLabel.Safe -> Safe
                RiskLabel.Watch -> Watch
                RiskLabel.Danger -> Danger
            }
        }
    }

    private lateinit var analyzer: MomoGuardAnalyzer
    private lateinit var twiAudioPlayer: TwiAudioAlertPlayer
    private lateinit var popupContent: View
    private lateinit var statusIconContainer: View
    private lateinit var ivCallStatus: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvNumber: TextView
    private lateinit var tvCallerBadge: TextView
    private lateinit var popupRiskPanel: LinearLayout
    private lateinit var tvPopupRisk: TextView
    private lateinit var tvPopupReason: TextView
    private lateinit var btnPopupListenTwi: MaterialButton
    private lateinit var tvPopupModel: TextView
    private lateinit var popupActions: LinearLayout
    private lateinit var btnActivate: MaterialButton
    private lateinit var btnIgnore: MaterialButton

    private var analysisText: String = ""
    private var threadAddress: String = ""
    private var currentTone: PopupTone = PopupTone.Watch
    private var currentScamType: ScamType = ScamType.None
    private var hasVibrated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_call_popup)
        hasVibrated = savedInstanceState?.getBoolean(STATE_VIBRATED) ?: false

        analyzer = MomoGuardAnalyzer(applicationContext)
        twiAudioPlayer = TwiAudioAlertPlayer(applicationContext) { speaking ->
            runOnUiThread {
                btnPopupListenTwi.setText(
                    if (speaking) R.string.listen_twi_speaking else R.string.listen_twi_action
                )
            }
        }
        bindViews()
        configureWindow()
        adaptActionsToFontScale()

        val phoneNumber = intent.getStringExtra("phone_number") ?: getString(R.string.popup_unknown_number)
        val mode = intent.getStringExtra("mode") ?: "real"
        val attemptCount = intent.getIntExtra("attempt_count", 1)
        analysisText = intent.getStringExtra("analysis_text").orEmpty()
        threadAddress = phoneNumber

        tvNumber.text = phoneNumber

        val isKnown = when (mode) {
            "demo_known" -> true
            "demo_unknown" -> false
            else -> isNumberInContacts(phoneNumber)
        }

        val matchedPattern = renderCallerState(isKnown, attemptCount)
        bindActions()
        runModelCheckIfPossible(isKnown, matchedPattern)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_VIBRATED, hasVibrated)
    }

    override fun onDestroy() {
        twiAudioPlayer.release()
        analyzer.close()
        super.onDestroy()
    }

    private fun bindViews() {
        popupContent = findViewById(R.id.popupContent)
        statusIconContainer = findViewById(R.id.statusIconContainer)
        ivCallStatus = findViewById(R.id.ivCallStatus)
        tvTitle = findViewById(R.id.tvTitle)
        tvNumber = findViewById(R.id.tvNumber)
        tvCallerBadge = findViewById(R.id.tvCallerBadge)
        popupRiskPanel = findViewById(R.id.popupRiskPanel)
        tvPopupRisk = findViewById(R.id.tvPopupRisk)
        tvPopupReason = findViewById(R.id.tvPopupReason)
        btnPopupListenTwi = findViewById(R.id.btnPopupListenTwi)
        tvPopupModel = findViewById(R.id.tvPopupModel)
        popupActions = findViewById(R.id.popupActions)
        btnActivate = findViewById(R.id.btnActivate)
        btnIgnore = findViewById(R.id.btnIgnore)
    }

    private fun configureWindow() {
        window.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        window.attributes = window.attributes.apply { y = dp(TOP_OFFSET_DP) }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setFinishOnTouchOutside(false)

        popupContent.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val contentHeight = bottom - top
            if (contentHeight == (oldBottom - oldTop)) return@addOnLayoutChangeListener
            val maxHeight = (resources.displayMetrics.heightPixels * MAX_HEIGHT_FRACTION).toInt()
            val targetHeight = if (contentHeight > maxHeight) maxHeight else WindowManager.LayoutParams.WRAP_CONTENT
            if (window.attributes.height != targetHeight) {
                window.setLayout(window.attributes.width, targetHeight)
            }
        }
    }

    private fun adaptActionsToFontScale() {
        if (resources.configuration.fontScale < LARGE_FONT_SCALE) return
        popupActions.orientation = LinearLayout.VERTICAL
        listOf(btnActivate, btnIgnore).forEachIndexed { index, button ->
            button.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) topMargin = dp(8)
            }
        }
    }

    private fun renderCallerState(isKnown: Boolean, attemptCount: Int): Boolean {
        val patternTitle = intent.getStringExtra("pattern_title").orEmpty()
        val patternDetail = intent.getStringExtra("pattern_detail").orEmpty()
        val patternLabel = runCatching {
            RiskLabel.valueOf(intent.getStringExtra("pattern_label").orEmpty())
        }.getOrNull()
        val scamType = ScamType.fromNameOrNull(intent.getStringExtra("scam_type"))
            ?: if (patternLabel == RiskLabel.Danger) ScamType.GeneralScam else ScamType.None

        if (patternTitle.isNotBlank() && patternLabel != null) {
            val isDanger = patternLabel == RiskLabel.Danger
            val namedBadge = scamType.label(twi = false).ifBlank { getString(R.string.popup_badge_pattern) }
            render(
                tone = if (isDanger) PopupTone.Danger else PopupTone.Watch,
                scamType = scamType,
                title = scamType.headline(twi = false).ifBlank {
                    getString(if (isDanger) R.string.popup_title_scam else R.string.popup_title_possible_scam)
                },
                badge = namedBadge,
                verdict = getString(if (isDanger) R.string.popup_verdict_no_codes else R.string.popup_verdict_possible),
                reason = patternDetail.ifBlank { scamType.rule(twi = false) }
            )
            tvPopupModel.text = getString(R.string.popup_footer_pattern)
            return true
        }

        when {
            isKnown -> render(
                tone = PopupTone.Safe,
                scamType = ScamType.None,
                title = getString(R.string.popup_title_saved),
                badge = getString(R.string.popup_badge_known),
                verdict = getString(R.string.popup_verdict_lower),
                reason = getString(R.string.popup_reason_saved)
            )

            attemptCount > 1 -> render(
                tone = PopupTone.Watch,
                scamType = ScamType.None,
                title = getString(R.string.popup_title_repeated),
                badge = getString(R.string.popup_badge_attempts, attemptCount),
                verdict = getString(R.string.popup_verdict_repeated),
                reason = getString(R.string.popup_reason_repeated)
            )

            else -> render(
                tone = PopupTone.Watch,
                scamType = ScamType.None,
                title = getString(R.string.popup_title_unknown),
                badge = getString(R.string.popup_badge_not_in_contacts),
                verdict = getString(R.string.popup_verdict_careful),
                reason = getString(R.string.popup_reason_unknown)
            )
        }
        return false
    }

    private fun render(
        tone: PopupTone,
        scamType: ScamType,
        title: String,
        badge: String,
        verdict: String,
        reason: String
    ) {
        currentTone = tone
        currentScamType = scamType
        val accent = color(tone.accent)

        tvTitle.text = title

        // Proposal 1: vary Danger icon by ScamType (Stop hand / Phone off / Warning triangle).
        val iconRes = if (tone == PopupTone.Danger && scamType != ScamType.None) {
            scamType.dangerIconRes
        } else {
            tone.icon
        }
        ivCallStatus.setImageResource(iconRes)
        ivCallStatus.setColorFilter(accent)
        ViewCompat.setBackgroundTintList(statusIconContainer, ColorStateList.valueOf(color(tone.soft)))

        tvCallerBadge.text = badge
        tvCallerBadge.setBackgroundResource(tone.pill)
        tvCallerBadge.setTextColor(accent)

        popupRiskPanel.setBackgroundResource(tone.panel)
        tvPopupRisk.text = verdict
        tvPopupRisk.setTextColor(accent)
        tvPopupReason.text = reason

        // Proposal 3: 1-tap Twi audio alert shown on Danger.
        btnPopupListenTwi.visibility = if (tone == PopupTone.Danger) View.VISIBLE else View.GONE

        if (tone == PopupTone.Danger) vibrateOnce()
    }

    private fun bindActions() {
        btnPopupListenTwi.setOnClickListener {
            if (twiAudioPlayer.isSpeaking()) {
                twiAudioPlayer.stop()
            } else {
                twiAudioPlayer.speakDanger(currentScamType)
            }
        }

        btnActivate.setOnClickListener {
            twiAudioPlayer.stop()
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
            twiAudioPlayer.stop()
            finish()
        }
    }

    private fun runModelCheckIfPossible(isKnown: Boolean, matchedPattern: Boolean) {
        if (analysisText.isBlank()) {
            if (!matchedPattern) {
                tvPopupModel.text = getString(
                    if (isKnown) R.string.popup_footer_known else R.string.popup_footer_unknown
                )
            }
            return
        }

        tvPopupModel.text = getString(R.string.popup_footer_checking)
        Thread {
            val outcome = runCatching { analyzer.analyze(analysisText) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome
                    .onSuccess { renderPopupAnalysis(it) }
                    .onFailure { tvPopupModel.text = getString(R.string.popup_footer_failed) }
            }
        }.start()
    }

    private fun renderPopupAnalysis(analysis: FraudAnalysis) {
        val tone = PopupTone.from(analysis.label)
        if (tone.ordinal > currentTone.ordinal) {
            val isDanger = tone == PopupTone.Danger
            val scamType = analysis.scamType
            render(
                tone = tone,
                scamType = scamType,
                title = if (isDanger) {
                    scamType.headline(twi = false).ifBlank { getString(R.string.popup_title_scam) }
                } else {
                    tvTitle.text.toString()
                },
                badge = scamType.label(twi = false).ifBlank {
                    getString(R.string.popup_badge_scam_risk, analysis.score)
                },
                verdict = getString(if (isDanger) R.string.popup_verdict_no_codes else R.string.popup_verdict_careful),
                reason = topReason(analysis.tags)
            )
        }
        tvPopupModel.text = getString(R.string.popup_footer_done, analysis.latencyMs)
    }

    private fun topReason(tags: List<String>): String {
        val first = tags.firstOrNull() ?: return getString(R.string.popup_reason_unknown)
        val extra = tags.size - 1
        return if (extra > 0) {
            getString(R.string.popup_reason_with_more, first, extra)
        } else {
            getString(R.string.popup_reason_single, first)
        }
    }

    private fun vibrateOnce() {
        if (hasVibrated) return
        hasVibrated = true
        val vibrator = ContextCompat.getSystemService(this, Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(DANGER_VIBRATION_PATTERN, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(DANGER_VIBRATION_PATTERN, -1)
        }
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val STATE_VIBRATED = "state_vibrated"
        const val TOP_OFFSET_DP = 12
        const val MAX_HEIGHT_FRACTION = 0.6f
        const val LARGE_FONT_SCALE = 1.3f

        val DANGER_VIBRATION_PATTERN = longArrayOf(0, 220, 120, 220)
    }
}
