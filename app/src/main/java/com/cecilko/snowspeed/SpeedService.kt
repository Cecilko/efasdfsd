package com.cecilko.snowspeed

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/** Records GPS speed in the foreground so it keeps going with the screen off. */
class SpeedService : Service(), LocationListener {
    private lateinit var store: SpeedStore
    private lateinit var locationManager: LocationManager
    private val filter = TopSpeedFilter()
    private lateinit var log: RecordingLog
    private lateinit var diagnostics: Diagnostics
    private val satelliteCounter = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            diagnostics.satellites((0 until status.satelliteCount).count { status.usedInFix(it) }, status.satelliteCount)
        }
    }
    private val saveDiagnostics = object : Runnable {
        override fun run() {
            diagnostics.flush()
            handler.postDelayed(this, DIAGNOSTICS_MS)
        }
    }
    private lateinit var wakeLock: PowerManager.WakeLock
    private var lastRefresh = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val saveLog = object : Runnable {
        override fun run() {
            log.save(System.currentTimeMillis())
            handler.postDelayed(this, SAVE_LOG_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = SpeedStore(this)
        log = RecordingLog(this)
        diagnostics = Diagnostics(this)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SnowSpeed:recording")
        wakeLock.setReferenceCounted(false)
        locationManager = getSystemService(LocationManager::class.java)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isRunning) return START_STICKY
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper()
            )
            locationManager.registerGnssStatusCallback(satelliteCounter, handler)
        } catch (e: SecurityException) { // Location permission was revoked.
            return giveUp(e)
        } catch (e: IllegalStateException) { // Android restarted us while we can't run in the foreground.
            return giveUp(e)
        } catch (e: IllegalArgumentException) { // This device has no GPS.
            return giveUp(e)
        }
        isRunning = true
        // Without this the phone may sleep in a pocket and stop delivering GPS readings.
        wakeLock.acquire(MAX_RECORDING_MS)
        // Android restarts a killed service with a null intent.
        log.begin(System.currentTimeMillis(), resumed = intent == null)
        handler.postDelayed(saveLog, SAVE_LOG_MS)
        diagnostics.begin(resumed = intent == null)
        handler.postDelayed(saveDiagnostics, DIAGNOSTICS_MS)
        gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        SpeedWidget.refresh(this)
        return START_STICKY
    }

    private fun giveUp(cause: Exception): Int {
        Log.w("SpeedService", "Cannot record", cause)
        diagnostics.event("COULD NOT RECORD: $cause")
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onLocationChanged(location: Location) {
        val speed = if (location.hasSpeed()) location.speed else null
        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        val speedAccuracy =
            if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond.toDouble() else null
        val rejection = if (speed == null) {
            "no speed"
        } else {
            filter.rejection(speed.toDouble(), accuracy?.toDouble(), speedAccuracy)
        }
        val result = if (speed == null) {
            null
        } else {
            filter.add(
                location.elapsedRealtimeNanos / 1_000_000, speed.toDouble(), accuracy?.toDouble(), speedAccuracy
            )
        }
        log.reading(System.currentTimeMillis(), accepted = result != null)
        diagnostics.reading(speed, accuracy, rejection, result?.confirmed?.toFloat())
        if (result == null) return

        current = result.current.toFloat()
        lastFixAt = SystemClock.elapsedRealtime()
        val newTop = result.confirmed?.let { store.record(it.toFloat()) } ?: false
        if (newTop || lastFixAt - lastRefresh >= REFRESH_MS) refresh()
    }

    override fun onProviderEnabled(provider: String) {
        gpsEnabled = true
        diagnostics.event("LOCATION TURNED ON")
        refresh()
    }

    override fun onProviderDisabled(provider: String) {
        gpsEnabled = false
        diagnostics.event("LOCATION TURNED OFF")
        refresh()
    }

    // Called by Android 9 and older, where the interface has no default implementation.
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onDestroy() {
        locationManager.removeUpdates(this)
        locationManager.unregisterGnssStatusCallback(satelliteCounter)
        handler.removeCallbacks(saveLog)
        handler.removeCallbacks(saveDiagnostics)
        if (isRunning) {
            log.end(System.currentTimeMillis())
            diagnostics.flush()
            diagnostics.event("STOP")
        }
        if (wakeLock.isHeld) wakeLock.release()
        isRunning = false
        lastFixAt = 0L
        SpeedWidget.refresh(this)
        super.onDestroy()
    }

    private fun refresh() {
        lastRefresh = SystemClock.elapsedRealtime()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        SpeedWidget.refresh(this)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = Notification.Action.Builder(
            null, getString(R.string.stop), SpeedWidget.stopIntent(this)
        ).build()
        val text = if (gpsEnabled) {
            getString(R.string.notification_text, store.precise(store.today), store.unit)
        } else {
            getString(R.string.status_gps_off)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val DIAGNOSTICS_MS = 60_000L
        private const val SAVE_LOG_MS = 10_000L
        private const val MAX_RECORDING_MS = 12 * 60 * 60 * 1000L
        private const val REFRESH_MS = 2_000L
        private const val FIX_TIMEOUT_MS = 5_000L

        // All touched on the main thread only.
        var isRunning = false
            private set
        var gpsEnabled = true
            private set
        private var current = 0f
        private var lastFixAt = 0L

        /** Current speed in m/s, or null when not recording or without a recent GPS fix. */
        fun currentSpeed(): Float? = current.takeIf {
            isRunning && lastFixAt > 0 && SystemClock.elapsedRealtime() - lastFixAt < FIX_TIMEOUT_MS
        }

        fun hasPermission(context: Context) =
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SpeedService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SpeedService::class.java))
        }
    }
}
