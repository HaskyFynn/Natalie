package com.example.momoguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.telecom.Call
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import kotlin.math.abs

/**
 * Context-aware floating overlay service that hovers over the default Phone and SMS apps.
 *
 * Strictly event-driven (never always-on while the phone is idle):
 *  - Incoming / active call: attaches a draggable right-edge handle (plus a top tonal alert card
 *    for unknown or high-risk callers) and tears down completely when all calls end.
 *  - Incoming call during an active call (call waiting): preserves the active call's state,
 *    tracks the waiting call separately, floats a "Call waiting · Scam Detection" top banner,
 *    elevates the handle to the highest active risk, and unlocks a 2-call switcher in the sidebar.
 *  - Risky incoming SMS: shows only a top tonal alert card; dismissing it stops the service
 *    immediately when no call is active.
 */
class GuardOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var themedContext: Context

    private var handleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var handlePill: View? = null
    private var handleIcon: ImageView? = null

    private var bannerView: View? = null
    private var bannerParams: WindowManager.LayoutParams? = null
    private var bannerIsCallWaiting: Boolean = false

    private var sidebarHostView: View? = null
    private var sidebarController: InCallGuardSidebar? = null

    private var primaryCallSnapshot: CallUiSnapshot = defaultCallSnapshot()
    private var secondaryCallSnapshot: CallUiSnapshot? = null
    private var currentBannerSourceAddress: String = ""
    private var callSessionActive: Boolean = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        themedContext = ContextThemeWrapper(applicationContext, R.style.Theme_Momoguard)
        startForegroundSafely()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP, ACTION_END_CALL -> {
                clearCallState()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_WAITING_CALL_RESOLVED -> {
                // Waiting call stopped ringing (declined, missed, or switched) while a call is still active:
                // dismiss the waiting-call banner so it doesn't linger, but keep the 2-call switcher available
                // in the sidebar until IDLE in case the user accepted the waiting call.
                hasWaitingCall = false
                if (bannerIsCallWaiting) {
                    removeBanner()
                }
                if (!callSessionActive) {
                    stopIfNothingActive()
                }
            }

            ACTION_SHOW_CALL_ALERT -> {
                val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty().ifBlank { "Unknown number" }
                val displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty().ifBlank { number }
                val known = intent.getBooleanExtra(EXTRA_KNOWN, false)
                val score = intent.getIntExtra(EXTRA_SCORE, if (known) 10 else 55)
                val label = parseLabel(intent.getStringExtra(EXTRA_LABEL), if (known) RiskLabel.Safe else RiskLabel.Watch)
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank {
                    when (label) {
                        RiskLabel.Danger -> "Likely scam"
                        RiskLabel.Watch -> "Unknown caller"
                        RiskLabel.Safe -> "Saved contact"
                    }
                }
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty().ifBlank {
                    "Tap Open Guard to check who they claim to be or run the scam checklist."
                }
                val showBannerCard = intent.getBooleanExtra(EXTRA_SHOW_BANNER, !known)
                val openSidebar = intent.getBooleanExtra(EXTRA_OPEN_SIDEBAR, false)
                val forceCallWaiting = intent.getBooleanExtra(EXTRA_IS_CALL_WAITING, false)

                val incomingIsDifferentNumber = primaryCallSnapshot.number.isNotBlank() &&
                    PhoneDirectory.normalizeAddress(primaryCallSnapshot.number) != PhoneDirectory.normalizeAddress(number)
                val isCallWaiting = forceCallWaiting || (callSessionActive && incomingIsDifferentNumber)

                val incomingSnapshot = CallUiSnapshot(
                    displayName = displayName,
                    number = number,
                    stateLabel = if (isCallWaiting) "Waiting call" else "On call",
                    state = if (isCallWaiting) Call.STATE_RINGING else Call.STATE_ACTIVE,
                    knownContact = known,
                    repeatedUnknownCaller = false,
                    warningTitle = title,
                    warningDetail = detail,
                    warningLabel = label,
                    riskScore = score,
                    recentContext = detail,
                    canAnswer = isCallWaiting,
                    canDecline = isCallWaiting,
                    canEnd = !isCallWaiting,
                    canToggleAudio = false,
                    muted = false,
                    audioRoutes = emptyList()
                )

                callSessionActive = true
                isCallActive = true
                currentBannerSourceAddress = number

                if (isCallWaiting) {
                    // Preserve the active call and store the second incoming caller separately.
                    secondaryCallSnapshot = incomingSnapshot
                    hasWaitingCall = true
                } else {
                    primaryCallSnapshot = incomingSnapshot
                    secondaryCallSnapshot = null
                    hasWaitingCall = false
                }

                ensureHandleAttached()
                val effectiveHandleRisk = CallWaitingPolicy.highestRisk(
                    primaryCallSnapshot.warningLabel,
                    secondaryCallSnapshot?.warningLabel
                )
                updateHandleTone(effectiveHandleRisk)
                sidebarController?.updateCalls(
                    primary = primaryCallSnapshot,
                    secondary = secondaryCallSnapshot,
                    focusSecondary = isCallWaiting
                )

                if (showBannerCard || (isCallWaiting && label != RiskLabel.Safe)) {
                    showBanner(
                        label = label,
                        score = score,
                        sourceText = number,
                        title = title,
                        body = detail,
                        isCallWaiting = isCallWaiting
                    )
                }
                if (label == RiskLabel.Danger) vibrateDanger()
                if (openSidebar) openFloatingSidebar(focusSecondary = isCallWaiting)
            }

            ACTION_SHOW_CALL_HANDLE -> {
                if (!callSessionActive) {
                    callSessionActive = true
                    isCallActive = true
                    primaryCallSnapshot = defaultCallSnapshot()
                    secondaryCallSnapshot = null
                    hasWaitingCall = false
                    ensureHandleAttached()
                    updateHandleTone(RiskLabel.Watch)
                }
            }

            ACTION_SHOW_SMS_ALERT -> {
                // Risky SMS: show ONLY the top floating scam card (do not leave an idle edge handle behind).
                val sender = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty().ifBlank { "Unknown sender" }
                val address = intent.getStringExtra(EXTRA_NUMBER).orEmpty().ifBlank { sender }
                val score = intent.getIntExtra(EXTRA_SCORE, 78)
                val label = parseLabel(intent.getStringExtra(EXTRA_LABEL), RiskLabel.Watch)
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank {
                    if (label == RiskLabel.Danger) "Likely scam SMS" else "Check this SMS"
                }
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty().ifBlank {
                    "Suspicious mobile money request detected on this phone."
                }

                currentBannerSourceAddress = address
                val smsSnapshot = CallUiSnapshot(
                    displayName = sender,
                    number = address,
                    stateLabel = "SMS alert",
                    state = Call.STATE_DISCONNECTED,
                    knownContact = PhoneDirectory.trustedContact(applicationContext, address),
                    repeatedUnknownCaller = false,
                    warningTitle = title,
                    warningDetail = detail,
                    warningLabel = label,
                    riskScore = score,
                    recentContext = detail,
                    canAnswer = false,
                    canDecline = false,
                    canEnd = false,
                    canToggleAudio = false,
                    muted = false,
                    audioRoutes = emptyList()
                )
                if (callSessionActive) {
                    // During an active call, keep the call intact and surface the SMS as the 2nd inspectable item.
                    secondaryCallSnapshot = smsSnapshot
                    updateHandleTone(CallWaitingPolicy.highestRisk(primaryCallSnapshot.warningLabel, label))
                } else {
                    primaryCallSnapshot = smsSnapshot
                    secondaryCallSnapshot = null
                }
                showBanner(
                    label = label,
                    score = score,
                    sourceText = sender,
                    title = title,
                    body = detail,
                    isCallWaiting = false
                )
                if (label == RiskLabel.Danger) vibrateDanger()
            }

            else -> {
                stopIfNothingActive()
                return START_NOT_STICKY
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        clearCallState()
        removeBanner()
        removeSidebarHost()
        removeHandle()
        super.onDestroy()
    }

    private fun clearCallState() {
        callSessionActive = false
        isCallActive = false
        hasWaitingCall = false
        secondaryCallSnapshot = null
    }

    private fun startForegroundSafely() {
        ensureNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureHandleAttached() {
        if (handleView != null) return

        val view = LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_handle, null)
        handlePill = view.findViewById(R.id.overlayHandlePill)
        handleIcon = view.findViewById(R.id.ivOverlayHandleIcon)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 0
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }

        var initialY = 0
        var initialTouchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dy) > dp(6)) moved = true
                    val maxY = (resources.displayMetrics.heightPixels - dp(120)).coerceAtLeast(dp(60))
                    params.y = (initialY + dy).coerceIn(dp(60), maxY)
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        openFloatingSidebar(focusSecondary = hasWaitingCall && secondaryCallSnapshot != null)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(view, params)
            handleView = view
            handleParams = params
        }
    }

    private fun showBanner(
        label: RiskLabel,
        score: Int,
        sourceText: String,
        title: String,
        body: String,
        isCallWaiting: Boolean
    ) {
        removeBanner()
        bannerIsCallWaiting = isCallWaiting

        val view = LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_banner, null)
        val card = view.findViewById<LinearLayout>(R.id.overlayBannerCard)
        val badgeCircle = view.findViewById<View>(R.id.overlayBadgeCircle)
        val iconView = view.findViewById<ImageView>(R.id.ivOverlayBannerIcon)
        val tvLabel = view.findViewById<TextView>(R.id.tvOverlayBannerLabel)
        val tvSource = view.findViewById<TextView>(R.id.tvOverlayBannerSource)
        val tvTitle = view.findViewById<TextView>(R.id.tvOverlayBannerTitle)
        val tvBody = view.findViewById<TextView>(R.id.tvOverlayBannerBody)
        val btnDismiss = view.findViewById<MaterialButton>(R.id.btnOverlayBannerDismiss)
        val btnOpen = view.findViewById<MaterialButton>(R.id.btnOverlayBannerOpen)

        val accentRes = when (label) {
            RiskLabel.Danger -> R.color.guard_danger
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Safe -> R.color.guard_safe
        }
        val bgRes = when (label) {
            RiskLabel.Danger -> R.drawable.bg_verdict_danger
            RiskLabel.Watch -> R.drawable.bg_verdict_warning
            RiskLabel.Safe -> R.drawable.bg_verdict_safe
        }
        val iconRes = when (label) {
            RiskLabel.Danger -> R.drawable.ic_danger
            RiskLabel.Watch -> R.drawable.ic_warning
            RiskLabel.Safe -> R.drawable.ic_shield_check
        }
        val accent = ContextCompat.getColor(themedContext, accentRes)

        card.setBackgroundResource(bgRes)
        ViewCompat.setBackgroundTintList(badgeCircle, ColorStateList.valueOf(accent))
        iconView.setImageResource(iconRes)

        val baseLabel = getString(
            if (isCallWaiting) R.string.overlay_banner_waiting_label else R.string.overlay_banner_label
        )
        tvLabel.text = if (score > 0 && label != RiskLabel.Safe) "$baseLabel · $score%" else baseLabel
        tvSource.text = sourceText
        tvTitle.text = title
        tvBody.text = body

        btnDismiss.setTextColor(accent)
        btnOpen.backgroundTintList = ColorStateList.valueOf(accent)

        btnDismiss.setOnClickListener {
            removeBanner()
            stopIfNothingActive()
        }
        btnOpen.setOnClickListener {
            val openOnWaiting = isCallWaiting && secondaryCallSnapshot != null
            removeBanner()
            openFloatingSidebar(focusSecondary = openOnWaiting)
        }

        // Swipe up on the banner to dismiss it quickly.
        var downY = 0f
        card.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    false
                }
                MotionEvent.ACTION_UP -> {
                    if (downY - event.rawY > dp(36)) {
                        removeBanner()
                        stopIfNothingActive()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(12)
        }

        runCatching {
            windowManager.addView(view, params)
            bannerView = view
            bannerParams = params
        }
    }

    private fun openFloatingSidebar(focusSecondary: Boolean = false) {
        removeBanner()
        if (sidebarHostView != null) {
            sidebarController?.updateCalls(
                primary = primaryCallSnapshot,
                secondary = secondaryCallSnapshot,
                focusSecondary = focusSecondary
            )
            sidebarController?.open()
            return
        }

        val wrapper = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    sidebarController?.close()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_sidebar_host, wrapper, true)

        val controller = InCallGuardSidebar(
            context = themedContext,
            root = wrapper,
            onHangUp = {
                if (DialerCallManager.hasActiveCall()) {
                    DialerCallManager.end()
                } else {
                    Toast.makeText(applicationContext, R.string.overlay_hangup_hint, Toast.LENGTH_LONG).show()
                }
            },
            onCheckSms = { number ->
                openSmsFromOverlay(number)
            },
            onClosed = {
                removeSidebarHost()
                if (callSessionActive) {
                    handleView?.visibility = View.VISIBLE
                } else {
                    stopSelf()
                }
            },
            onEffectiveRiskChanged = { label, _ ->
                if (callSessionActive) {
                    val combined = CallWaitingPolicy.highestRisk(
                        label,
                        secondaryCallSnapshot?.warningLabel
                    )
                    updateHandleTone(combined)
                }
            }
        )
        controller.updateCalls(
            primary = primaryCallSnapshot,
            secondary = secondaryCallSnapshot,
            focusSecondary = focusSecondary
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        runCatching {
            windowManager.addView(wrapper, params)
            sidebarHostView = wrapper
            sidebarController = controller
            handleView?.visibility = View.GONE
            wrapper.post { controller.open() }
        }
    }

    private fun stopIfNothingActive() {
        if (!callSessionActive && bannerView == null && sidebarHostView == null) {
            stopSelf()
        }
    }

    private fun openSmsFromOverlay(number: String) {
        val addr = number.ifBlank { currentBannerSourceAddress }
        val hasStored = addr.isNotBlank() && GuardStore.loadConversation(applicationContext, addr).isNotEmpty()
        val intent = if (hasStored) {
            Intent(applicationContext, MessageThreadActivity::class.java).apply {
                putExtra("address", addr)
            }
        } else {
            Intent(applicationContext, GuardToolsActivity::class.java)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
    }

    private fun updateHandleTone(label: RiskLabel) {
        val bgRes = if (label == RiskLabel.Danger) R.color.guard_danger else R.color.guard_primary
        val bgColor = ContextCompat.getColor(themedContext, bgRes)
        handlePill?.let { ViewCompat.setBackgroundTintList(it, ColorStateList.valueOf(bgColor)) }
        handleIcon?.setColorFilter(ContextCompat.getColor(themedContext, R.color.guard_on_primary))
    }

    private fun removeBanner() {
        bannerView?.let { runCatching { windowManager.removeView(it) } }
        bannerView = null
        bannerParams = null
        bannerIsCallWaiting = false
    }

    private fun removeSidebarHost() {
        sidebarHostView?.let { runCatching { windowManager.removeView(it) } }
        sidebarHostView = null
        sidebarController = null
    }

    private fun removeHandle() {
        handleView?.let { runCatching { windowManager.removeView(it) } }
        handleView = null
        handleParams = null
        handlePill = null
        handleIcon = null
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun vibrateDanger() {
        val vibrator = ContextCompat.getSystemService(this, Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        val pattern = longArrayOf(0, 200, 110, 200)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.overlay_notif_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.overlay_notif_body)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, GuardOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_check)
            .setColor(ContextCompat.getColor(this, R.color.guard_primary))
            .setContentTitle(getString(R.string.overlay_notif_title))
            .setContentText(getString(R.string.overlay_notif_body))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.overlay_stop_action), stopIntent)
            .build()
    }

    private fun parseLabel(raw: String?, fallback: RiskLabel): RiskLabel {
        return runCatching { RiskLabel.valueOf(raw.orEmpty()) }.getOrDefault(fallback)
    }

    private fun defaultCallSnapshot(): CallUiSnapshot = CallUiSnapshot(
        displayName = "Active call",
        number = "",
        stateLabel = "On call",
        state = Call.STATE_ACTIVE,
        knownContact = false,
        repeatedUnknownCaller = false,
        warningTitle = "In-call Guard active",
        warningDetail = "Use Who? or Checks anytime if the caller asks for a PIN, code, or reversal.",
        warningLabel = RiskLabel.Watch,
        riskScore = 0,
        recentContext = "Guard appears only while you are on a call.",
        canAnswer = false,
        canDecline = false,
        canEnd = true,
        canToggleAudio = false,
        muted = false,
        audioRoutes = emptyList()
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CHANNEL_ID = "guard_floating_overlay"
        private const val NOTIFICATION_ID = 4201

        @Volatile
        var isCallActive: Boolean = false
            private set

        @Volatile
        var hasWaitingCall: Boolean = false
            private set

        const val ACTION_SHOW_CALL_ALERT = "com.example.momoguard.overlay.CALL_ALERT"
        const val ACTION_SHOW_CALL_HANDLE = "com.example.momoguard.overlay.CALL_HANDLE"
        const val ACTION_WAITING_CALL_RESOLVED = "com.example.momoguard.overlay.WAITING_RESOLVED"
        const val ACTION_SHOW_SMS_ALERT = "com.example.momoguard.overlay.SMS_ALERT"
        const val ACTION_END_CALL = "com.example.momoguard.overlay.END_CALL"
        const val ACTION_STOP = "com.example.momoguard.overlay.STOP"

        const val EXTRA_NUMBER = "extra_number"
        const val EXTRA_DISPLAY_NAME = "extra_display_name"
        const val EXTRA_KNOWN = "extra_known"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_SCORE = "extra_score"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
        const val EXTRA_SHOW_BANNER = "extra_show_banner"
        const val EXTRA_OPEN_SIDEBAR = "extra_open_sidebar"
        const val EXTRA_IS_CALL_WAITING = "extra_is_call_waiting"

        fun canDrawOverlays(context: Context): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        }

        fun overlayPermissionIntent(context: Context): Intent {
            return Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun showCallAlert(
            context: Context,
            number: String,
            displayName: String,
            knownContact: Boolean,
            label: RiskLabel,
            score: Int,
            title: String,
            detail: String,
            showBanner: Boolean = !knownContact,
            openSidebar: Boolean = false,
            isCallWaiting: Boolean = false
        ) {
            if (!canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_CALL_ALERT
                putExtra(EXTRA_NUMBER, number)
                putExtra(EXTRA_DISPLAY_NAME, displayName)
                putExtra(EXTRA_KNOWN, knownContact)
                putExtra(EXTRA_LABEL, label.name)
                putExtra(EXTRA_SCORE, score)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_SHOW_BANNER, showBanner)
                putExtra(EXTRA_OPEN_SIDEBAR, openSidebar)
                putExtra(EXTRA_IS_CALL_WAITING, isCallWaiting)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun showCallHandleIfIdle(context: Context) {
            if (isCallActive || !canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_CALL_HANDLE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun onWaitingCallResolved(context: Context) {
            if (!isCallActive || !hasWaitingCall) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_WAITING_CALL_RESOLVED
            }
            runCatching { context.startService(intent) }
        }

        fun showSmsAlert(
            context: Context,
            sender: String,
            address: String,
            label: RiskLabel,
            score: Int,
            title: String,
            detail: String
        ) {
            if (!canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_SMS_ALERT
                putExtra(EXTRA_DISPLAY_NAME, sender)
                putExtra(EXTRA_NUMBER, address)
                putExtra(EXTRA_LABEL, label.name)
                putExtra(EXTRA_SCORE, score)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun endCallOverlay(context: Context) {
            if (!isCallActive) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_END_CALL
            }
            runCatching { context.stopService(intent) }
        }
    }
}
