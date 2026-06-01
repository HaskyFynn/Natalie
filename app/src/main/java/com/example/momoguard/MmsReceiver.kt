package com.example.momoguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // MMS parsing is not implemented yet. This receiver exists so Android can route
        // default-SMS-role traffic to the app while SMS flows are being validated first.
    }
}
