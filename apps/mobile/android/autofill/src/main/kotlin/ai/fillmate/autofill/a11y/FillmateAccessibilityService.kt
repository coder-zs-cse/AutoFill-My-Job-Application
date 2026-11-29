package ai.fillmate.autofill.a11y

import ai.fillmate.autofill.BuildConfig
import ai.fillmate.autofill.R
import ai.fillmate.autofill.di.AutofillGraph
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * Spike AccessibilityService (Bitwarden-style). Shows an ongoing notification; tapping Autofill
 * dismisses the shade, dumps the active window tree to logcat (FillmateA11y), then attempts a
 * best-effort ACTION_SET_TEXT fill using the same snapshot + resolver as AutofillService.
 */
class FillmateAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autofillEngine by lazy { A11yAutofillEngine(AutofillGraph.get(applicationContext)) }

    private val autofillReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != A11yAutofillNotifier.ACTION_AUTOFILL) return
            onAutofillClicked()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        registerAutofillReceiver()
        A11yAutofillNotifier.show(this)
        Log.d(TAG, "service connected; notification posted")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Dump-on-click only; ignore continuous events for the spike.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        runCatching { unregisterReceiver(autofillReceiver) }
        A11yAutofillNotifier.cancel(this)
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun registerAutofillReceiver() {
        val filter = IntentFilter(A11yAutofillNotifier.ACTION_AUTOFILL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(autofillReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(autofillReceiver, filter)
        }
    }

    private fun onAutofillClicked() {
        Log.d(TAG, "autofill action clicked (debug=${BuildConfig.DEBUG})")
        // Collapse the shade so rootInActiveWindow is Chrome/the form, not the notification panel.
        performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        mainHandler.postDelayed({ scanAndDump() }, SHADE_SETTLE_MS)
    }

    private fun scanAndDump() {
        try {
            if (!BuildConfig.DEBUG) {
                Log.d(TAG, "skip a11y autofill: release build")
                mainHandler.post {
                    Toast.makeText(this, getString(R.string.fillmate_a11y_debug_only), Toast.LENGTH_SHORT).show()
                }
                return
            }
            Log.d(TAG, "=== a11y scan start ===")
            val windowList = windows
            if (!windowList.isNullOrEmpty()) {
                A11yStructureDumper.dumpWindows(windowList)
            } else {
                Log.d(TAG, "windows unavailable; falling back to rootInActiveWindow")
                A11yStructureDumper.dumpRoot(rootInActiveWindow)
            }
            val summary = autofillEngine.run(this)
            Log.d(TAG, summary.message)
            Log.d(TAG, "=== a11y scan end ===")
            mainHandler.post {
                Toast.makeText(this, summary.message, Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Log.w(TAG, "a11y scan failed", e)
            mainHandler.post {
                Toast.makeText(this, getString(R.string.fillmate_a11y_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        private const val TAG = "FillmateA11y"
        private const val SHADE_SETTLE_MS = 350L

        @Volatile
        var instance: FillmateAccessibilityService? = null
            private set
    }
}
