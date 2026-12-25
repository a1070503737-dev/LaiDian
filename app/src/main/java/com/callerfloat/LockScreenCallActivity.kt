package com.callerfloat

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity

/**
 * Lightweight dark lockscreen host activity ONLY launched when an incoming call arrives
 * while the screen is off or locked, so the screen wakes up and our floating overlay renders on top.
 * When unlocked during normal phone use, this activity is NOT launched at all.
 */
class LockScreenCallActivity : AppCompatActivity() {

    companion object {
        @Volatile
        private var active: LockScreenCallActivity? = null

        fun dismissIfShowing() {
            val act = active ?: return
            act.runOnUiThread {
                if (!act.isFinishing) act.finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        active = this

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        window.decorView.setBackgroundColor(0xCC0D1117.toInt())
    }

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }
}
