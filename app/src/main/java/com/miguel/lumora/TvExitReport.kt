package com.lagradost.cloudstream3

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

internal object TvExitReport {
    internal fun relevant(ageMs: Long, alreadyShown: Boolean, foreground: Boolean): Boolean =
        foreground && !alreadyShown && ageMs in 0L..1_800_000L

    // Query only our own last main-process exit. Never collect traces, URLs or media titles.
    @RequiresApi(30)
    fun read(context: Context): String? {
        try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val last = manager.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .firstOrNull { it.processName == context.packageName } ?: return null
            val prefs = context.getSharedPreferences("tv_exit_report", Context.MODE_PRIVATE)
            if (!relevant(
                    System.currentTimeMillis() - last.timestamp,
                    prefs.getLong("seen", 0L) >= last.timestamp,
                    last.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                )) return null
            val reason = when (last.reason) {
                ApplicationExitInfo.REASON_LOW_MEMORY -> R.string.tv_exit_memory
                ApplicationExitInfo.REASON_CRASH_NATIVE -> R.string.tv_exit_native
                ApplicationExitInfo.REASON_CRASH -> R.string.tv_exit_crash
                ApplicationExitInfo.REASON_ANR -> R.string.tv_exit_anr
                ApplicationExitInfo.REASON_SIGNALED -> R.string.tv_exit_signal
                else -> return null
            }
            val message = context.getString(R.string.tv_exit_message, context.getString(reason),
                Build.MODEL, Build.VERSION.RELEASE, last.reason, last.status)
            prefs.edit().putLong("seen", last.timestamp).apply()
            return message
        } catch (_: RuntimeException) {
            // A vendor may restrict access to exit history. Never block startup.
            return null
        }
    }
}
