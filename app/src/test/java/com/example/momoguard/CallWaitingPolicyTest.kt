package com.example.momoguard

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Test

class CallWaitingPolicyTest {

    @Test
    fun highestRiskPrefersMoreSevereCallInEitherOrder() {
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Safe, RiskLabel.Danger))
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Danger, RiskLabel.Safe))
        assertEquals(RiskLabel.Watch, CallWaitingPolicy.highestRisk(RiskLabel.Safe, RiskLabel.Watch))
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Watch, RiskLabel.Danger))
        assertEquals(RiskLabel.Watch, CallWaitingPolicy.highestRisk(RiskLabel.Watch, null))
        assertEquals(RiskLabel.Safe, CallWaitingPolicy.highestRisk(RiskLabel.Safe, RiskLabel.Safe))
    }

    @Test
    fun pickPrimaryPrefersActiveOverWaitingAndHeld() {
        val states = listOf(Call.STATE_RINGING, Call.STATE_HOLDING, Call.STATE_ACTIVE)
        assertEquals(2, CallWaitingPolicy.pickPrimaryIndex(states))
        assertEquals(0, CallWaitingPolicy.pickWaitingIndex(states, primaryIndex = 2))
        assertEquals(1, CallWaitingPolicy.pickHeldIndex(states, primaryIndex = 2))
    }

    @Test
    fun pickPrimaryFallsBackToHeldWhenActiveEnds() {
        val states = listOf(Call.STATE_HOLDING, Call.STATE_RINGING)
        val primary = CallWaitingPolicy.pickPrimaryIndex(states)
        assertEquals(0, primary)
        assertEquals(1, CallWaitingPolicy.pickWaitingIndex(states, primary))
        assertEquals(-1, CallWaitingPolicy.pickHeldIndex(states, primary))
    }

    @Test
    fun singleRingingCallIsPrimaryWithNoWaitingCall() {
        val states = listOf(Call.STATE_RINGING)
        val primary = CallWaitingPolicy.pickPrimaryIndex(states)
        assertEquals(0, primary)
        assertEquals(-1, CallWaitingPolicy.pickWaitingIndex(states, primary))
        assertEquals(-1, CallWaitingPolicy.pickHeldIndex(states, primary))
    }

    @Test
    fun emptyCallListReturnsMinusOne() {
        assertEquals(-1, CallWaitingPolicy.pickPrimaryIndex(emptyList()))
        assertEquals(-1, CallWaitingPolicy.pickWaitingIndex(emptyList(), -1))
        assertEquals(-1, CallWaitingPolicy.pickHeldIndex(emptyList(), -1))
    }
}
