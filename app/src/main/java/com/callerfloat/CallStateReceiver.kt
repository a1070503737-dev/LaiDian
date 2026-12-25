package com.callerfloat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

class CallStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                @Suppress("DEPRECATION")
                val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty().trim()
                if (number.isNotEmpty()) {
                    FloatingOverlayService.show(context.applicationContext, number, isTest = false)
                }
                FloatingOverlayService.notifyPhoneState(TelephonyManager.CALL_STATE_RINGING)
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                FloatingOverlayService.notifyPhoneState(TelephonyManager.CALL_STATE_OFFHOOK)
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                FloatingOverlayService.hideDelayed(context.applicationContext, 3000L)
            }
        }
    }
}
