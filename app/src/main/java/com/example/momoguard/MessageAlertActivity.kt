package com.example.momoguard

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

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
    private lateinit var btnTrustSender: Button
    private lateinit var btnBlockSender: Button
    private var address: String = ""
    private var senderName: String = ""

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
        btnTrustSender = findViewById(R.id.btnTrustMessageSender)
        btnBlockSender = findViewById(R.id.btnBlockMessageSender)
    }

    private fun render() {
        senderName = intent.getStringExtra("sender").orEmpty()
        address = intent.getStringExtra("address").orEmpty()
        val body = intent.getStringExtra("body").orEmpty()
        val score = intent.getIntExtra("score", 0)
        val title = intent.getStringExtra("title").orEmpty().ifBlank { "Message alert" }
        val detail = intent.getStringExtra("detail").orEmpty()
        val label = runCatching {
            RiskLabel.valueOf(intent.getStringExtra("label").orEmpty())
        }.getOrDefault(RiskLabel.Watch)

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

        tvTitle.text = title
        tvSender.text = if (senderName.isBlank()) address else "$senderName - $address"
        tvBadge.text = "$score% likely spam"
        tvBadge.setBackgroundResource(badgeBackground)
        tvBadge.setTextColor(color(accentColor))
        alertPanel.setBackgroundResource(backgroundRes)
        tvRiskTitle.text = when (label) {
            RiskLabel.Safe -> "Low risk message"
            RiskLabel.Watch -> "Suspicious message"
            RiskLabel.Danger -> "High risk message"
        }
        tvRiskTitle.setTextColor(color(accentColor))
        tvRiskDetail.text = detail
        tvMessageBody.text = body
        ivStatus.setColorFilter(color(accentColor))
    }

    private fun bindActions() {
        btnOpenThread.setOnClickListener {
            startActivity(Intent(this, MessageThreadActivity::class.java).apply {
                putExtra("address", address)
            })
            finish()
        }
        btnDismiss.setOnClickListener { finish() }
        btnTrustSender.setOnClickListener {
            FraudVaultStore.markTrusted(
                applicationContext,
                address,
                senderName.ifBlank { address },
                "Marked trusted from a message alert."
            )
            Toast.makeText(this, "Sender marked trusted.", Toast.LENGTH_SHORT).show()
            finish()
        }
        btnBlockSender.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Block this sender?")
                .setMessage("Future calls from this number will be rejected while live call screening is enabled. Messages remain visible with a warning.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Block") { _, _ ->
                    FraudVaultStore.block(
                        applicationContext,
                        address,
                        senderName.ifBlank { address },
                        "Blocked from a suspicious message alert."
                    )
                    Toast.makeText(this, "Sender blocked.", Toast.LENGTH_SHORT).show()
                    finish()
                }
                .show()
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)
}
