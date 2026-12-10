package com.example.momoguard

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MessageAlertActivity : AppCompatActivity() {

    private lateinit var ivStatus: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvSender: TextView
    private lateinit var tvBadge: TextView
    private lateinit var alertPanel: LinearLayout
    private lateinit var tvRiskTitle: TextView
    private lateinit var tvRiskDetail: TextView
    private lateinit var tvMessageBody: TextView
    private lateinit var btnOpenThread: Button
    private lateinit var btnDismiss: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        setContentView(R.layout.activity_message_alert)
        bindViews()
        render()
        bindActions()
    }

    private fun bindViews() {
        ivStatus = findViewById(R.id.ivMessageStatus)
        tvTitle = findViewById(R.id.tvMessageAlertTitle)
        tvSender = findViewById(R.id.tvMessageAlertSender)
        tvBadge = findViewById(R.id.tvMessageAlertBadge)
        alertPanel = findViewById(R.id.messageAlertPanel)
        tvRiskTitle = findViewById(R.id.tvMessageRisk)
        tvRiskDetail = findViewById(R.id.tvMessageAlertDetail)
        tvMessageBody = findViewById(R.id.tvMessageAlertBody)
        btnOpenThread = findViewById(R.id.btnOpenThread)
        btnDismiss = findViewById(R.id.btnDismissMessageAlert)
    }

    private fun render() {
        val sender = intent.getStringExtra("sender").orEmpty()
        val address = intent.getStringExtra("address").orEmpty()
        val body = intent.getStringExtra("body").orEmpty()
        val title = intent.getStringExtra("title").orEmpty().ifBlank { "Message alert" }
        val detail = intent.getStringExtra("detail").orEmpty()
        val label = runCatching {
            RiskLabel.valueOf(intent.getStringExtra("label").orEmpty())
        }.getOrDefault(RiskLabel.Watch)
        val scamType = ScamType.fromNameOrNull(intent.getStringExtra("scam_type"))
            ?: if (label == RiskLabel.Safe) ScamType.None else RiskSignalScorer.classifyScamType(body, label)

        val accentColor = when (label) {
            RiskLabel.Safe -> R.color.guard_safe
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Danger -> R.color.guard_danger
        }
        val backgroundRes = when (label) {
            RiskLabel.Safe -> R.drawable.bg_result_safe
            RiskLabel.Watch -> R.drawable.bg_result_warning
            RiskLabel.Danger -> R.drawable.bg_result_danger
        }
        val badgeBackground = when (label) {
            RiskLabel.Safe -> R.drawable.bg_pill_safe
            RiskLabel.Watch -> R.drawable.bg_pill_warning
            RiskLabel.Danger -> R.drawable.bg_pill_danger
        }
        val iconRes = when (label) {
            RiskLabel.Safe -> R.drawable.ic_shield_check
            RiskLabel.Watch -> R.drawable.ic_warning
            RiskLabel.Danger -> scamType.dangerIconRes
        }

        val namedBadge = scamType.label(twi = false).ifBlank {
            when (label) {
                RiskLabel.Safe -> "Low risk"
                RiskLabel.Watch -> "Watch"
                RiskLabel.Danger -> ScamType.GeneralScam.label(twi = false)
            }
        }

        tvTitle.text = title
        tvSender.text = if (sender.isBlank()) address else "$sender - $address"
        tvBadge.text = namedBadge
        tvBadge.setBackgroundResource(badgeBackground)
        tvBadge.setTextColor(color(accentColor))
        alertPanel.setBackgroundResource(backgroundRes)
        tvRiskTitle.text = when {
            label == RiskLabel.Safe -> "Low risk message"
            scamType != ScamType.None -> scamType.headline(twi = false)
            label == RiskLabel.Watch -> "Suspicious message"
            else -> "High risk message"
        }
        tvRiskTitle.setTextColor(color(accentColor))
        tvRiskDetail.text = detail.ifBlank { scamType.rule(twi = false) }
        tvMessageBody.text = body
        ivStatus.setImageResource(iconRes)
        ivStatus.setColorFilter(color(accentColor))
    }

    private fun bindActions() {
        btnOpenThread.setOnClickListener {
            startActivity(android.content.Intent(this, MessageThreadActivity::class.java).apply {
                putExtra("address", intent.getStringExtra("address"))
            })
            finish()
        }
        btnDismiss.setOnClickListener { finish() }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)
}
