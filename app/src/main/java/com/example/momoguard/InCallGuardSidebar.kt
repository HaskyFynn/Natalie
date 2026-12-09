package com.example.momoguard

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.Call
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton

/**
 * Controller for the tap-activated Guard sidebar (Slide 5 + Proposals 1, 3, 4).
 *
 * Works both inside CallSessionActivity and inside GuardOverlayService (floating over the
 * default Phone or SMS app). Supports:
 *  - Single-call & call-waiting / held-call 2-call switcher with isolated per-caller state.
 *  - Proposal 1 & 3: polymorphic Danger icon per [ScamType] + local scam name (replacing raw %)
 *    derived from SMS/call context, Who? claim taps, and Checks taps, plus 1-tap Twi audio alert.
 *  - Proposal 4: One-Tap Callback (`Hang up and call MTN` -> ends call & dials 100 / dialer fallback).
 */
class InCallGuardSidebar(
    private val context: Context,
    root: View,
    private val onHangUp: () -> Unit,
    private val onCheckSms: (String) -> Unit,
    private val onClosed: (() -> Unit)? = null,
    private val onEffectiveRiskChanged: ((RiskLabel, Int) -> Unit)? = null,
    private val onOneTapCallback: ((CallbackTarget) -> Unit)? = null
) {

    enum class Tab { Verdict, Who, Checks }
    enum class Language { English, Twi }
    enum class Claim { Mtn, Telecel, At, Bank, Relative, Other }

    private data class CallCheckState(
        var selectedClaim: Claim? = null,
        var askPin: Boolean = false,
        var askDial: Boolean = false,
        var askMoney: Boolean = false
    )

    private data class Copy(
        val guardTitle: String,
        val callCurrent: String,
        val callWaiting: String,
        val callHeld: String,
        val tabVerdict: String,
        val tabWho: String,
        val tabChecks: String,
        val hangUp: String,
        val report: String,
        val reportMtn: String,
        val reportTelecel: String,
        val promptClaim: String,
        val promptChecklist: String,
        val checkSms: String,
        val listenTwi: String,
        val listenTwiSpeaking: String,
        val labelDanger: String,
        val labelWatch: String,
        val labelSafe: String,
        val claimBank: String,
        val claimRelative: String,
        val claimOther: String,
        val checkPin: String,
        val checkDial: String,
        val checkMoney: String,
        val redFlagTitle: String,
        val redFlagBody: String,
        val claimOfficialTitle: (String) -> String,
        val claimOfficialBody: (String) -> String,
        val claimBankTitle: String,
        val claimBankBody: String,
        val claimRelativeTitle: String,
        val claimRelativeBody: String,
        val claimOtherTitle: String,
        val claimOtherBody: String
    )

    private val handleTouch: View = root.findViewById(R.id.sidebarHandleTouch)
    private val handlePill: View = root.findViewById(R.id.sidebarHandlePill)
    private val handleChevron: ImageView = root.findViewById(R.id.ivSidebarHandleChevron)
    private val scrim: View = root.findViewById(R.id.sidebarScrim)
    private val sheet: View = root.findViewById(R.id.sidebarSheet)

    private val tvSidebarHeader: TextView = root.findViewById(R.id.tvSidebarHeader)
    private val btnClose: ImageButton = root.findViewById(R.id.btnSidebarClose)
    private val callSwitcher: View = root.findViewById(R.id.sidebarCallSwitcher)
    private val tabCallPrimary: TextView = root.findViewById(R.id.tabCallPrimary)
    private val tabCallSecondary: TextView = root.findViewById(R.id.tabCallSecondary)

    private val tabVerdict: TextView = root.findViewById(R.id.tabSidebarVerdict)
    private val tabWho: TextView = root.findViewById(R.id.tabSidebarWho)
    private val tabChecks: TextView = root.findViewById(R.id.tabSidebarChecks)

    private val panelVerdict: View = root.findViewById(R.id.panelSidebarVerdict)
    private val panelWho: View = root.findViewById(R.id.panelSidebarWho)
    private val panelChecks: View = root.findViewById(R.id.panelSidebarChecks)

    private val verdictCard: LinearLayout = root.findViewById(R.id.sidebarVerdictCard)
    private val ivVerdictIcon: ImageView = root.findViewById(R.id.ivSidebarVerdictIcon)
    private val tvVerdictBadge: TextView = root.findViewById(R.id.tvSidebarVerdictBadge)
    private val tvVerdictHeadline: TextView = root.findViewById(R.id.tvSidebarVerdictHeadline)
    private val tvVerdictReason: TextView = root.findViewById(R.id.tvSidebarVerdictReason)
    private val btnListenTwi: MaterialButton = root.findViewById(R.id.btnSidebarListenTwi)
    private val btnHangUp: MaterialButton = root.findViewById(R.id.btnSidebarHangUp)
    private val tvHangUpSub: TextView = root.findViewById(R.id.tvSidebarHangUpSub)
    private val btnReport: MaterialButton = root.findViewById(R.id.btnSidebarReport)
    private val reportChooserRow: View = root.findViewById(R.id.reportChooserRow)
    private val btnReportMtn: MaterialButton = root.findViewById(R.id.btnReportMtn)
    private val btnReportTelecel: MaterialButton = root.findViewById(R.id.btnReportTelecel)
    private val btnGoToWho: View = root.findViewById(R.id.btnGoToWho)
    private val tvGoToWho: TextView = root.findViewById(R.id.tvGoToWho)

    private val tvWhoTitle: TextView = root.findViewById(R.id.tvWhoTitle)
    private val claimViews: Map<Claim, TextView> = mapOf(
        Claim.Mtn to root.findViewById(R.id.chipClaimMtn),
        Claim.Telecel to root.findViewById(R.id.chipClaimTelecel),
        Claim.At to root.findViewById(R.id.chipClaimAt),
        Claim.Bank to root.findViewById(R.id.chipClaimBank),
        Claim.Relative to root.findViewById(R.id.chipClaimRelative),
        Claim.Other to root.findViewById(R.id.chipClaimOther)
    )
    private val claimResultCard: LinearLayout = root.findViewById(R.id.claimResultCard)
    private val tvClaimResultTitle: TextView = root.findViewById(R.id.tvClaimResultTitle)
    private val tvClaimResultBody: TextView = root.findViewById(R.id.tvClaimResultBody)
    private val btnClaimOneTapCallback: MaterialButton = root.findViewById(R.id.btnClaimOneTapCallback)
    private val tvClaimCallbackSubtitle: TextView = root.findViewById(R.id.tvClaimCallbackSubtitle)

    private val tvChecksTitle: TextView = root.findViewById(R.id.tvChecksTitle)
    private val rowCheckPin: View = root.findViewById(R.id.rowCheckPin)
    private val boxCheckPin: View = root.findViewById(R.id.boxCheckPin)
    private val icCheckPin: View = root.findViewById(R.id.icCheckPin)
    private val tvCheckPin: TextView = root.findViewById(R.id.tvCheckPin)

    private val rowCheckDial: View = root.findViewById(R.id.rowCheckDial)
    private val boxCheckDial: View = root.findViewById(R.id.boxCheckDial)
    private val icCheckDial: View = root.findViewById(R.id.icCheckDial)
    private val tvCheckDial: TextView = root.findViewById(R.id.tvCheckDial)

    private val rowCheckMoney: View = root.findViewById(R.id.rowCheckMoney)
    private val boxCheckMoney: View = root.findViewById(R.id.boxCheckMoney)
    private val icCheckMoney: View = root.findViewById(R.id.icCheckMoney)
    private val tvCheckMoney: TextView = root.findViewById(R.id.tvCheckMoney)

    private val checklistAlertCard: View = root.findViewById(R.id.checklistAlertCard)
    private val tvChecklistAlertTitle: TextView = root.findViewById(R.id.tvChecklistAlertTitle)
    private val tvChecklistAlertBody: TextView = root.findViewById(R.id.tvChecklistAlertBody)
    private val btnCheckSms: MaterialButton = root.findViewById(R.id.btnSidebarCheckSms)

    private val btnLangEnglish: TextView = root.findViewById(R.id.btnLangEnglish)
    private val btnLangTwi: TextView = root.findViewById(R.id.btnLangTwi)

    private val twiAudioPlayer = TwiAudioAlertPlayer(context) { speaking ->
        btnListenTwi.post {
            val copy = copyFor(language)
            btnListenTwi.text = if (speaking) copy.listenTwiSpeaking else copy.listenTwi
        }
    }

    private var primarySnapshot: CallUiSnapshot? = null
    private var secondarySnapshot: CallUiSnapshot? = null
    private var inspectingSecondary: Boolean = false
    private val checkStates = mutableMapOf<String, CallCheckState>()
    private var currentEffectiveScamType: ScamType = ScamType.None

    private var activeTab: Tab = Tab.Verdict
    private var language: Language = Language.English
    private var reportPickerVisible = false
    private var dragStartX = 0f

    var isOpen: Boolean = false
        private set

    init {
        bindInteractions()
        applyLanguage()
        selectTab(Tab.Verdict)
    }

    fun updateCall(snapshot: CallUiSnapshot) {
        updateCalls(primary = snapshot, secondary = null, focusSecondary = false)
    }

    /**
     * Updates the primary call and an optional second call (call waiting or on hold).
     * Each caller keeps its own isolated claim & checklist state so switching between Call 1
     * and Call 2 never leaks red flags from one caller onto another.
     */
    fun updateCalls(
        primary: CallUiSnapshot,
        secondary: CallUiSnapshot?,
        focusSecondary: Boolean = false
    ) {
        primarySnapshot = primary
        secondarySnapshot = secondary
        if (secondary == null) {
            inspectingSecondary = false
        } else if (focusSecondary) {
            inspectingSecondary = true
        }
        renderActiveCallState()
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        reportPickerVisible = false
        reportChooserRow.visibility = View.GONE

        val width = sheet.width.takeIf { it > 0 }?.toFloat()
            ?: context.resources.getDimension(R.dimen.sidebar_width)
        sheet.visibility = View.VISIBLE
        sheet.translationX = width
        scrim.visibility = View.VISIBLE
        scrim.alpha = 0f

        sheet.animate()
            .translationX(0f)
            .setDuration(ANIM_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        scrim.animate()
            .alpha(1f)
            .setDuration(ANIM_DURATION_MS)
            .start()
        handleTouch.animate().alpha(0f).setDuration(120L).start()
    }

    fun close() {
        twiAudioPlayer.stop()
        if (!isOpen) return
        isOpen = false
        val width = sheet.width.takeIf { it > 0 }?.toFloat()
            ?: context.resources.getDimension(R.dimen.sidebar_width)

        sheet.animate()
            .translationX(width)
            .setDuration(ANIM_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                sheet.visibility = View.GONE
                onClosed?.invoke()
            }
            .start()
        scrim.animate()
            .alpha(0f)
            .setDuration(ANIM_DURATION_MS)
            .withEndAction { scrim.visibility = View.GONE }
            .start()
        handleTouch.animate().alpha(1f).setDuration(150L).start()
    }

    fun release() {
        twiAudioPlayer.release()
    }

    private fun activeSnapshot(): CallUiSnapshot? {
        return if (inspectingSecondary && secondarySnapshot != null) secondarySnapshot else primarySnapshot
    }

    private fun stateKeyFor(snapshot: CallUiSnapshot, isSecondaryFallback: Boolean): String {
        val normalized = PhoneDirectory.normalizeAddress(snapshot.number)
        if (normalized.isNotBlank()) return normalized
        return if (isSecondaryFallback) "secondary" else "primary"
    }

    private fun checkStateFor(snapshot: CallUiSnapshot, isSecondaryFallback: Boolean): CallCheckState {
        val key = stateKeyFor(snapshot, isSecondaryFallback)
        return checkStates.getOrPut(key) { CallCheckState() }
    }

    private fun activeCheckState(): CallCheckState? {
        val snapshot = activeSnapshot() ?: return null
        return checkStateFor(snapshot, inspectingSecondary && secondarySnapshot != null)
    }

    private fun activeCallbackTarget(): CallbackTarget? {
        val claim = activeCheckState()?.selectedClaim ?: return null
        val simOp = OneTapCallbackHelper.detectSimOperatorName(context)
        return OneTapCallbackHelper.resolveTarget(claim, simOp)
    }

    private fun executeCallback(target: CallbackTarget) {
        close()
        if (onOneTapCallback != null) {
            onOneTapCallback.invoke(target)
        } else {
            OneTapCallbackHelper.hangUpAndDial(context, target.dialNumber)
        }
    }

    private fun bindInteractions() {
        handleTouch.setOnClickListener { open() }
        scrim.setOnClickListener { close() }
        btnClose.setOnClickListener { close() }

        tabCallPrimary.setOnClickListener {
            if (inspectingSecondary) {
                inspectingSecondary = false
                reportPickerVisible = false
                reportChooserRow.visibility = View.GONE
                twiAudioPlayer.stop()
                renderActiveCallState()
            }
        }
        tabCallSecondary.setOnClickListener {
            if (!inspectingSecondary && secondarySnapshot != null) {
                inspectingSecondary = true
                reportPickerVisible = false
                reportChooserRow.visibility = View.GONE
                twiAudioPlayer.stop()
                renderActiveCallState()
            }
        }

        // Swipe right on the sidebar to close it smoothly with one hand.
        sheet.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    false
                }
                MotionEvent.ACTION_UP -> {
                    if (event.rawX - dragStartX > dp(64)) {
                        close()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        tabVerdict.setOnClickListener { selectTab(Tab.Verdict) }
        tabWho.setOnClickListener { selectTab(Tab.Who) }
        tabChecks.setOnClickListener { selectTab(Tab.Checks) }
        btnGoToWho.setOnClickListener { selectTab(Tab.Who) }

        btnListenTwi.setOnClickListener {
            if (twiAudioPlayer.isSpeaking()) {
                twiAudioPlayer.stop()
            } else {
                twiAudioPlayer.speakDanger(currentEffectiveScamType)
            }
        }

        btnHangUp.setOnClickListener {
            val target = activeCallbackTarget()
            if (target != null) {
                executeCallback(target)
            } else {
                close()
                onHangUp()
            }
        }

        btnClaimOneTapCallback.setOnClickListener {
            val target = activeCallbackTarget() ?: return@setOnClickListener
            executeCallback(target)
        }

        btnReport.setOnClickListener {
            reportPickerVisible = !reportPickerVisible
            reportChooserRow.visibility = if (reportPickerVisible) View.VISIBLE else View.GONE
        }
        btnReportMtn.setOnClickListener { launchReportSms("419") }
        btnReportTelecel.setOnClickListener { launchReportSms("292") }

        claimViews.forEach { (claim, view) ->
            view.setOnClickListener {
                val state = activeCheckState() ?: return@setOnClickListener
                state.selectedClaim = if (state.selectedClaim == claim) null else claim
                renderClaimChips()
                renderClaimResult()
                renderVerdictAndHandle()
                val snapshot = activeSnapshot()
                if (snapshot != null && isImpersonationEscalated(snapshot, state)) vibrateShort()
            }
        }

        rowCheckPin.setOnClickListener {
            val state = activeCheckState() ?: return@setOnClickListener
            state.askPin = !state.askPin
            onChecklistChanged(state.askPin)
        }
        rowCheckDial.setOnClickListener {
            val state = activeCheckState() ?: return@setOnClickListener
            state.askDial = !state.askDial
            onChecklistChanged(state.askDial)
        }
        rowCheckMoney.setOnClickListener {
            val state = activeCheckState() ?: return@setOnClickListener
            state.askMoney = !state.askMoney
            onChecklistChanged(state.askMoney)
        }

        btnCheckSms.setOnClickListener {
            val number = activeSnapshot()?.number.orEmpty()
            close()
            onCheckSms(number)
        }

        btnLangEnglish.setOnClickListener {
            if (language != Language.English) {
                language = Language.English
                applyLanguage()
            }
        }
        btnLangTwi.setOnClickListener {
            if (language != Language.Twi) {
                language = Language.Twi
                applyLanguage()
            }
        }
    }

    private fun onChecklistChanged(justChecked: Boolean) {
        renderChecklist()
        renderVerdictAndHandle()
        if (justChecked) vibrateShort()
    }

    private fun selectTab(tab: Tab) {
        activeTab = tab
        panelVerdict.visibility = if (tab == Tab.Verdict) View.VISIBLE else View.GONE
        panelWho.visibility = if (tab == Tab.Who) View.VISIBLE else View.GONE
        panelChecks.visibility = if (tab == Tab.Checks) View.VISIBLE else View.GONE

        styleSegment(tabVerdict, tab == Tab.Verdict)
        styleSegment(tabWho, tab == Tab.Who)
        styleSegment(tabChecks, tab == Tab.Checks)
    }

    private fun applyLanguage() {
        val copy = copyFor(language)
        tvSidebarHeader.text = copy.guardTitle
        tabVerdict.text = copy.tabVerdict
        tabWho.text = copy.tabWho
        tabChecks.text = copy.tabChecks

        btnReport.text = copy.report
        btnReportMtn.text = copy.reportMtn
        btnReportTelecel.text = copy.reportTelecel
        tvGoToWho.text = copy.promptClaim
        btnListenTwi.text = if (twiAudioPlayer.isSpeaking()) copy.listenTwiSpeaking else copy.listenTwi

        tvWhoTitle.text = copy.promptClaim
        claimViews[Claim.Bank]?.text = copy.claimBank
        claimViews[Claim.Relative]?.text = copy.claimRelative
        claimViews[Claim.Other]?.text = copy.claimOther

        tvChecksTitle.text = copy.promptChecklist
        tvCheckPin.text = copy.checkPin
        tvCheckDial.text = copy.checkDial
        tvCheckMoney.text = copy.checkMoney
        tvChecklistAlertTitle.text = copy.redFlagTitle
        tvChecklistAlertBody.text = copy.redFlagBody
        btnCheckSms.text = copy.checkSms

        styleSegment(btnLangEnglish, language == Language.English)
        styleSegment(btnLangTwi, language == Language.Twi)

        renderActiveCallState()
    }

    private fun renderActiveCallState() {
        renderCallSwitcher()
        renderVerdictAndHandle()
        renderClaimChips()
        renderClaimResult()
        renderChecklist()
    }

    private fun renderCallSwitcher() {
        val secondary = secondarySnapshot
        if (secondary == null) {
            callSwitcher.visibility = View.GONE
            return
        }
        val copy = copyFor(language)
        callSwitcher.visibility = View.VISIBLE
        tabCallPrimary.text = copy.callCurrent
        tabCallSecondary.text = when (secondary.state) {
            Call.STATE_RINGING -> copy.callWaiting
            Call.STATE_HOLDING -> copy.callHeld
            else -> secondary.stateLabel.ifBlank { copy.callWaiting }
        }
        styleSegment(tabCallPrimary, !inspectingSecondary)
        styleSegment(tabCallSecondary, inspectingSecondary)
    }

    /**
     * Proposal 3: Derives the local [ScamType] for a call from live Checks/Who? taps or the
     * underlying SMS/call context (so calls get a human-readable scam name instead of "%").
     */
    private fun resolveScamType(snapshot: CallUiSnapshot, state: CallCheckState): ScamType {
        return when {
            state.askPin -> ScamType.PinOrOtpRequest
            state.askMoney || state.askDial -> ScamType.FakeReversal
            isImpersonationEscalated(snapshot, state) -> ScamType.FakeTelcoClaim
            state.selectedClaim == Claim.Relative && !snapshot.knownContact -> ScamType.FamilyEmergency
            snapshot.scamType != ScamType.None -> snapshot.scamType
            snapshot.warningLabel == RiskLabel.Danger -> ScamType.GeneralScam
            else -> ScamType.None
        }
    }

    private fun computeEffectiveRisk(snapshot: CallUiSnapshot, isSecondaryFallback: Boolean): Pair<RiskLabel, Int> {
        val state = checkStateFor(snapshot, isSecondaryFallback)
        val anyRedFlag = state.askPin || state.askDial || state.askMoney
        val impersonation = isImpersonationEscalated(snapshot, state)
        val label = when {
            anyRedFlag || impersonation -> RiskLabel.Danger
            else -> snapshot.warningLabel
        }
        val score = when {
            anyRedFlag -> maxOf(snapshot.riskScore, 92)
            impersonation -> maxOf(snapshot.riskScore, 85)
            else -> snapshot.riskScore
        }
        return label to score
    }

    private fun renderVerdictAndHandle() {
        val snapshot = activeSnapshot() ?: return
        val state = checkStateFor(snapshot, inspectingSecondary && secondarySnapshot != null)
        val copy = copyFor(language)
        val isTwi = language == Language.Twi

        val anyRedFlag = state.askPin || state.askDial || state.askMoney
        val impersonation = isImpersonationEscalated(snapshot, state)
        val (effectiveLabel, effectiveScore) = computeEffectiveRisk(
            snapshot,
            inspectingSecondary && secondarySnapshot != null
        )
        val scamType = resolveScamType(snapshot, state)
        currentEffectiveScamType = scamType

        val accentRes = when (effectiveLabel) {
            RiskLabel.Safe -> R.color.guard_safe
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Danger -> R.color.guard_danger
        }
        val panelRes = when (effectiveLabel) {
            RiskLabel.Safe -> R.drawable.bg_verdict_safe
            RiskLabel.Watch -> R.drawable.bg_verdict_warning
            RiskLabel.Danger -> R.drawable.bg_verdict_danger
        }
        // Proposal 1: polymorphic Danger icon per scam type (Stop hand / Phone off / Warning triangle).
        val iconRes = when (effectiveLabel) {
            RiskLabel.Safe -> R.drawable.ic_shield_check
            RiskLabel.Watch -> R.drawable.ic_warning
            RiskLabel.Danger -> scamType.dangerIconRes
        }
        val word = when (effectiveLabel) {
            RiskLabel.Safe -> copy.labelSafe
            RiskLabel.Watch -> copy.labelWatch
            RiskLabel.Danger -> copy.labelDanger
        }

        val accent = color(accentRes)
        verdictCard.setBackgroundResource(panelRes)
        ivVerdictIcon.setImageResource(iconRes)
        ivVerdictIcon.setColorFilter(accent)
        tvVerdictBadge.setTextColor(accent)

        // Proposal 3: Replace the raw "%" score with the local scam type label in English or Twi.
        val typeLabel = scamType.label(isTwi)
        tvVerdictBadge.text = if (typeLabel.isNotBlank() && effectiveLabel != RiskLabel.Safe) {
            "$word · $typeLabel"
        } else {
            word
        }

        when {
            anyRedFlag -> {
                tvVerdictHeadline.text = scamType.headline(isTwi)
                tvVerdictReason.text = scamType.rule(isTwi)
            }
            impersonation -> {
                val org = claimDisplayName(state.selectedClaim!!)
                tvVerdictHeadline.text = copy.claimOfficialTitle(org)
                tvVerdictReason.text = copy.claimOfficialBody(org)
            }
            effectiveLabel == RiskLabel.Danger && scamType != ScamType.None -> {
                tvVerdictHeadline.text = scamType.headline(isTwi)
                tvVerdictReason.text = snapshot.warningDetail.ifBlank { scamType.rule(isTwi) }
            }
            else -> {
                tvVerdictHeadline.text = snapshot.warningTitle
                tvVerdictReason.text = snapshot.warningDetail
            }
        }

        // Proposal 3: 1-tap Twi audio alert shown on Danger verdicts.
        btnListenTwi.visibility = if (effectiveLabel == RiskLabel.Danger) View.VISIBLE else View.GONE

        // Proposal 4: upgrade the Verdict primary button to One-Tap Callback if a telco/bank was chosen.
        val callbackTarget = activeCallbackTarget()
        if (callbackTarget != null) {
            btnHangUp.text = if (isTwi) callbackTarget.buttonTitleTwi else callbackTarget.buttonTitleEn
            tvHangUpSub.text = if (isTwi) callbackTarget.subtitleTwi else callbackTarget.subtitleEn
            tvHangUpSub.visibility = View.VISIBLE
        } else {
            btnHangUp.text = copy.hangUp
            tvHangUpSub.visibility = View.GONE
        }

        // Edge handle reflects the highest active risk across Call 1 and Call 2.
        val primaryRisk = primarySnapshot?.let { computeEffectiveRisk(it, false) }
        val secondaryRisk = secondarySnapshot?.let { computeEffectiveRisk(it, true) }
        val combinedLabel = CallWaitingPolicy.highestRisk(
            primaryRisk?.first ?: effectiveLabel,
            secondaryRisk?.first
        )
        val combinedScore = maxOf(primaryRisk?.second ?: effectiveScore, secondaryRisk?.second ?: 0)

        val handleBg = if (combinedLabel == RiskLabel.Danger) R.color.guard_danger else R.color.guard_primary
        val handleIconTint = if (combinedLabel == RiskLabel.Danger) R.color.white else R.color.guard_on_primary
        ViewCompat.setBackgroundTintList(handlePill, ColorStateList.valueOf(color(handleBg)))
        handleChevron.setColorFilter(color(handleIconTint))
        onEffectiveRiskChanged?.invoke(combinedLabel, combinedScore)
    }

    private fun renderClaimChips() {
        val selectedClaim = activeCheckState()?.selectedClaim
        claimViews.forEach { (claim, view) ->
            val selected = claim == selectedClaim
            view.setBackgroundResource(
                if (selected) R.drawable.bg_sidebar_option_selected else R.drawable.bg_sidebar_option
            )
            view.setTextColor(color(if (selected) R.color.guard_primary else R.color.guard_text))
        }
    }

    private fun renderClaimResult() {
        val claim = activeCheckState()?.selectedClaim
        if (claim == null) {
            claimResultCard.visibility = View.GONE
            return
        }
        val copy = copyFor(language)
        val isTwi = language == Language.Twi
        val known = activeSnapshot()?.knownContact == true
        claimResultCard.visibility = View.VISIBLE

        when (claim) {
            Claim.Mtn, Claim.Telecel, Claim.At -> {
                val org = claimDisplayName(claim)
                val isDanger = !known
                styleClaimCard(isDanger)
                tvClaimResultTitle.text = copy.claimOfficialTitle(org)
                tvClaimResultBody.text = copy.claimOfficialBody(org)
            }
            Claim.Bank -> {
                styleClaimCard(!known)
                tvClaimResultTitle.text = copy.claimBankTitle
                tvClaimResultBody.text = copy.claimBankBody
            }
            Claim.Relative -> {
                styleClaimCard(false)
                tvClaimResultTitle.text = copy.claimRelativeTitle
                tvClaimResultBody.text = copy.claimRelativeBody
            }
            Claim.Other -> {
                styleClaimCard(false)
                tvClaimResultTitle.text = copy.claimOtherTitle
                tvClaimResultBody.text = copy.claimOtherBody
            }
        }

        // Proposal 4: One-Tap Callback directly inside the Who? result card for MTN/Telecel/AT/Bank.
        val target = activeCallbackTarget()
        if (target != null) {
            btnClaimOneTapCallback.visibility = View.VISIBLE
            tvClaimCallbackSubtitle.visibility = View.VISIBLE
            btnClaimOneTapCallback.text = if (isTwi) target.buttonTitleTwi else target.buttonTitleEn
            tvClaimCallbackSubtitle.text = if (isTwi) target.subtitleTwi else target.subtitleEn
        } else {
            btnClaimOneTapCallback.visibility = View.GONE
            tvClaimCallbackSubtitle.visibility = View.GONE
        }
    }

    private fun styleClaimCard(isDanger: Boolean) {
        claimResultCard.setBackgroundResource(
            if (isDanger) R.drawable.bg_verdict_danger else R.drawable.bg_verdict_warning
        )
        tvClaimResultTitle.setTextColor(
            color(if (isDanger) R.color.guard_danger else R.color.guard_warning)
        )
    }

    private fun renderChecklist() {
        val state = activeCheckState()
        val pin = state?.askPin == true
        val dial = state?.askDial == true
        val money = state?.askMoney == true
        styleCheckRow(rowCheckPin, boxCheckPin, icCheckPin, pin)
        styleCheckRow(rowCheckDial, boxCheckDial, icCheckDial, dial)
        styleCheckRow(rowCheckMoney, boxCheckMoney, icCheckMoney, money)
        checklistAlertCard.visibility = if (pin || dial || money) View.VISIBLE else View.GONE
    }

    private fun styleCheckRow(row: View, box: View, icon: View, checked: Boolean) {
        row.setBackgroundResource(
            if (checked) R.drawable.bg_sidebar_option_danger else R.drawable.bg_sidebar_option
        )
        box.setBackgroundResource(
            if (checked) R.drawable.bg_checkbox_checked else R.drawable.bg_checkbox_unchecked
        )
        icon.visibility = if (checked) View.VISIBLE else View.GONE
    }

    private fun styleSegment(view: TextView, active: Boolean) {
        if (active) {
            view.setBackgroundResource(R.drawable.bg_segmented_active)
            view.setTextColor(color(R.color.guard_on_primary))
        } else {
            view.background = null
            view.setTextColor(color(R.color.guard_text_muted))
        }
    }

    private fun isImpersonationEscalated(snapshot: CallUiSnapshot, state: CallCheckState): Boolean {
        return !snapshot.knownContact &&
            state.selectedClaim in setOf(Claim.Mtn, Claim.Telecel, Claim.At, Claim.Bank)
    }

    private fun claimDisplayName(claim: Claim): String = when (claim) {
        Claim.Mtn -> "MTN"
        Claim.Telecel -> "Telecel"
        Claim.At -> "AT"
        Claim.Bank -> "bank"
        Claim.Relative -> "relative"
        Claim.Other -> "caller"
    }

    private fun launchReportSms(shortcode: String) {
        val number = activeSnapshot()?.number.orEmpty().ifBlank { "unknown number" }
        val body = "Suspected MoMo scam call from $number"
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$shortcode")).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun vibrateShort() {
        val vibrator = ContextCompat.getSystemService(context, Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(90L, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(90L)
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun copyFor(lang: Language): Copy = when (lang) {
        Language.English -> Copy(
            guardTitle = "Guard",
            callCurrent = "Current call",
            callWaiting = "Waiting call",
            callHeld = "On hold",
            tabVerdict = "Verdict",
            tabWho = "Who?",
            tabChecks = "Checks",
            hangUp = "Hang up and verify",
            report = "Report to 419 / 292",
            reportMtn = "SMS 419 (MTN)",
            reportTelecel = "SMS 292 (Telecel)",
            promptClaim = "Who do they say they are?",
            promptChecklist = "Did they ask you to…",
            checkSms = "Check an SMS",
            listenTwi = "Listen in Twi",
            listenTwiSpeaking = "Playing Twi warning…",
            labelDanger = "DANGER",
            labelWatch = "WATCH",
            labelSafe = "SAFE",
            claimBank = "My bank",
            claimRelative = "A relative",
            claimOther = "Other",
            checkPin = "Share a PIN or OTP",
            checkDial = "Dial a code",
            checkMoney = "Send money back",
            redFlagTitle = "Stop — strong scam sign",
            redFlagBody = "No real staff or bank asks for this. Hang up now.",
            claimOfficialTitle = { org -> "Not an official $org number" },
            claimOfficialBody = { _ -> "Hang up and call the official line (100) yourself. Never share a PIN or OTP." },
            claimBankTitle = "Banks never ask for PINs by phone",
            claimBankBody = "Hang up and call the official number on your card or bank app.",
            claimRelativeTitle = "Verify before sending money",
            claimRelativeBody = "Scammers often pretend to be family. Hang up and call their saved number.",
            claimOtherTitle = "Pause before acting",
            claimOtherBody = "If they rush you to approve a reversal or share a code, hang up and check first."
        )

        // Draft Twi strings for prototype — flagged for native-speaker review.
        Language.Twi -> Copy(
            guardTitle = "Guard",
            callCurrent = "Frɛ a ɛrekɔ so",
            callWaiting = "Frɛ a ɛretwɛn",
            callHeld = "Agyae kakra",
            tabVerdict = "Gyinaesi",
            tabWho = "Hwan?",
            tabChecks = "Nhwehwɛmu",
            hangUp = "Twa frɛ no na hwɛ mu",
            report = "Bɔ amanneɛ wɔ 419 / 292",
            reportMtn = "SMS 419 (MTN)",
            reportTelecel = "SMS 292 (Telecel)",
            promptClaim = "Wɔse wɔyɛ hwan?",
            promptChecklist = "Wɔaka sɛ…",
            checkSms = "Hwɛ SMS bi mu",
            listenTwi = "Tie wɔ Twi mu",
            listenTwiSpeaking = "Ɛrebɔ Twi kɔkɔbɔ…",
            labelDanger = "ASIANE",
            labelWatch = "HWƐ YIE",
            labelSafe = "ASOMDWOE",
            claimBank = "Me bank",
            claimRelative = "Me busuani",
            claimOther = "Obi foforɔ",
            checkPin = "Ma wɔn PIN anaa OTP",
            checkDial = "Bɔ nɔma/code bi",
            checkMoney = "San mane sika",
            redFlagTitle = "Gyae — ɛyɛ nsisi sɛnkyerɛnne",
            redFlagBody = "Adwumayɛfoɔ anaa bank mmisa wei da. Twa frɛ no seesei.",
            claimOfficialTitle = { org -> "Ɛnyɛ $org nɔma paa" },
            claimOfficialBody = { _ -> "Twa frɛ no na wo ankasa frɛ wɔn nɔma (100). Mfa wo PIN anaa OTP mma obiara." },
            claimBankTitle = "Bank mmisa PIN wɔ fon so da",
            claimBankBody = "Twa frɛ no na frɛ nɔma a ɛwɔ wo card anaa bank app so.",
            claimRelativeTitle = "Hwɛ mu ansa na womane sika",
            claimRelativeBody = "Nsisiifoɔ taa yɛ wɔn ho sɛ abusuafoɔ. Twa frɛ no na frɛ wɔn nɔma a woasie no.",
            claimOtherTitle = "Twɛn kakra ansa na woayɛ biribi",
            claimOtherBody = "Sɛ wɔreka sɛ yɛ no ntɛm a, twa frɛ no na hwɛ mu yie."
        )
    }

    private companion object {
        const val ANIM_DURATION_MS = 220L
    }
}
