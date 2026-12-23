package com.cecilko.snowspeed

import android.content.Context
import android.text.format.DateFormat
import java.util.Date

/** What happened during the last recording, so a failed one can be explained afterwards. */
class RecordingLog(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("lastRecording", Context.MODE_PRIVATE)

    private var start = prefs.getLong("start", 0L)
    private var lastAlive = prefs.getLong("lastAlive", 0L)
    private var readings = prefs.getInt("readings", 0)
    private var used = prefs.getInt("used", 0)
    private var longestGapMs = prefs.getLong("longestGapMs", 0L)
    private var interrupted = prefs.getBoolean("interrupted", false)
    private var finished = prefs.getBoolean("finished", true)
    private var lastReadingAt = 0L

    /** [resumed] means Android killed the recording and has now restarted it. */
    fun begin(nowMs: Long, resumed: Boolean) {
        if (resumed && start > 0L) {
            longestGapMs = maxOf(longestGapMs, nowMs - lastAlive)
            interrupted = true
        } else {
            start = nowMs
            readings = 0
            used = 0
            longestGapMs = 0L
            interrupted = false
        }
        lastReadingAt = nowMs
        finished = false
        save(nowMs)
    }

    fun reading(nowMs: Long, accepted: Boolean) {
        readings++
        if (accepted) used++
        longestGapMs = maxOf(longestGapMs, nowMs - lastReadingAt)
        lastReadingAt = nowMs
    }

    fun end(nowMs: Long) {
        longestGapMs = maxOf(longestGapMs, nowMs - lastReadingAt)
        finished = true
        save(nowMs)
    }

    fun save(nowMs: Long) {
        lastAlive = nowMs
        prefs.edit()
            .putLong("start", start).putLong("lastAlive", lastAlive)
            .putInt("readings", readings).putInt("used", used)
            .putLong("longestGapMs", longestGapMs)
            .putBoolean("interrupted", interrupted).putBoolean("finished", finished)
            .apply()
    }

    /** Only meaningful while nothing is recording. */
    fun summary(): String? {
        if (start == 0L) return null
        val time = DateFormat.getTimeFormat(app)
        val text = app.getString(
            R.string.log_summary, time.format(Date(start)), time.format(Date(lastAlive)),
            used, readings, longestGapMs / 1000
        )
        return if (interrupted || !finished) text + "\n" + app.getString(R.string.log_interrupted) else text
    }
}
