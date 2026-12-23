package com.cecilko.snowspeed

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A text log of past recordings, one line per minute, kept on the phone until the user shares it.
 * It never contains positions.
 */
class Diagnostics(context: Context) {
    private val app = context.applicationContext
    private val file = File(app.filesDir, "diagnostics.txt")
    private val power = app.getSystemService(PowerManager::class.java)

    private var readings = 0
    private val rejected = sortedMapOf<String, Int>()
    private var bestAccuracy: Float? = null
    private var worstAccuracy: Float? = null
    private var topRaw = 0f
    private var topSaved = 0f
    private var satellitesUsed = 0
    private var satellitesSeen = 0

    fun begin(resumed: Boolean) {
        trim()
        if (!resumed) write("")
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName
        write(
            "${if (resumed) "RESTARTED BY ANDROID" else "START"} app $version, ${Build.MANUFACTURER} ${Build.MODEL}, " +
                "Android ${Build.VERSION.RELEASE}, battery unrestricted=${power.isIgnoringBatteryOptimizations(app.packageName)}"
        )
    }

    fun event(text: String) = write(text)

    /** [rejection] is why the reading was ignored, or null if it was used. */
    fun reading(speed: Float?, accuracy: Float?, rejection: String?, saved: Float?) {
        readings++
        if (rejection != null) rejected.merge(rejection, 1, Int::plus)
        if (accuracy != null) {
            bestAccuracy = minOf(accuracy, bestAccuracy ?: accuracy)
            worstAccuracy = maxOf(accuracy, worstAccuracy ?: accuracy)
        }
        if (speed != null) topRaw = maxOf(topRaw, speed)
        if (saved != null) topSaved = maxOf(topSaved, saved)
    }

    fun satellites(used: Int, seen: Int) {
        satellitesUsed = maxOf(satellitesUsed, used)
        satellitesSeen = maxOf(satellitesSeen, seen)
    }

    /** Writes a line covering everything since the previous one. */
    fun flush() {
        val accuracy = bestAccuracy?.let { String.format(Locale.US, "%.0f-%.0fm", it, worstAccuracy) } ?: "none"
        val locationMode = if (Build.VERSION.SDK_INT >= 28) power.locationPowerSaveMode.toString() else "?"
        write(
            String.format(
                Locale.US,
                "readings=%d ignored=%s accuracy=%s satellites=%d/%d raw=%.1f confirmed=%.1f km/h screen=%s doze=%s saver=%s/%s",
                readings, if (rejected.isEmpty()) "0" else rejected.toString(), accuracy,
                satellitesUsed, satellitesSeen, topRaw * 3.6f, topSaved * 3.6f,
                if (power.isInteractive) "on" else "off", power.isDeviceIdleMode, power.isPowerSaveMode, locationMode
            )
        )
        readings = 0
        rejected.clear()
        bestAccuracy = null
        worstAccuracy = null
        topRaw = 0f
        topSaved = 0f
        satellitesUsed = 0
        satellitesSeen = 0
    }

    fun text(): String? = try {
        if (file.exists()) file.readText().takeLast(MAX_CHARS).trim().ifEmpty { null } else null
    } catch (e: IOException) {
        Log.w("Diagnostics", "Cannot read log", e)
        null
    }

    private fun trim() {
        if (file.length() > 2 * MAX_CHARS) text()?.let { file.writeText(it + "\n") }
    }

    private fun write(line: String) {
        // A full disk must not interrupt the recording itself.
        try {
            file.appendText(if (line.isEmpty()) "\n" else LocalDateTime.now().format(TIME) + "  " + line + "\n")
        } catch (e: IOException) {
            Log.w("Diagnostics", "Cannot write log", e)
        }
    }

    private companion object {
        const val MAX_CHARS = 100_000 // Safely below what Android can share as text.
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
