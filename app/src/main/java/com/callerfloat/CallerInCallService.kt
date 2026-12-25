package com.callerfloat

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile

class CallerInCallService : InCallService() {

    companion object {
        @Volatile
        private var instance: CallerInCallService? = null

        @Volatile
        private var currentCall: Call? = null

        @Volatile
        var isMutedState: Boolean = false
            private set

        @Volatile
        var isSpeakerState: Boolean = false
            private set

        fun isManagingCall(): Boolean = instance != null && currentCall != null

        fun isBound(): Boolean = instance != null

        fun answerCall(): Boolean {
            val call = currentCall ?: return false
            return try {
                call.answer(VideoProfile.STATE_AUDIO_ONLY)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun hangupCall(): Boolean {
            val call = currentCall ?: return false
            return try {
                @Suppress("DEPRECATION")
                val st = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    call.details.state
                } else {
                    call.state
                }
                if (st == Call.STATE_RINGING) {
                    call.reject(false, null)
                } else {
                    call.disconnect()
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        fun toggleSpeaker(): Boolean {
            val svc = instance ?: return false
            val audio = svc.callAudioState
            val currentlySpeaker = audio?.route == CallAudioState.ROUTE_SPEAKER
            val targetRoute = if (currentlySpeaker) {
                val mask = audio?.supportedRouteMask ?: CallAudioState.ROUTE_WIRED_OR_EARPIECE
                when {
                    (mask and CallAudioState.ROUTE_BLUETOOTH) != 0 -> CallAudioState.ROUTE_BLUETOOTH
                    (mask and CallAudioState.ROUTE_WIRED_HEADSET) != 0 -> CallAudioState.ROUTE_WIRED_HEADSET
                    else -> CallAudioState.ROUTE_EARPIECE
                }
            } else {
                CallAudioState.ROUTE_SPEAKER
            }
            return try {
                @Suppress("DEPRECATION")
                svc.setAudioRoute(targetRoute)
                isSpeakerState = (targetRoute == CallAudioState.ROUTE_SPEAKER)
                FloatingOverlayService.notifyInCallAudioChanged(isMutedState, isSpeakerState)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun toggleMute(): Boolean {
            val svc = instance ?: return false
            val currentlyMuted = svc.callAudioState?.isMuted ?: isMutedState
            val nextMute = !currentlyMuted
            return try {
                svc.setMuted(nextMute)
                isMutedState = nextMute
                FloatingOverlayService.notifyInCallAudioChanged(isMutedState, isSpeakerState)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun playDtmf(digit: Char): Boolean {
            val call = currentCall ?: return false
            val svc = instance ?: return false
            return try {
                call.playDtmfTone(digit)
                svc.mainHandler.postDelayed({
                    try {
                        call.stopDtmfTone()
                    } catch (_: Exception) {
                    }
                }, 180L)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            dispatchCallState(call, state)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            val state = getCallStateCompat(call)
            if (state == Call.STATE_ACTIVE && details.connectTimeMillis > 0L) {
                val elapsedBase = epochToElapsed(details.connectTimeMillis)
                FloatingOverlayService.notifyInCallState(
                    phase = FloatingOverlayService.IN_CALL_PHASE_ACTIVE,
                    connectedElapsedBase = elapsedBase
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        currentCall?.unregisterCallback(callCallback)
        currentCall = null
        if (instance === this) {
            instance = null
        }
        isMutedState = false
        isSpeakerState = false
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        instance = this
        currentCall?.unregisterCallback(callCallback)
        currentCall = call
        call.registerCallback(callCallback)

        val audio = callAudioState
        isMutedState = audio?.isMuted == true
        isSpeakerState = audio?.route == CallAudioState.ROUTE_SPEAKER

        val rawNumber = call.details?.handle?.schemeSpecificPart.orEmpty().trim()
        val state = getCallStateCompat(call)
        val isOutgoing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            call.details.callDirection == Call.Details.DIRECTION_OUTGOING
        } else {
            state == Call.STATE_DIALING || state == Call.STATE_CONNECTING
        }

        // Wake screen if an incoming call arrives while screen is off or locked
        if (!isOutgoing) {
            wakeScreenIfLocked()
        }

        FloatingOverlayService.showFromInCall(
            context = applicationContext,
            number = rawNumber.ifEmpty { "未知号码" },
            isOutgoing = isOutgoing,
            initialPhase = mapStateToPhase(state),
            connectedElapsedBase = if (state == Call.STATE_ACTIVE && call.details.connectTimeMillis > 0L) {
                epochToElapsed(call.details.connectTimeMillis)
            } else 0L
        )
        FloatingOverlayService.notifyInCallAudioChanged(isMutedState, isSpeakerState)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        call.unregisterCallback(callCallback)
        if (currentCall === call) {
            currentCall = null
            isMutedState = false
            isSpeakerState = false
            FloatingOverlayService.notifyInCallState(
                phase = FloatingOverlayService.IN_CALL_PHASE_ENDED,
                connectedElapsedBase = 0L
            )
            LockScreenCallActivity.dismissIfShowing()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        @Suppress("DEPRECATION")
        super.onCallAudioStateChanged(audioState)
        if (audioState == null) return
        isMutedState = audioState.isMuted
        isSpeakerState = audioState.route == CallAudioState.ROUTE_SPEAKER
        FloatingOverlayService.notifyInCallAudioChanged(isMutedState, isSpeakerState)
    }

    private fun dispatchCallState(call: Call, state: Int) {
        val phase = mapStateToPhase(state)
        val connectedBase = if (state == Call.STATE_ACTIVE) {
            val connEpoch = call.details?.connectTimeMillis ?: 0L
            if (connEpoch > 0L) epochToElapsed(connEpoch) else SystemClock.elapsedRealtime()
        } else 0L

        FloatingOverlayService.notifyInCallState(phase, connectedBase)
        if (state == Call.STATE_DISCONNECTED) {
            LockScreenCallActivity.dismissIfShowing()
        }
    }

    private fun mapStateToPhase(state: Int): Int {
        return when (state) {
            Call.STATE_ACTIVE, Call.STATE_HOLDING -> FloatingOverlayService.IN_CALL_PHASE_ACTIVE
            Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING -> FloatingOverlayService.IN_CALL_PHASE_ENDED
            else -> FloatingOverlayService.IN_CALL_PHASE_WAITING
        }
    }

    private fun getCallStateCompat(call: Call): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            call.details.state
        } else {
            @Suppress("DEPRECATION")
            call.state
        }
    }

    private fun epochToElapsed(epochMs: Long): Long {
        val delta = (System.currentTimeMillis() - epochMs).coerceIn(0L, 3_600_000L)
        return SystemClock.elapsedRealtime() - delta
    }

    private fun wakeScreenIfLocked() {
        try {
            val pm = getSystemService(PowerManager::class.java)
            val km = getSystemService(KeyguardManager::class.java)
            val screenOff = pm?.isInteractive == false
            val locked = km?.isKeyguardLocked == true
            if (screenOff || locked) {
                val intent = Intent(this, LockScreenCallActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                startActivity(intent)
            }
        } catch (_: Exception) {
        }
    }
}
