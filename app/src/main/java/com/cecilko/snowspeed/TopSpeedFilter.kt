package com.cecilko.snowspeed

/**
 * Decides which GPS readings can be trusted. A single bad fix can report an absurd speed, so a
 * reading only counts towards the top speed once a neighbouring reading backs it up.
 */
class TopSpeedFilter {
    /** [current] is the speed to display; [confirmed] is safe to save as a top speed, if any. */
    data class Result(val current: Double, val confirmed: Double?)

    private var lastSpeed = 0.0
    private var lastTimeMs: Long? = null

    /** Speeds are in m/s, accuracies in metres and m/s. Returns null if the reading is unusable. */
    fun add(timeMs: Long, speed: Double, accuracy: Double?, speedAccuracy: Double?): Result? {
        if (rejection(speed, accuracy, speedAccuracy) != null) return null

        val gap = lastTimeMs?.let { timeMs - it }
        val confirmed = if (gap != null && gap in 1..MAX_GAP_MS) {
            minOf(speed, lastSpeed).takeIf { it >= MIN_SPEED }
        } else {
            null
        }
        lastSpeed = speed
        lastTimeMs = timeMs
        return Result(if (speed < MIN_SPEED) 0.0 else speed, confirmed)
    }

    /** Why a reading can't be used, or null if it can. */
    fun rejection(speed: Double, accuracy: Double?, speedAccuracy: Double?): String? = when {
        speed !in 0.0..MAX_SPEED -> "impossible speed"
        accuracy == null -> "no accuracy"
        accuracy > (if (speedAccuracy == null) MAX_ACCURACY else MAX_ACCURACY_WITH_SPEED_ACCURACY) -> "weak position"
        speedAccuracy != null && speedAccuracy > MAX_SPEED_ACCURACY -> "weak speed"
        else -> null
    }

    companion object {
        const val MAX_SPEED = 70.0 // 252 km/h, about the snowboard/ski world record
        const val MIN_SPEED = 0.7 // GPS drift while standing still
        // GPS measures speed separately from position, so a vague position (phone in a pocket) is
        // fine as long as the phone vouches for the speed itself.
        const val MAX_ACCURACY = 50.0
        const val MAX_ACCURACY_WITH_SPEED_ACCURACY = 100.0
        const val MAX_SPEED_ACCURACY = 4.0
        const val MAX_GAP_MS = 10_000L
    }
}
