package com.example.momoguard

import android.app.Service
import android.content.Intent
import android.os.IBinder

class RespondViaMessageService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incomingIntent = intent
        val address = incomingIntent?.data?.schemeSpecificPart.orEmpty()
        if (address.isNotBlank()) {
            startActivity(Intent(this, MessageThreadActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("address", address)
                incomingIntent?.getStringExtra("sms_body")?.let { putExtra("sms_body", it) }
            })
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
