package com.example.momoguard

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.Call
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import java.util.Locale

class CallSessionActivity : AppCompatActivity(), DialerCallManager.Listener {

    private lateinit var tvStateLabel: TextView
    private lateinit var tvDemoBadge: TextView
    private lateinit var heldCallBar: LinearLayout
    private lateinit var tvHeldCallInfo: TextView
    private lateinit var btnSwapCalls: MaterialButton
    private lateinit var callWaitingCard: LinearLayout
    private lateinit var waitingBadgeCircle: View
    private lateinit var ivWaitingIcon: ImageView
    private lateinit var tvWaitingHeader: TextView
    private lateinit var tvWaitingScore: TextView
    private lateinit var tvWaitingCaller: TextView
    private lateinit var tvWaitingDetail: TextView
    private lateinit var btnDeclineWaiting: MaterialButton
    private lateinit var btnAnswerWaiting: MaterialButton
    private lateinit var tvCallAvatar: TextView
    private lateinit var tvCallName: TextView
    private lateinit var tvCallNumber: TextView
    private lateinit var tvCallContext: TextView
    private lateinit var tvCallerBadge: TextView
    private lateinit var riskPanel: LinearLayout
    private lateinit var ivRiskIcon: ImageView
    private lateinit var tvRiskTitle: TextView
    private lateinit var tvRiskDetail: TextView
    private lateinit var routeScroller: HorizontalScrollView
    private lateinit var routeOptionContainer: LinearLayout
    private lateinit var btnAnswer: Button
    private lateinit var btnDecline: Button
    private lateinit var btnEndCall: Button
    private lateinit var btnMute: MaterialButton
    private lateinit var btnReturnHome: MaterialButton
    private lateinit var sidebar: InCallGuardSidebar

