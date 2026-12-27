package com.colabworkspace

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.colabworkspace.browser.BrowserSessionHolder
import com.colabworkspace.diagnostics.DiagnosticsLog
import com.colabworkspace.session.BackgroundTrialStore

class ColabWorkspaceApp : Application() {

    lateinit var diagnostics: DiagnosticsLog
        private set

    lateinit var browser: BrowserSessionHolder
        private set

    lateinit var trials: BackgroundTrialStore
        private set

    // Initialized only when their native section is opened, never in Gecko child processes.
    val ai by lazy { com.colabworkspace.ai.AiController(this) }
    val drive by lazy { com.colabworkspace.drive.DriveController(this) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> diagnostics.record("screen_on", "system_broadcast")
                Intent.ACTION_SCREEN_OFF -> diagnostics.record("screen_off", "system_broadcast")
                Intent.ACTION_USER_PRESENT -> diagnostics.record("user_present", "system_broadcast")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // GeckoView runs content in separate app processes. Only the main
        // process may create the runtime, session, diagnostics log and
        // connectivity callback.
        if (Application.getProcessName() != packageName) return

        diagnostics = DiagnosticsLog(
            context = this,
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            geckoViewVersion = BuildConfig.GECKOVIEW_VERSION,
        )
        diagnostics.record(
            "app_process_start",
            "android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} " +
                "device=${Build.MANUFACTURER} ${Build.MODEL}",
        )
        trials = BackgroundTrialStore(this)
        browser = BrowserSessionHolder(this, diagnostics)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::diagnostics.isInitialized) {
            browser.recordMemoryTrim(level)
        }
    }
}
