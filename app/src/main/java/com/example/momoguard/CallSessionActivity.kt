package com.example.momoguard

import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

class CallSessionActivity : AppCompatActivity(), DialerCallManager.Listener {

    private lateinit var tvStateLabel: TextView
    private lateinit var tvCallAvatar: TextView
    private lateinit var tvCallName: TextView
    private lateinit var tvCallNumber: TextView
    private lateinit var tvCallContext: TextView
    private lateinit var tvCallerBadge: TextView
    private lateinit var riskPanel: LinearLayout
    private lateinit var tvRiskTitle: TextView
    private lateinit var tvRiskDetail: TextView
    private lateinit var routeScroller: HorizontalScrollView
    private lateinit var routeOptionContainer: LinearLayout
    private lateinit var btnAnswer: Button
    private lateinit var btnDecline: Button
    private lateinit var btnEndCall: Button
    private lateinit var btnMute: MaterialButton
    private lateinit var btnReturnHome: MaterialButton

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
        bindViews()
        bindActions()
    }

    override fun onStart() {
        super.onStart()
        DialerCallManager.registerListener(this)
    }

    override fun onStop() {
        DialerCallManager.unregisterListener(this)
        super.onStop()
    }

    override fun onCallChanged(snapshot: CallUiSnapshot?) {
        if (snapshot == null) {
            finish()
            return
        }

        tvStateLabel.text = snapshot.stateLabel
        tvCallName.text = snapshot.displayName
        tvCallNumber.text = snapshot.number
        tvCallContext.text = snapshot.recentContext
        tvCallAvatar.text = PhoneDirectory.initials(this, snapshot.number)
        tvCallAvatar.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(PhoneDirectory.color(this@CallSessionActivity, snapshot.number))
        }
        tvCallAvatar.setTextColor(color(R.color.white))

        tvCallerBadge.text = when {
            snapshot.knownContact -> "Saved contact"
            snapshot.repeatedUnknownCaller -> "Pattern noticed"
            else -> "Guard active"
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

        riskPanel.setBackgroundResource(
            when (snapshot.warningLabel) {
                RiskLabel.Safe -> R.drawable.bg_result_safe
                RiskLabel.Watch -> R.drawable.bg_result_warning
                RiskLabel.Danger -> R.drawable.bg_result_danger
            }
        )
        tvRiskTitle.text = snapshot.warningTitle
        tvRiskTitle.setTextColor(
            color(
                when (snapshot.warningLabel) {
                    RiskLabel.Safe -> R.color.guard_safe
                    RiskLabel.Watch -> R.color.guard_warning
                    RiskLabel.Danger -> R.color.guard_danger
                }
            )
        )
        tvRiskDetail.text = snapshot.warningDetail

        btnAnswer.visibility = if (snapshot.canAnswer) View.VISIBLE else View.GONE
        btnDecline.visibility = if (snapshot.canDecline) View.VISIBLE else View.GONE
        btnEndCall.visibility = if (snapshot.canAnswer) View.GONE else View.VISIBLE

        btnMute.isEnabled = snapshot.canToggleAudio
        btnMute.alpha = if (snapshot.canToggleAudio) 1f else 0.5f
        btnMute.text = if (snapshot.muted) "Muted" else "Mute"
        btnMute.setBackgroundResource(if (snapshot.muted) R.drawable.bg_pill_warning else R.drawable.bg_icon_button)
        btnMute.setTextColor(color(if (snapshot.muted) R.color.guard_warning else R.color.guard_text))

        renderAudioRoutes(snapshot)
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
                    setOnClickListener { DialerCallManager.selectAudioRoute(option.key) }
                }
            )
        }
    }

    private fun bindViews() {
        tvStateLabel = findViewById(R.id.tvStateLabel)
        tvCallAvatar = findViewById(R.id.tvCallAvatar)
        tvCallName = findViewById(R.id.tvCallName)
        tvCallNumber = findViewById(R.id.tvCallNumber)
        tvCallContext = findViewById(R.id.tvCallContext)
        tvCallerBadge = findViewById(R.id.tvCallerBadge)
        riskPanel = findViewById(R.id.riskPanel)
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
        btnEndCall.setOnClickListener { DialerCallManager.end() }
        btnMute.setOnClickListener { DialerCallManager.toggleMute() }
        btnReturnHome.setOnClickListener { finish() }

        tvStateLabel.setTypeface(tvStateLabel.typeface, Typeface.BOLD)
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