    private var demoMode = false
    private var demoMuted = false
    private var demoRoute = "earpiece"
    private var demoPrimaryCall: SecondaryCallSnapshot? = null
    private var demoWaitingCall: SecondaryCallSnapshot? = null
    private var demoHeldCall: SecondaryCallSnapshot? = null
    private var lastSnapshot: CallUiSnapshot? = null
    private var lastWaitingKey: String? = null
    private var activeCallStartElapsed = 0L
    private var baseStateLabel = "In call"

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (activeCallStartElapsed > 0L) {
                val elapsedSec = ((SystemClock.elapsedRealtime() - activeCallStartElapsed) / 1000L).coerceAtLeast(0L)
                val minutes = elapsedSec / 60L
                val seconds = elapsedSec % 60L
                tvStateLabel.text = String.format(Locale.US, "%s  %02d:%02d", baseStateLabel, minutes, seconds)
                timerHandler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        setContentView(R.layout.activity_call_session)
        demoMode = intent.getBooleanExtra(EXTRA_DEMO_MODE, false)

        bindViews()
        sidebar = InCallGuardSidebar(
            context = this,
            root = findViewById(R.id.callSessionRoot),
            onHangUp = { endOrExitCall() },
            onCheckSms = { number -> openSmsCheck(number) },
            onOneTapCallback = { target ->
                if (demoMode) {
                    Toast.makeText(
                        this,
                        "${target.buttonTitleEn} (${target.subtitleEn})",
                        Toast.LENGTH_LONG
                    ).show()
                    OneTapCallbackHelper.hangUpAndDial(this, target.dialNumber)
                    finish()
                } else {
                    OneTapCallbackHelper.hangUpAndDial(this, target.dialNumber)
                }
            }
        )
        bindActions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (sidebar.isOpen) {
                    sidebar.close()
                } else {
                    finish()
                }
            }
        })

        if (demoMode) {
            tvDemoBadge.visibility = View.VISIBLE
            activeCallStartElapsed = SystemClock.elapsedRealtime() - 102_000L // starts at 01:42 like Slide 5
            initDemoCalls()
            onCallChanged(buildDemoSnapshot())
            if (intent.getBooleanExtra(EXTRA_DEMO_OPEN_SIDEBAR, false)) {
                findViewById<View>(R.id.callSessionRoot).post { sidebar.open() }
            }
        }
    }

    override fun onDestroy() {
        sidebar.release()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        if (!demoMode) {
            DialerCallManager.registerListener(this)
        } else if (activeCallStartElapsed > 0L) {
            startTimer()
        }
    }

    override fun onStop() {
        stopTimer()
        if (!demoMode) {
            DialerCallManager.unregisterListener(this)
        }
        super.onStop()
    }

    override fun onCallChanged(snapshot: CallUiSnapshot?) {
        if (snapshot == null) {
            finish()
            return
        }
        lastSnapshot = snapshot

        baseStateLabel = if (snapshot.state == Call.STATE_ACTIVE) "In call" else snapshot.stateLabel
        if (snapshot.state == Call.STATE_ACTIVE) {
            if (activeCallStartElapsed == 0L) {
                activeCallStartElapsed = SystemClock.elapsedRealtime()
            }
            startTimer()
        } else {
            stopTimer()
            activeCallStartElapsed = 0L
            tvStateLabel.text = snapshot.stateLabel
        }

        tvCallName.text = snapshot.displayName
        tvCallNumber.text = snapshot.number
        tvCallNumber.visibility = if (snapshot.displayName == snapshot.number) View.GONE else View.VISIBLE
        tvCallContext.text = snapshot.recentContext

        val initials = if (snapshot.knownContact) {
            val fromDirectory = PhoneDirectory.findContact(this, snapshot.number)
            if (fromDirectory != null) {
                PhoneDirectory.initials(this, snapshot.number)
            } else {
                snapshot.displayName
                    .trim()
                    .split(Regex("\\s+"))
                    .take(2)
                    .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                    .joinToString("")
                    .ifBlank { PhoneDirectory.initials(this, snapshot.number) }
            }
        } else {
            "?"
        }
        tvCallAvatar.text = initials
        tvCallAvatar.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(
                if (snapshot.knownContact) {
                    PhoneDirectory.color(this@CallSessionActivity, snapshot.number)
                } else {
                    color(R.color.guard_surface_soft)
                }
            )
        }
        tvCallAvatar.setTextColor(
            color(if (snapshot.knownContact) R.color.white else R.color.guard_text)
        )

        tvCallerBadge.text = when {
            snapshot.knownContact -> getString(R.string.popup_badge_known)
            snapshot.warningLabel == RiskLabel.Danger ->
                if (snapshot.scamType != ScamType.None) {
                    snapshot.scamType.label(twi = false)
                } else {
                    ScamType.GeneralScam.label(twi = false)
                }
            snapshot.repeatedUnknownCaller -> getString(R.string.popup_badge_pattern)
            else -> getString(R.string.popup_badge_not_in_contacts)
        }
        tvCallerBadge.setBackgroundResource(
            when {
                snapshot.knownContact -> R.drawable.bg_pill_safe
                snapshot.warningLabel == RiskLabel.Danger -> R.drawable.bg_pill_danger
                else -> R.drawable.bg_pill_warning
            }
        )
        tvCallerBadge.setTextColor(
            color(
                when {
                    snapshot.knownContact -> R.color.guard_safe
                    snapshot.warningLabel == RiskLabel.Danger -> R.color.guard_danger
                    else -> R.color.guard_warning
                }
            )
        )

        val riskAccent = color(
            when (snapshot.warningLabel) {
                RiskLabel.Safe -> R.color.guard_safe
                RiskLabel.Watch -> R.color.guard_warning
                RiskLabel.Danger -> R.color.guard_danger
            }
        )
        riskPanel.setBackgroundResource(
            when (snapshot.warningLabel) {
                RiskLabel.Safe -> R.drawable.bg_verdict_safe
                RiskLabel.Watch -> R.drawable.bg_verdict_warning
                RiskLabel.Danger -> R.drawable.bg_verdict_danger
            }
        )
        ivRiskIcon.setImageResource(
            when (snapshot.warningLabel) {
                RiskLabel.Safe -> R.drawable.ic_shield_check
                RiskLabel.Watch -> R.drawable.ic_warning
                RiskLabel.Danger -> snapshot.scamType.dangerIconRes
            }
        )
        ivRiskIcon.setColorFilter(riskAccent)
        tvRiskTitle.text = snapshot.warningTitle
        tvRiskTitle.setTextColor(riskAccent)
        tvRiskDetail.text = snapshot.warningDetail

        btnAnswer.visibility = if (snapshot.canAnswer) View.VISIBLE else View.GONE
        btnDecline.visibility = if (snapshot.canDecline) View.VISIBLE else View.GONE
        btnEndCall.visibility = if (snapshot.canAnswer) View.GONE else View.VISIBLE

        btnMute.isEnabled = snapshot.canToggleAudio
        btnMute.alpha = if (snapshot.canToggleAudio) 1f else 0.5f
        btnMute.text = getString(if (snapshot.muted) R.string.call_action_muted else R.string.call_action_mute)
        btnMute.setTextColor(color(if (snapshot.muted) R.color.guard_warning else R.color.guard_text))

        renderHeldCallBar(snapshot.heldCall)
        renderCallWaitingCard(snapshot.waitingCall)
        renderAudioRoutes(snapshot)

        val secondaryForSidebar = (snapshot.waitingCall ?: snapshot.heldCall)?.toCallUiSnapshot()
        sidebar.updateCalls(
            primary = snapshot,
            secondary = secondaryForSidebar,
            focusSecondary = false
        )
    }

    private fun renderHeldCallBar(held: SecondaryCallSnapshot?) {
        if (held == null) {
            heldCallBar.visibility = View.GONE
            return
        }
        heldCallBar.visibility = View.VISIBLE
        tvHeldCallInfo.text = getString(R.string.call_held_label, held.displayName)
    }

    private fun renderCallWaitingCard(waiting: SecondaryCallSnapshot?) {
        if (waiting == null) {
            callWaitingCard.visibility = View.GONE
            lastWaitingKey = null
            return
        }
        callWaitingCard.visibility = View.VISIBLE

        val accentRes = when (waiting.warningLabel) {
            RiskLabel.Danger -> R.color.guard_danger
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Safe -> R.color.guard_safe
        }
        val bgRes = when (waiting.warningLabel) {
            RiskLabel.Danger -> R.drawable.bg_verdict_danger
            RiskLabel.Watch -> R.drawable.bg_verdict_warning
            RiskLabel.Safe -> R.drawable.bg_verdict_safe
        }
        val iconRes = when (waiting.warningLabel) {
            RiskLabel.Danger -> waiting.scamType.dangerIconRes
            RiskLabel.Watch -> R.drawable.ic_warning
            RiskLabel.Safe -> R.drawable.ic_shield_check
        }
        val accent = color(accentRes)

        callWaitingCard.setBackgroundResource(bgRes)
        ViewCompat.setBackgroundTintList(waitingBadgeCircle, ColorStateList.valueOf(accent))
        ivWaitingIcon.setImageResource(iconRes)
        tvWaitingHeader.text = getString(R.string.call_waiting_badge)
        tvWaitingScore.setTextColor(accent)
        tvWaitingScore.text = if (waiting.warningLabel == RiskLabel.Danger && waiting.scamType != ScamType.None) {
            waiting.scamType.label(twi = false)
        } else {
            waiting.warningLabel.displayName
        }
        tvWaitingCaller.text = "${waiting.warningTitle} · ${waiting.displayName}"
        tvWaitingDetail.text = waiting.warningDetail

        btnDeclineWaiting.setTextColor(accent)
        btnAnswerWaiting.backgroundTintList = ColorStateList.valueOf(
            if (waiting.warningLabel == RiskLabel.Danger) accent else color(R.color.guard_primary)
        )

        val key = "${waiting.number}:${waiting.warningLabel.name}"
        if (key != lastWaitingKey) {
            lastWaitingKey = key
            if (waiting.warningLabel == RiskLabel.Danger) {
                vibrateDangerWaiting()
            }
        }
    }

    private fun renderAudioRoutes(snapshot: CallUiSnapshot) {
        routeOptionContainer.removeAllViews()
        if (snapshot.audioRoutes.isEmpty()) {
            routeScroller.visibility = View.GONE
            return
        }
        routeScroller.visibility = View.VISIBLE
        snapshot.audioRoutes.forEach { option ->
            routeOptionContainer.addView(
                MaterialButton(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = dp(8)
                    }
                    minWidth = 0
                    insetTop = 0
                    insetBottom = 0
                    text = option.label
                    isAllCaps = false
                    setTypeface(typeface, Typeface.BOLD)
                    textSize = 12f
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setBackgroundResource(
                        if (option.selected) R.drawable.bg_pill_safe else R.drawable.bg_icon_button
                    )
                    setTextColor(color(if (option.selected) R.color.guard_safe else R.color.guard_text))
                    setOnClickListener {
                        if (demoMode) {
                            demoRoute = option.key
                            onCallChanged(buildDemoSnapshot())
                        } else {
                            DialerCallManager.selectAudioRoute(option.key)
                        }
                    }
                }
            )
        }
    }

    private fun bindViews() {
        tvStateLabel = findViewById(R.id.tvStateLabel)
        tvDemoBadge = findViewById(R.id.tvDemoBadge)
        heldCallBar = findViewById(R.id.heldCallBar)
        tvHeldCallInfo = findViewById(R.id.tvHeldCallInfo)
        btnSwapCalls = findViewById(R.id.btnSwapCalls)
        callWaitingCard = findViewById(R.id.callWaitingCard)
        waitingBadgeCircle = findViewById(R.id.waitingBadgeCircle)
        ivWaitingIcon = findViewById(R.id.ivWaitingIcon)
        tvWaitingHeader = findViewById(R.id.tvWaitingHeader)
        tvWaitingScore = findViewById(R.id.tvWaitingScore)
        tvWaitingCaller = findViewById(R.id.tvWaitingCaller)
        tvWaitingDetail = findViewById(R.id.tvWaitingDetail)
        btnDeclineWaiting = findViewById(R.id.btnDeclineWaiting)
        btnAnswerWaiting = findViewById(R.id.btnAnswerWaiting)
        tvCallAvatar = findViewById(R.id.tvCallAvatar)
        tvCallName = findViewById(R.id.tvCallName)
        tvCallNumber = findViewById(R.id.tvCallNumber)
        tvCallContext = findViewById(R.id.tvCallContext)
        tvCallerBadge = findViewById(R.id.tvCallerBadge)
        riskPanel = findViewById(R.id.riskPanel)
        ivRiskIcon = findViewById(R.id.ivRiskIcon)
        tvRiskTitle = findViewById(R.id.tvRiskTitle)
        tvRiskDetail = findViewById(R.id.tvRiskDetail)
        routeScroller = findViewById(R.id.routeScroller)
        routeOptionContainer = findViewById(R.id.routeOptionContainer)
        btnAnswer = findViewById(R.id.btnAnswer)
        btnDecline = findViewById(R.id.btnDecline)
        btnEndCall = findViewById(R.id.btnEndCall)
        btnMute = findViewById(R.id.btnMute)
        btnReturnHome = findViewById(R.id.btnReturnHome)
    }

    private fun bindActions() {
        btnAnswer.setOnClickListener { DialerCallManager.answer() }
        btnDecline.setOnClickListener { DialerCallManager.decline() }
        btnEndCall.setOnClickListener { endOrExitCall() }
        btnMute.setOnClickListener {
            if (demoMode) {
                demoMuted = !demoMuted
                onCallChanged(buildDemoSnapshot())
            } else {
                DialerCallManager.toggleMute()
            }
        }
        btnReturnHome.setOnClickListener { finish() }
        riskPanel.setOnClickListener { sidebar.open() }

        callWaitingCard.setOnClickListener {
            val snap = lastSnapshot ?: return@setOnClickListener
            val waiting = snap.waitingCall ?: return@setOnClickListener
            sidebar.updateCalls(
                primary = snap,
                secondary = waiting.toCallUiSnapshot(),
                focusSecondary = true
            )
            sidebar.open()
        }

        btnDeclineWaiting.setOnClickListener {
            if (demoMode) {
                demoWaitingCall = null
                Toast.makeText(this, "Waiting call declined — active call stayed connected", Toast.LENGTH_SHORT).show()
                onCallChanged(buildDemoSnapshot())
            } else {
                DialerCallManager.declineWaitingCall()
            }
        }

        btnAnswerWaiting.setOnClickListener {
            if (demoMode) {
                val waiting = demoWaitingCall ?: return@setOnClickListener
                demoHeldCall = demoPrimaryCall?.copy(isRinging = false)
                demoPrimaryCall = waiting.copy(isRinging = false)
                demoWaitingCall = null
                onCallChanged(buildDemoSnapshot())
            } else {
                DialerCallManager.answerWaitingCall()
            }
        }

        btnSwapCalls.setOnClickListener {
            if (demoMode) {
                val held = demoHeldCall ?: return@setOnClickListener
                val current = demoPrimaryCall ?: return@setOnClickListener
                demoPrimaryCall = held.copy(isRinging = false)
                demoHeldCall = current.copy(isRinging = false)
                onCallChanged(buildDemoSnapshot())
            } else {
                DialerCallManager.swapCalls()
            }
        }

        tvStateLabel.setTypeface(tvStateLabel.typeface, Typeface.BOLD)
    }

    private fun endOrExitCall() {
        if (demoMode) {
            val held = demoHeldCall
            if (held != null) {
                // Ending the current call resumes the held call, just like Telecom does.
                demoPrimaryCall = held.copy(isRinging = false)
                demoHeldCall = null
                Toast.makeText(this, "Ended call — resumed ${held.displayName}", Toast.LENGTH_SHORT).show()
                onCallChanged(buildDemoSnapshot())
            } else {
                Toast.makeText(this, "Call ended — verify through the official line", Toast.LENGTH_SHORT).show()
                finish()
            }
        } else {
            DialerCallManager.end()
        }
    }

    private fun openSmsCheck(number: String) {
        val hasStoredMessages = number.isNotBlank() &&
            GuardStore.loadConversation(this, number).isNotEmpty()
        val target = if (hasStoredMessages) {
            Intent(this, MessageThreadActivity::class.java).apply {
                putExtra("address", number)
            }
        } else {
            Intent(this, GuardToolsActivity::class.java)
        }
        target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(target)
    }

    private fun initDemoCalls() {
        val includeWaiting = intent.getBooleanExtra(EXTRA_DEMO_WAITING, false)
        if (includeWaiting) {
            demoPrimaryCall = SecondaryCallSnapshot(
                displayName = "Mom",
                number = "+233 24 111 2233",
                knownContact = true,
                warningTitle = "Saved contact",
                warningDetail = "Saved in your contacts. Guard stays quiet while you talk.",
                warningLabel = RiskLabel.Safe,
                riskScore = 10,
                isRinging = false
            )
            demoWaitingCall = SecondaryCallSnapshot(
                displayName = "+233 50 267 9402",
                number = "+233 50 267 9402",
                knownContact = false,
                warningTitle = ScamType.FakeReversal.headline(twi = false),
                warningDetail = "Risky SMS from this number 3 min ago. Do not share a PIN or reversal code.",
                warningLabel = RiskLabel.Danger,
                riskScore = 82,
                isRinging = true,
                scamType = ScamType.FakeReversal
            )
            demoHeldCall = null
        } else {
            val number = intent.getStringExtra(EXTRA_DEMO_NUMBER).orEmpty().ifBlank { "+233 24 000 0000" }
            val score = intent.getIntExtra(EXTRA_DEMO_SCORE, 82)
            val label = runCatching {
                RiskLabel.valueOf(intent.getStringExtra(EXTRA_DEMO_LABEL).orEmpty())
            }.getOrDefault(RiskLabel.Danger)
            val reason = intent.getStringExtra(EXTRA_DEMO_REASON).orEmpty()
                .ifBlank { "Unknown number, risky SMS 3 min ago. Tap the Guard handle on the right to check." }
            val demoType = if (label == RiskLabel.Danger) ScamType.PinOrOtpRequest else ScamType.None

            demoPrimaryCall = SecondaryCallSnapshot(
                displayName = number,
                number = number,
                knownContact = false,
                warningTitle = if (label == RiskLabel.Danger) demoType.headline(twi = false) else "Unknown caller",
                warningDetail = reason,
                warningLabel = label,
                riskScore = score,
                isRinging = false,
                scamType = demoType
            )
            demoWaitingCall = null
            demoHeldCall = null
        }
    }

    private fun buildDemoSnapshot(): CallUiSnapshot {
        val primary = demoPrimaryCall ?: SecondaryCallSnapshot(
            displayName = "+233 24 000 0000",
            number = "+233 24 000 0000",
            knownContact = false,
            warningTitle = ScamType.PinOrOtpRequest.headline(twi = false),
            warningDetail = "Unknown number, risky SMS 3 min ago.",
            warningLabel = RiskLabel.Danger,
            riskScore = 82,
            isRinging = false,
            scamType = ScamType.PinOrOtpRequest
        )

        return CallUiSnapshot(
            displayName = primary.displayName,
            number = primary.number,
            stateLabel = "In call",
            state = Call.STATE_ACTIVE,
            knownContact = primary.knownContact,
            repeatedUnknownCaller = false,
            warningTitle = primary.warningTitle,
            warningDetail = primary.warningDetail,
            warningLabel = primary.warningLabel,
            riskScore = primary.riskScore,
            recentContext = if (primary.knownContact) {
                "Saved contact · trusted number"
            } else {
                "Unknown number · risky SMS 3 min ago"
            },
            canAnswer = false,
            canDecline = false,
            canEnd = true,
            canToggleAudio = true,
            muted = demoMuted,
            audioRoutes = listOf(
                AudioRouteOption("earpiece", "Phone", demoRoute == "earpiece"),
                AudioRouteOption("speaker", "Speaker", demoRoute == "speaker")
            ),
            waitingCall = demoWaitingCall,
            heldCall = demoHeldCall,
            scamType = primary.scamType
        )
    }

    private fun vibrateDangerWaiting() {
        val vibrator = ContextCompat.getSystemService(this, Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        val pattern = longArrayOf(0, 180, 100, 180)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }

    private fun startTimer() {
        timerHandler.removeCallbacks(timerRunnable)
        timerHandler.post(timerRunnable)
    }

    private fun stopTimer() {
        timerHandler.removeCallbacks(timerRunnable)
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_DEMO_MODE = "demo_mode"
        const val EXTRA_DEMO_NUMBER = "demo_number"
        const val EXTRA_DEMO_SCORE = "demo_score"
        const val EXTRA_DEMO_LABEL = "demo_label"
        const val EXTRA_DEMO_REASON = "demo_reason"
        const val EXTRA_DEMO_OPEN_SIDEBAR = "demo_open_sidebar"
        const val EXTRA_DEMO_WAITING = "demo_waiting"
    }
}
