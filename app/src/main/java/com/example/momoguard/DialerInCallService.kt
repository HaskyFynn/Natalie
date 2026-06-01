package com.example.momoguard

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.InCallService

class DialerInCallService : InCallService() {

    override fun onCreate() {
        super.onCreate()
        DialerCallManager.attachService(this)
    }

    override fun onDestroy() {
        DialerCallManager.detachService(this)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        DialerCallManager.onCallAdded(call)
    }

    override fun onCallRemoved(call: Call) {
        DialerCallManager.onCallRemoved(call)
        super.onCallRemoved(call)
    }

    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        DialerCallManager.showCallUi()
    }

    @Deprecated("Compatibility callback for pre-endpoint audio routing")
    @Suppress("DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        DialerCallManager.updateAudioState(audioState)
    }

    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        super.onCallEndpointChanged(callEndpoint)
        DialerCallManager.updateCurrentEndpoint(callEndpoint)
    }

    override fun onAvailableCallEndpointsChanged(availableCallEndpoints: List<CallEndpoint>) {
        super.onAvailableCallEndpointsChanged(availableCallEndpoints)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            DialerCallManager.updateAvailableEndpoints(availableCallEndpoints)
        }
    }
}
