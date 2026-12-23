package com.cecilko.snowspeed

import android.content.Context
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Saved top speeds and the unit preference. Speeds are stored in m/s. */
class SpeedStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("speeds", Context.MODE_PRIVATE)

    val best: Float get() = prefs.getFloat("best", 0f)
    val bestDate: LocalDate? get() = prefs.getString("bestDate", null)?.let(LocalDate::parse)
    val today: Float
        get() = if (prefs.getString("day", null) == LocalDate.now().toString()) prefs.getFloat("dayTop", 0f) else 0f

    var useMph: Boolean
        get() = prefs.getBoolean("mph", false)
        set(value) = prefs.edit().putBoolean("mph", value).apply()

    val unit: String get() = if (useMph) "mph" else "km/h"

    /** Returns true if [speed] beat today's or the all-time top. */
    fun record(speed: Float): Boolean {
        if (speed <= today) return false
        val day = LocalDate.now().toString()
        val edit = prefs.edit().putString("day", day).putFloat("dayTop", speed)
        if (speed > best) edit.putFloat("best", speed).putString("bestDate", day)
        edit.apply()
        return true
    }

    fun reset() = prefs.edit().remove("best").remove("bestDate").remove("day").remove("dayTop").apply()

    fun whole(speed: Float): String = String.format(Locale.getDefault(), "%.0f", convert(speed))

    fun precise(speed: Float): String =
        if (speed <= 0f) "–" else String.format(Locale.getDefault(), "%.1f", convert(speed))

    fun bestDateText(): String? =
        bestDate?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

    private fun convert(speed: Float) = speed * if (useMph) 2.236936f else 3.6f
}
