package com.example.momoguard

import android.Manifest
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

class MessageThreadActivity : AppCompatActivity() {

    private lateinit var address: String
    private lateinit var tvThreadTitle: TextView
    private lateinit var tvThreadSubtitle: TextView
    private lateinit var tvThreadAvatar: TextView
    private lateinit var tvThreadBadge: TextView
    private lateinit var tvThreadGuardBanner: TextView
    private lateinit var threadMessages: LinearLayout
    private lateinit var scrollMessages: ScrollView
    private lateinit var etReply: EditText
    private lateinit var btnCallThread: MaterialButton
    private lateinit var btnThreadSafety: MaterialButton
    private var pendingReplyText: String? = null

    private val requestSmsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val queued = pendingReplyText ?: return@registerForActivityResult
        if (granted) {
            sendSms(queued)
        } else {
            openSmsComposer(queued)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_message_thread)

        address = intent.getStringExtra("address")
            .orEmpty()
            .ifBlank { intent.data?.schemeSpecificPart.orEmpty() }
        if (address.isBlank()) {
            finish()
            return
        }

        bindViews()
        bindActions()
        prefillComposer()
        renderThread()
    }

    private fun bindViews() {
        tvThreadTitle = findViewById(R.id.tvThreadTitle)
        tvThreadSubtitle = findViewById(R.id.tvThreadSubtitle)
        tvThreadAvatar = findViewById(R.id.tvThreadAvatar)
        tvThreadBadge = findViewById(R.id.tvThreadBadge)
        tvThreadGuardBanner = findViewById(R.id.tvThreadGuardBanner)
        threadMessages = findViewById(R.id.threadMessages)
        scrollMessages = findViewById(R.id.scrollMessages)
        etReply = findViewById(R.id.etReply)
        btnCallThread = findViewById(R.id.btnCallThread)
        btnThreadSafety = findViewById(R.id.btnThreadSafety)
    }

    private fun bindActions() {
        tvThreadTitle.text = PhoneDirectory.displayName(this, address)
        tvThreadSubtitle.text = address
        tvThreadAvatar.text = PhoneDirectory.initials(this, address)
        tvThreadAvatar.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(PhoneDirectory.color(this@MessageThreadActivity, address))
        }
        tvThreadAvatar.setTextColor(color(R.color.white))

        findViewById<MaterialButton>(R.id.btnBack).setOnClickListener { finish() }
        btnCallThread.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_DIAL
                data = Uri.parse("tel:${Uri.encode(address)}")
            })
        }
        btnThreadSafety.setOnClickListener {
            startActivity(Intent(this, FraudVaultActivity::class.java).apply {
                putExtra(FraudVaultActivity.extraAddress, address)
            })
        }
        findViewById<MaterialButton>(R.id.btnSendReply).setOnClickListener {
            val text = etReply.text.toString().trim()
            if (text.isBlank()) return@setOnClickListener
            dispatchReply(text)
        }
    }

    private fun prefillComposer() {
        val prefill = intent.getStringExtra("sms_body")
            ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: return
        if (prefill.isBlank()) return
        etReply.setText(prefill)
        etReply.setSelection(prefill.length)
    }

    private fun renderThread() {
        val messages = GuardStore.loadConversation(applicationContext, address)
        renderThreadHeader(messages)
        threadMessages.removeAllViews()
        messages.forEach { message ->
            threadMessages.addView(messageBubble(message))
        }
        scrollMessages.post { scrollMessages.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun renderThreadHeader(messages: List<GuardMessage>) {
        val contact = PhoneDirectory.findContact(this, address)
        val vault = FraudVaultStore.reputation(applicationContext, address)
        btnCallThread.visibility = if (canSendAsSms(address)) View.VISIBLE else View.GONE
        when (vault?.status) {
            VaultStatus.Blocked -> renderThreadBadge("Blocked", R.drawable.bg_pill_danger, R.color.guard_danger)
            VaultStatus.Watch -> renderThreadBadge("Watch list", R.drawable.bg_pill_warning, R.color.guard_warning)
            VaultStatus.Trusted -> renderThreadBadge("Trusted", R.drawable.bg_pill_safe, R.color.guard_safe)
            null -> when (contact?.type) {
                ContactType.OfficialSender -> renderThreadBadge("Official sender", R.drawable.bg_pill_neutral, R.color.guard_primary)
                ContactType.Unknown, null -> renderThreadBadge("Unsaved number", R.drawable.bg_pill_warning, R.color.guard_warning)
                ContactType.Personal -> renderThreadBadge("Saved contact", R.drawable.bg_pill_safe, R.color.guard_safe)
            }
        }

        val latestRisk = messages.lastOrNull {
            it.direction == MessageDirection.Incoming && (it.label == RiskLabel.Watch || it.label == RiskLabel.Danger)
        }
        val latestSimulated = messages.lastOrNull { it.simulated }
        when {
            vault?.status == VaultStatus.Blocked -> {
                tvThreadGuardBanner.visibility = View.VISIBLE
                tvThreadGuardBanner.setBackgroundResource(R.drawable.bg_result_danger)
                tvThreadGuardBanner.setTextColor(color(R.color.guard_danger))
                tvThreadGuardBanner.text = "This sender is blocked. Calls are rejected while live screening is enabled, and new messages remain visible with a warning."
            }
            latestRisk != null -> {
                tvThreadGuardBanner.visibility = View.VISIBLE
                tvThreadGuardBanner.setBackgroundResource(
                    if (latestRisk.label == RiskLabel.Danger) R.drawable.bg_result_danger else R.drawable.bg_result_warning
                )
                tvThreadGuardBanner.setTextColor(
                    color(if (latestRisk.label == RiskLabel.Danger) R.color.guard_danger else R.color.guard_warning)
                )
                val reasons = latestRisk.tags.take(2).joinToString(" - ")
                tvThreadGuardBanner.text = if (reasons.isBlank()) {
                    "This conversation recently triggered a safety warning. Verify the sender before acting."
                } else {
                    "This conversation needs a quick check: $reasons"
                }
            }
            contact?.type == ContactType.OfficialSender -> {
                tvThreadGuardBanner.visibility = View.VISIBLE
                tvThreadGuardBanner.setBackgroundResource(R.drawable.bg_status_banner)
                tvThreadGuardBanner.setTextColor(color(R.color.guard_text_muted))
                tvThreadGuardBanner.text = "Official sender IDs can still be spoofed. Check links and tone before acting on urgent requests."
            }
            latestSimulated != null -> {
                tvThreadGuardBanner.visibility = View.VISIBLE
                tvThreadGuardBanner.setBackgroundResource(R.drawable.bg_status_banner)
                tvThreadGuardBanner.setTextColor(color(R.color.guard_text_muted))
                tvThreadGuardBanner.text = "This thread contains an in-app test delivery. It uses the same inbox rendering and scoring path as a live message."
            }
            else -> {
                tvThreadGuardBanner.visibility = View.GONE
            }
        }
    }

    private fun renderThreadBadge(text: String, background: Int, colorRes: Int) {
        tvThreadBadge.text = text
        tvThreadBadge.setBackgroundResource(background)
        tvThreadBadge.setTextColor(color(colorRes))
    }

    private fun dispatchReply(text: String) {
        pendingReplyText = text
        if (!canSendAsSms(address)) {
            GuardStore.saveOutgoingMessage(applicationContext, address, text)
            etReply.setText("")
            pendingReplyText = null
            renderThread()
            Toast.makeText(this, "Saved in thread. This sender may not support direct replies.", Toast.LENGTH_SHORT).show()
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            sendSms(text)
        } else {
            requestSmsPermission.launch(Manifest.permission.SEND_SMS)
        }
    }

    private fun sendSms(text: String) {
        runCatching {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getSmsManagerForSubscriptionId(SubscriptionManager.getDefaultSmsSubscriptionId())
            }
            smsManager?.sendTextMessage(address, null, text, null, null)
                ?: error("SmsManager unavailable")
        }.onSuccess {
            GuardStore.saveOutgoingMessage(applicationContext, address, text)
            etReply.setText("")
            pendingReplyText = null
            renderThread()
            Toast.makeText(this, "Message sent.", Toast.LENGTH_SHORT).show()
        }.onFailure {
            openSmsComposer(text)
        }
    }

    private fun openSmsComposer(text: String) {
        runCatching {
            startActivity(
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(address)}")).apply {
                    putExtra("sms_body", text)
                }
            )
            Toast.makeText(this, "Continue sending in your SMS app.", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Unable to send the message from this device.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun messageBubble(message: GuardMessage): LinearLayout {
        val emphasizeRisk = message.direction == MessageDirection.Incoming &&
            (message.label == RiskLabel.Watch || message.label == RiskLabel.Danger)
        val bubbleMaxWidth = (resources.displayMetrics.widthPixels * 0.76f).toInt()

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                topMargin = dp(8)
                gravity = if (message.direction == MessageDirection.Outgoing) Gravity.END else Gravity.START
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setBackgroundResource(bubbleBackground(message))

            if (message.simulated) {
                addView(TextView(this@MessageThreadActivity).apply {
                    text = "In-app test"
                    textSize = 11f
                    maxWidth = bubbleMaxWidth
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(
                        color(
                            if (message.direction == MessageDirection.Outgoing) R.color.white else R.color.guard_primary
                        )
                    )
                })
            }

            if (emphasizeRisk) {
                addView(TextView(this@MessageThreadActivity).apply {
                    text = when (message.label) {
                        RiskLabel.Danger -> "Needs review ${message.score ?: 0}%"
                        RiskLabel.Watch -> "Check sender ${message.score ?: 0}%"
                        else -> ""
                    }
                    textSize = 11f
                    maxWidth = bubbleMaxWidth
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(color(textColorFor(message)))
                    if (message.simulated) {
                        setPadding(0, dp(6), 0, 0)
                    }
                })
            }

            addView(TextView(this@MessageThreadActivity).apply {
                text = message.body
                textSize = 14f
                maxWidth = bubbleMaxWidth
                setTextColor(color(if (message.direction == MessageDirection.Outgoing) R.color.white else R.color.guard_text))
                if (emphasizeRisk || message.simulated) {
                    setPadding(0, dp(6), 0, 0)
                }
            })

            addView(TextView(this@MessageThreadActivity).apply {
                text = timeLabel(message.timestamp)
                textSize = 11f
                maxWidth = bubbleMaxWidth
                setTextColor(color(if (message.direction == MessageDirection.Outgoing) R.color.white else R.color.guard_text_muted))
                setPadding(0, dp(6), 0, 0)
                gravity = Gravity.END
            })
        }
    }

    private fun bubbleBackground(message: GuardMessage): Int {
        return when {
            message.direction == MessageDirection.Outgoing -> R.drawable.bg_message_outgoing
            message.label == RiskLabel.Danger -> R.drawable.bg_message_danger
            message.label == RiskLabel.Watch -> R.drawable.bg_message_warning
            else -> R.drawable.bg_message_incoming
        }
    }

    private fun textColorFor(message: GuardMessage): Int {
        return when {
            message.direction == MessageDirection.Outgoing -> R.color.white
            message.label == RiskLabel.Danger -> R.color.guard_danger
            message.label == RiskLabel.Watch -> R.color.guard_warning
            else -> R.color.guard_text
        }
    }

    private fun canSendAsSms(value: String): Boolean {
        return value.matches(Regex("^[+0-9]{3,}$"))
    }

    private fun timeLabel(timestamp: Long): String {
        return java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.US).format(java.util.Date(timestamp))
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
