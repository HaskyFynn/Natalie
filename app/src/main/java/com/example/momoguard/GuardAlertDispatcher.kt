package com.example.momoguard

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object GuardAlertDispatcher {
    private const val messageChannelId = "guard_message_alerts"
    private const val callChannelId = "guard_call_alerts"

    fun dispatchIncomingMessageAlert(
        context: Context,
        message: GuardMessage,
        analysis: FraudAnalysis,
        pattern: CrossChannelPattern?
    ) {
        if (analysis.label == RiskLabel.Safe) return

        ensureChannels(context)
        val popupIntent = messagePopupIntent(context, message, analysis, pattern)
        val threadIntent = PendingIntent.getActivity(
            context,
            message.id.toInt(),
            Intent(context, MessageThreadActivity::class.java).apply {
                putExtra("address", message.address)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = when {
            pattern != null -> "${pattern.title} - ${analysis.score}% spam risk"
            analysis.label == RiskLabel.Danger -> "Likely scam message - ${analysis.score}% spam risk"
            else -> "Check this message - ${analysis.score}% spam risk"
        }
        val detail = pattern?.detail ?: analysis.tags.joinToString(separator = " - ")
        val popupPendingIntent = PendingIntent.getActivity(
            context,
            (message.id + 1).toInt(),
            popupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, messageChannelId)
            .setSmallIcon(R.drawable.ic_warning)
            .setColor(
                ContextCompat.getColor(
                    context,
                    if (analysis.label == RiskLabel.Danger) R.color.guard_danger else R.color.guard_warning
                )
            )
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$detail\n\n${message.body}"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(threadIntent)
            .addAction(0, "Open thread", threadIntent)
            .addAction(0, "View alert", popupPendingIntent)

        if (analysis.label == RiskLabel.Danger || pattern?.severity == RiskLabel.Danger) {
            builder.setFullScreenIntent(popupPendingIntent, true)
        }

        if (canNotify(context)) {
            NotificationManagerCompat.from(context).notify(message.id.toInt(), builder.build())
        }

        if (GuardOverlayService.canDrawOverlays(context)) {
            GuardOverlayService.showSmsAlert(
                context = context,
                sender = message.sender,
                address = message.address,
                label = pattern?.severity ?: analysis.label,
                score = analysis.score,
                title = pattern?.title ?: if (analysis.label == RiskLabel.Danger) "Likely scam SMS" else "Check this SMS",
                detail = detail
            )
        } else if (analysis.label == RiskLabel.Danger || pattern != null) {
            runCatching { context.startActivity(popupIntent) }
        }
    }

    fun dispatchCallPatternAlert(
        context: Context,
        number: String,
        pattern: CrossChannelPattern
    ) {
        ensureChannels(context)
        val popupIntent = Intent(context, CallPopupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("phone_number", number)
            putExtra("mode", "real")
            putExtra("attempt_count", 1)
            putExtra("pattern_title", pattern.title)
            putExtra("pattern_detail", pattern.detail)
            putExtra("pattern_score", pattern.spamScore)
            putExtra("pattern_label", pattern.severity.name)
        }
        val popupPendingIntent = PendingIntent.getActivity(
            context,
            number.hashCode(),
            popupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, callChannelId)
            .setSmallIcon(R.drawable.ic_warning)
            .setColor(ContextCompat.getColor(context, R.color.guard_danger))
            .setContentTitle(pattern.title)
            .setContentText(pattern.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(pattern.detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(popupPendingIntent)
            .setFullScreenIntent(popupPendingIntent, true)

        if (canNotify(context)) {
            NotificationManagerCompat.from(context).notify(number.hashCode(), builder.build())
        }
        if (GuardOverlayService.canDrawOverlays(context)) {
            GuardOverlayService.showCallAlert(
                context = context,
                number = number,
                displayName = PhoneDirectory.displayName(context, number),
                knownContact = PhoneDirectory.trustedContact(context, number),
                label = pattern.severity,
                score = pattern.spamScore,
                title = pattern.title,
                detail = pattern.detail
            )
        } else {
            runCatching { context.startActivity(popupIntent) }
        }
    }

    private fun messagePopupIntent(
        context: Context,
        message: GuardMessage,
        analysis: FraudAnalysis,
        pattern: CrossChannelPattern?
    ): Intent {
        return Intent(context, MessageAlertActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("address", message.address)
            putExtra("sender", message.sender)
            putExtra("body", message.body)
            putExtra("score", analysis.score)
            putExtra("label", analysis.label.name)
            putExtra("detail", pattern?.detail ?: analysis.tags.joinToString(separator = "\n") { "- $it" })
            putExtra("title", pattern?.title ?: "Likely scam message")
        }
    }

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val messageChannel = NotificationChannel(
            messageChannelId,
            "Guard message alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Heads-up alerts for suspicious incoming messages"
        }
        val callChannel = NotificationChannel(
            callChannelId,
            "Guard call alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Urgent alerts when a suspicious message and unknown call form a pattern"
        }
        manager.createNotificationChannel(messageChannel)
        manager.createNotificationChannel(callChannel)
    }

    private fun canNotify(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}
