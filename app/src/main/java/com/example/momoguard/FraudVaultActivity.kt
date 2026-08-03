package com.example.momoguard

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FraudVaultActivity : AppCompatActivity() {

    private lateinit var tvVaultSummary: TextView
    private lateinit var tvVaultEmpty: TextView
    private lateinit var vaultList: LinearLayout
    private val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.US)
    private var targetAddress: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fraud_vault)
        targetAddress = intent.getStringExtra(extraAddress).orEmpty()

        tvVaultSummary = findViewById(R.id.tvVaultSummary)
        tvVaultEmpty = findViewById(R.id.tvVaultEmpty)
        vaultList = findViewById(R.id.vaultList)
        findViewById<MaterialButton>(R.id.btnVaultBack).setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        renderVault()
    }

    private fun renderVault() {
        val records = FraudVaultStore.loadAll(applicationContext)
        val blocked = records.count { it.status == VaultStatus.Blocked }
        val watched = records.count { it.status == VaultStatus.Watch }
        val trusted = records.count { it.status == VaultStatus.Trusted }
        tvVaultSummary.text = "$blocked blocked  |  $watched watched  |  $trusted trusted"

        vaultList.removeAllViews()
        val targetRecord = records.firstOrNull {
            PhoneDirectory.normalizeAddress(it.address) == PhoneDirectory.normalizeAddress(targetAddress)
        }
        if (targetAddress.isNotBlank() && targetRecord == null) {
            vaultList.addView(createRecordRow(null, targetAddress))
        }

        val ordered = if (targetRecord == null) {
            records
        } else {
            listOf(targetRecord) + records.filterNot { it.address == targetRecord.address }
        }
        ordered.forEach { vaultList.addView(createRecordRow(it, it.address)) }

        tvVaultEmpty.visibility = if (records.isEmpty() && targetAddress.isBlank()) View.VISIBLE else View.GONE
    }

    private fun createRecordRow(record: FraudVaultRecord?, address: String): LinearLayout {
        val displayName = record?.displayName
            ?: PhoneDirectory.displayName(this, address).ifBlank { address }
        val status = record?.status
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(14))
            setBackgroundResource(R.drawable.bg_list_row)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val identity = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@FraudVaultActivity).apply {
                text = displayName
                textSize = 16f
                setTextColor(color(R.color.guard_text))
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(this@FraudVaultActivity).apply {
                text = address
                textSize = 12f
                setTextColor(color(R.color.guard_text_muted))
                setPadding(0, dp(3), 0, 0)
            })
        }
        heading.addView(identity)
        heading.addView(statusBadge(status))
        row.addView(heading)

        row.addView(TextView(this).apply {
            text = when {
                record == null -> "No reputation decision yet. Choose how MoMoGuard should handle this sender."
                record.evidence.isEmpty() -> "No evidence has been recorded."
                else -> record.evidence.first().detail
            }
            textSize = 13f
            setTextColor(color(R.color.guard_text_muted))
            setPadding(0, dp(10), 0, 0)
        })

        if (record != null) {
            row.addView(TextView(this).apply {
                val updated = dateFormat.format(Date(record.updatedAt))
                text = record.reputationScore.toString() + "% reputation risk | " +
                    record.evidence.size + " evidence items | " + updated
                textSize = 11f
                setTextColor(color(R.color.guard_text_muted))
                setPadding(0, dp(8), 0, 0)
            })
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        actions.addView(statusButton("Trust", R.color.guard_safe, status == VaultStatus.Trusted) {
            FraudVaultStore.markTrusted(
                applicationContext,
                address,
                displayName,
                "Marked trusted from the fraud vault."
            )
            renderVault()
        })
        actions.addView(statusButton("Watch", R.color.guard_warning, status == VaultStatus.Watch) {
            FraudVaultStore.markWatch(
                applicationContext,
                address,
                displayName,
                "Added to the watch list from the fraud vault."
            )
            renderVault()
        })
        actions.addView(statusButton("Block", R.color.guard_danger, status == VaultStatus.Blocked) {
            confirmBlock(address, displayName)
        })
        row.addView(actions)

        if (record != null) {
            row.addView(MaterialButton(this).apply {
                text = "Remove from vault"
                textSize = 12f
                setTextColor(color(R.color.guard_text_muted))
                backgroundTintList = ColorStateList.valueOf(color(R.color.guard_surface))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(42)
                ).apply { topMargin = dp(6) }
                setOnClickListener { confirmRemove(address, displayName) }
            })
        }
        return row
    }

    private fun statusBadge(status: VaultStatus?): TextView {
        val colorRes = when (status) {
            VaultStatus.Trusted -> R.color.guard_safe
            VaultStatus.Watch -> R.color.guard_warning
            VaultStatus.Blocked -> R.color.guard_danger
            null -> R.color.guard_text_muted
        }
        val background = when (status) {
            VaultStatus.Trusted -> R.drawable.bg_pill_safe
            VaultStatus.Watch -> R.drawable.bg_pill_warning
            VaultStatus.Blocked -> R.drawable.bg_pill_danger
            null -> R.drawable.bg_pill_neutral
        }
        return TextView(this).apply {
            text = status?.displayName ?: "Not listed"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(colorRes))
            setBackgroundResource(background)
        }
    }

    private fun statusButton(
        label: String,
        colorRes: Int,
        selected: Boolean,
        action: () -> Unit
    ): MaterialButton {
        return MaterialButton(this).apply {
            text = label
            textSize = 12f
            minWidth = 0
            insetTop = 0
            insetBottom = 0
            setTextColor(if (selected) color(R.color.white) else color(colorRes))
            backgroundTintList = ColorStateList.valueOf(
                if (selected) color(colorRes) else color(R.color.guard_surface_soft)
            )
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { action() }
        }
    }

    private fun confirmBlock(address: String, displayName: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Block " + displayName + "?")
            .setMessage("Incoming calls from this number will be rejected while MoMoGuard has the call-screening or default-phone role. Messages will remain visible with a high-risk warning.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Block") { _, _ ->
                FraudVaultStore.block(
                    applicationContext,
                    address,
                    displayName,
                    "Blocked by the user from the fraud vault."
                )
                renderVault()
            }
            .show()
    }

    private fun confirmRemove(address: String, displayName: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove " + displayName + "?")
            .setMessage("The saved decision and local evidence for this sender will be deleted.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                FraudVaultStore.remove(applicationContext, address)
                renderVault()
            }
            .show()
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val extraAddress = "address"
    }
}
