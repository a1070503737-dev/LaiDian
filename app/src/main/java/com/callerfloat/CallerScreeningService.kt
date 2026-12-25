package com.callerfloat

import android.content.Context
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService

class CallerScreeningService : CallScreeningService() {
    override fun onScreenCall(callDetails: Call.Details) {
        // Always respond immediately so incoming/outgoing calls are never delayed or blocked
        respondToCall(callDetails, CallResponse.Builder().build())

        val direction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            callDetails.callDirection
        } else {
            Call.Details.DIRECTION_INCOMING
        }

        val isOutgoing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            direction == Call.Details.DIRECTION_OUTGOING
        if (isOutgoing) {
            val prefs = getSharedPreferences(FloatingOverlayService.PREF_UI, Context.MODE_PRIVATE)
            val enableOutgoing = prefs.getBoolean(FloatingOverlayService.KEY_ENABLE_OUTGOING, true)
            if (!enableOutgoing) return
        }

        val rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty().trim()
        if (rawNumber.isNotEmpty()) {
            FloatingOverlayService.show(
                context = applicationContext,
                number = rawNumber,
                isTest = false,
                isOutgoing = isOutgoing
            )
        }
    }
}
