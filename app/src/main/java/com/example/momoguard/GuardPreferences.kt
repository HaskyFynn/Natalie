package com.example.momoguard

import android.content.Context

/**
 * Local settings for MoMoGuard 2.0 pilot & research toggles.
 *
 * - Decision-Point Protection (Proposal 2) is OFF by default and strictly opt-in.
 * - Safe-call confirmation (Proposal 1 pilot A/B comparison) is OFF by default so saved contacts
 *   stay completely invisible and fight warning fatigue.
 */
object GuardPreferences {
    private const val PREFS_NAME = "momoguard_v2_prefs"
    private const val KEY_DECISION_POINT_ENABLED = "decision_point_opt_in"
    private const val KEY_PILOT_SHOW_SAFE_CALL = "pilot_show_safe_call"

    fun isDecisionPointEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_DECISION_POINT_ENABLED, false)
    }

    fun setDecisionPointEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DECISION_POINT_ENABLED, enabled).apply()
    }

    fun showSafeCallConfirmationForPilot(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_PILOT_SHOW_SAFE_CALL, false)
    }

    fun setShowSafeCallConfirmationForPilot(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PILOT_SHOW_SAFE_CALL, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
