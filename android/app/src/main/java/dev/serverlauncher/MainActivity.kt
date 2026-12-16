package dev.serverlauncher

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : FragmentActivity() {
    internal var lastInteraction = android.os.SystemClock.elapsedRealtime()
        private set

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastInteraction = android.os.SystemClock.elapsedRealtime()
    }

    internal var keyboard: ((Int) -> Boolean)? = null

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.repeatCount == 0 && event.action == KeyEvent.ACTION_DOWN && !event.isCanceled &&
            event.hasModifiers(KeyEvent.META_CTRL_ON) && keyboard?.invoke(keyCode) == true) return true
        return super.onKeyShortcut(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent { Launcher() }
    }
}
