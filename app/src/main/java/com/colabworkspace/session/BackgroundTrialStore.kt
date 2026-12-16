package com.colabworkspace.session

import android.content.Context
import java.time.Instant

data class TrialRecord(
    val startedAt: Instant,
    val targetMinutes: Int,
    val endedAt: Instant?,
)

/**
 * Local-only record of a user-run background feasibility trial.
 *
 * This is not a status source and cannot prove that a notebook kept running.
 * It gives the tester a durable start/end timeline to compare with independent
 * notebook checkpoints and the redacted lifecycle log.
 */
class BackgroundTrialStore(context: Context) {
    private val prefs = context.getSharedPreferences("background_trials", Context.MODE_PRIVATE)

    fun start(targetMinutes: Int): TrialRecord {
        val startedAt = Instant.now()
        prefs.edit()
            .putLong(KEY_START, startedAt.toEpochMilli())
            .putInt(KEY_TARGET, targetMinutes)
            .remove(KEY_END)
            .apply()
        return TrialRecord(startedAt, targetMinutes, null)
    }

    fun current(): TrialRecord? {
        val start = prefs.getLong(KEY_START, 0L)
        if (start <= 0L) return null
        val target = prefs.getInt(KEY_TARGET, 0)
        val end = prefs.getLong(KEY_END, 0L).takeIf { it > 0L }?.let(Instant::ofEpochMilli)
        return TrialRecord(Instant.ofEpochMilli(start), target, end)
    }

    fun end(): TrialRecord? {
        val current = current() ?: return null
        if (current.endedAt != null) return current
        val endedAt = Instant.now()
        prefs.edit().putLong(KEY_END, endedAt.toEpochMilli()).apply()
        return current.copy(endedAt = endedAt)
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val KEY_START = "start"
        const val KEY_TARGET = "target_minutes"
        const val KEY_END = "end"
    }
}
