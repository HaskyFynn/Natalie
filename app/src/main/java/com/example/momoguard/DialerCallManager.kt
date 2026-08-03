package com.example.momoguard

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.VideoProfile
import androidx.core.content.ContextCompat

data class AudioRouteOption(
    val key: String,
    val label: String,
    val selected: Boolean
)

data class CallUiSnapshot(
    val displayName: String,
    val number: String,
    val stateLabel: String,
    val state: Int,
    val knownContact: Boolean,
    val repeatedUnknownCaller: Boolean,
    val warningTitle: String,
    val warningDetail: String,
    val warningLabel: RiskLabel,
    val recentContext: String,
    val canAnswer: Boolean,
    val canDecline: Boolean,
    val canEnd: Boolean,
    val canToggleAudio: Boolean,
    val muted: Boolean,
    val audioRoutes: List<AudioRouteOption>
)

object DialerCallManager {

    interface Listener {
        fun onCallChanged(snapshot: CallUiSnapshot?)
    }

    private var appContext: Context? = null
    private var inCallService: InCallService? = null
    private var currentCall: Call? = null
    private var callAudioState: CallAudioState? = null
    private var currentEndpoint: CallEndpoint? = null
    private var availableEndpoints: List<CallEndpoint> = emptyList()
    private val listeners = linkedSetOf<Listener>()

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            notifyListeners()
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            notifyListeners()
        }

        override fun onCallDestroyed(call: Call) {
            onCallRemoved(call)
        }
    }

    fun attachService(service: InCallService) {
        inCallService = service
        appContext = service.applicationContext
        notifyListeners()
    }

    fun detachService(service: InCallService) {
        if (inCallService === service) {
            inCallService = null
            callAudioState = null
            currentEndpoint = null
            availableEndpoints = emptyList()
        }
    }

    fun onCallAdded(call: Call) {
        if (currentCall !== call) {
            currentCall?.unregisterCallback(callCallback)
            currentCall = call
            currentCall?.registerCallback(callCallback)
        }

        val context = appContext
        val number = canonicalNumber(call)
        if (context != null && number.isNotBlank()) {
            val callType = when (call.details.callDirection) {
                Call.Details.DIRECTION_OUTGOING -> RecentCallType.Outgoing
                else -> RecentCallType.Incoming
            }
            val vault = FraudVaultStore.reputation(context, number)
            val knownContact = when (vault?.status) {
                VaultStatus.Trusted -> true
                VaultStatus.Watch, VaultStatus.Blocked -> false
                null -> PhoneDirectory.trustedContact(context, number)
            }
            GuardStore.saveCallIfFresh(
                context,
                GuardCall(
                    id = System.currentTimeMillis(),
                    timestamp = System.currentTimeMillis(),
                    number = number,
                    knownContact = knownContact,
                    type = callType
                )
            )
            if (callType == RecentCallType.Incoming && vault?.status == VaultStatus.Blocked) {
                call.reject(false, null)
                return
            }
        }

        showCallUi()
        notifyListeners()
    }

    fun onCallRemoved(call: Call) {
        if (currentCall === call) {
            currentCall?.unregisterCallback(callCallback)
            currentCall = null
            callAudioState = null
            currentEndpoint = null
            availableEndpoints = emptyList()
            notifyListeners()
        }
    }

    fun updateAudioState(state: CallAudioState?) {
        callAudioState = state
        notifyListeners()
    }

    fun updateCurrentEndpoint(endpoint: CallEndpoint?) {
        currentEndpoint = endpoint
        notifyListeners()
    }

    fun updateAvailableEndpoints(endpoints: List<CallEndpoint>) {
        availableEndpoints = endpoints
        notifyListeners()
    }

    fun showCallUi() {
        val context = appContext ?: return
        context.startActivity(Intent(context, CallSessionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
    }

    fun registerListener(listener: Listener) {
        listeners += listener
        listener.onCallChanged(snapshot())
    }

    fun unregisterListener(listener: Listener) {
        listeners -= listener
    }

    fun answer() {
        currentCall?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun decline() {
        currentCall?.reject(false, null)
    }

    fun end() {
        currentCall?.disconnect()
    }

    fun toggleMute() {
        val service = inCallService ?: return
        val muted = callAudioState?.isMuted ?: false
        service.setMuted(!muted)
        notifyListeners()
    }

    fun selectAudioRoute(routeKey: String) {
        val service = inCallService ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && availableEndpoints.isNotEmpty()) {
            val endpoint = availableEndpoints.firstOrNull { endpointKey(it) == routeKey } ?: return
            service.requestCallEndpointChange(
                endpoint,
                ContextCompat.getMainExecutor(service),
                object : OutcomeReceiver<Void, CallEndpointException> {
                    override fun onResult(result: Void?) {
                        updateCurrentEndpoint(endpoint)
                    }

                    override fun onError(error: CallEndpointException) {
                        notifyListeners()
                    }
                }
            )
            return
        }

        val routeMask = legacyRouteMask(routeKey) ?: return
        @Suppress("DEPRECATION")
        service.setAudioRoute(routeMask)
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = snapshot()
        listeners.toList().forEach { it.onCallChanged(snapshot) }
    }

    private fun snapshot(): CallUiSnapshot? {
        val call = currentCall ?: return null
        val context = appContext
        val number = canonicalNumber(call)
        val contact = context?.let { PhoneDirectory.findContact(it, number) } ?: PhoneDirectory.findContact(number)
        val vault = context?.let { FraudVaultStore.reputation(it, number) }
        val knownContact = when (vault?.status) {
            VaultStatus.Trusted -> true
            VaultStatus.Watch, VaultStatus.Blocked -> false
            null -> context?.let { PhoneDirectory.trustedContact(it, number) } ?: PhoneDirectory.trustedContact(number)
        }
        val signal = context?.let { CallHistoryRepository.loadSignal(it, number) } ?: CallSignal(0, 0)
        val messagePattern = context?.let {
            GuardPatternDetector.patternForIncomingCall(
                it,
                number,
                System.currentTimeMillis()
            )
        }
        val repeatedUnknownCaller = !knownContact && signal.totalCalls > 1

        val warningLabel = when {
            messagePattern != null -> messagePattern.severity
            knownContact -> RiskLabel.Safe
            signal.missedCalls >= 2 -> RiskLabel.Danger
            repeatedUnknownCaller -> RiskLabel.Watch
            else -> RiskLabel.Watch
        }
        val warningTitle = when {
            messagePattern != null -> messagePattern.title
            knownContact -> "Saved contact"
            signal.missedCalls >= 2 -> "Repeated missed-call pattern"
            repeatedUnknownCaller -> "Repeated unknown caller"
            else -> "Unsaved number"
        }
        val warningDetail = when {
            messagePattern != null -> messagePattern.detail
            knownContact -> "This caller is saved in your contacts. Stay cautious only if the conversation suddenly turns into a money, OTP, or account-recovery request."
            signal.missedCalls >= 2 -> "This number has generated repeated missed or rejected calls recently. Treat callback pressure and reversal stories as high-risk until verified elsewhere."
            repeatedUnknownCaller -> "This number has already tried to reach you recently. Let the caller prove context before you trust urgent instructions."
            else -> "MoMoGuard does not recognize this caller. Be careful with reversal claims, OTP requests, and transfer pressure."
        }

        @Suppress("DEPRECATION")
        val state = call.state
        val stateLabel = when (state) {
            Call.STATE_RINGING -> "Incoming call"
            Call.STATE_DIALING -> "Dialing"
            Call.STATE_CONNECTING -> "Connecting"
            Call.STATE_ACTIVE -> "On call"
            Call.STATE_HOLDING -> "On hold"
            Call.STATE_DISCONNECTED -> "Call ended"
            Call.STATE_DISCONNECTING -> "Ending call"
            else -> "Call"
        }

        return CallUiSnapshot(
            displayName = contact?.name ?: number.ifBlank { "Unknown caller" },
            number = number.ifBlank { "Private number" },
            stateLabel = stateLabel,
            state = state,
            knownContact = knownContact,
            repeatedUnknownCaller = repeatedUnknownCaller,
            warningTitle = warningTitle,
            warningDetail = warningDetail,
            warningLabel = warningLabel,
            recentContext = recentContext(signal, messagePattern),
            canAnswer = state == Call.STATE_RINGING,
            canDecline = state == Call.STATE_RINGING,
            canEnd = state != Call.STATE_DISCONNECTED,
            canToggleAudio = state == Call.STATE_ACTIVE || state == Call.STATE_DIALING || state == Call.STATE_CONNECTING,
            muted = callAudioState?.isMuted == true,
            audioRoutes = buildAudioRoutes()
        )
    }

    private fun recentContext(signal: CallSignal, messagePattern: CrossChannelPattern?): String {
        if (messagePattern != null) {
            return "Guard matched this call with a recent ${messagePattern.spamScore}% scam-risk message from the same number."
        }
        if (signal.totalCalls <= 0) return "No recent call history for this number yet."
        if (signal.missedCalls <= 0) return "${signal.totalCalls} recent calls from this number."
        return "${signal.totalCalls} recent calls, ${signal.missedCalls} missed or rejected."
    }

    private fun buildAudioRoutes(): List<AudioRouteOption> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && availableEndpoints.isNotEmpty()) {
            val selectedKey = currentEndpoint?.let { endpointKey(it) }
            return availableEndpoints
                .distinctBy { endpointKey(it) }
                .map { endpoint ->
                    AudioRouteOption(
                        key = endpointKey(endpoint),
                        label = endpointLabel(endpoint),
                        selected = endpointKey(endpoint) == selectedKey
                    )
                }
        }

        val routeMask = callAudioState?.supportedRouteMask ?: return emptyList()
        val activeRoute = callAudioState?.route ?: 0
        val routes = mutableListOf<AudioRouteOption>()
        if (routeMask and CallAudioState.ROUTE_WIRED_HEADSET != 0) {
            routes += AudioRouteOption("wired", "Wired", activeRoute and CallAudioState.ROUTE_WIRED_HEADSET != 0)
        }
        if (routeMask and CallAudioState.ROUTE_BLUETOOTH != 0) {
            routes += AudioRouteOption("bluetooth", "Bluetooth", activeRoute and CallAudioState.ROUTE_BLUETOOTH != 0)
        }
        if (routeMask and CallAudioState.ROUTE_SPEAKER != 0) {
            routes += AudioRouteOption("speaker", "Speaker", activeRoute and CallAudioState.ROUTE_SPEAKER != 0)
        }
        if (routeMask and CallAudioState.ROUTE_EARPIECE != 0 || routes.isEmpty()) {
            routes += AudioRouteOption("earpiece", "Phone", activeRoute and CallAudioState.ROUTE_EARPIECE != 0 || activeRoute == 0)
        }
        return routes
    }

    private fun endpointKey(endpoint: CallEndpoint): String {
        return when (endpoint.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> "earpiece"
            CallEndpoint.TYPE_BLUETOOTH -> "bluetooth"
            CallEndpoint.TYPE_WIRED_HEADSET -> "wired"
            CallEndpoint.TYPE_SPEAKER -> "speaker"
            CallEndpoint.TYPE_STREAMING -> "streaming"
            else -> "other-${endpoint.endpointName}"
        }
    }

    private fun endpointLabel(endpoint: CallEndpoint): String {
        return when (endpoint.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> "Phone"
            CallEndpoint.TYPE_BLUETOOTH -> endpoint.endpointName.toString().ifBlank { "Bluetooth" }
            CallEndpoint.TYPE_WIRED_HEADSET -> "Wired"
            CallEndpoint.TYPE_SPEAKER -> "Speaker"
            CallEndpoint.TYPE_STREAMING -> "Cast"
            else -> endpoint.endpointName.toString().ifBlank { "Audio" }
        }
    }

    private fun legacyRouteMask(routeKey: String): Int? {
        return when (routeKey) {
            "earpiece" -> CallAudioState.ROUTE_WIRED_OR_EARPIECE
            "bluetooth" -> CallAudioState.ROUTE_BLUETOOTH
            "wired" -> CallAudioState.ROUTE_WIRED_HEADSET
            "speaker" -> CallAudioState.ROUTE_SPEAKER
            else -> null
        }
    }

    private fun canonicalNumber(call: Call): String {
        val raw = call.details.handle?.schemeSpecificPart.orEmpty()
        val context = appContext
        return context?.let { PhoneDirectory.findContact(it, raw)?.address } ?: PhoneDirectory.findContact(raw)?.address ?: raw
    }
}
