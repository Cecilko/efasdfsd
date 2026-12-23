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
        gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        SpeedWidget.refresh(this)
        return START_STICKY
    }

    private fun giveUp(cause: Exception): Int {
        Log.w("SpeedService", "Cannot record", cause)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onLocationChanged(location: Location) {
        val result = if (location.hasSpeed()) check(location) else null
        log.reading(System.currentTimeMillis(), accepted = result != null)
        if (result == null) return

        current = result.current.toFloat()
        lastFixAt = SystemClock.elapsedRealtime()
        val newTop = result.confirmed?.let { store.record(it.toFloat()) } ?: false
        if (newTop || lastFixAt - lastRefresh >= REFRESH_MS) refresh()
    }

    private fun check(location: Location): TopSpeedFilter.Result? {
        val speedAccuracy =
            if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond.toDouble() else null
        return filter.add(
            timeMs = location.elapsedRealtimeNanos / 1_000_000,
            speed = location.speed.toDouble(),
            accuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            speedAccuracy = speedAccuracy,
        )
    }

    override fun onProviderEnabled(provider: String) {
        gpsEnabled = true
        refresh()
    }

    override fun onProviderDisabled(provider: String) {
        gpsEnabled = false
        refresh()
    }

    // Called by Android 9 and older, where the interface has no default implementation.
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onDestroy() {
        locationManager.removeUpdates(this)
        handler.removeCallbacks(saveLog)
        if (isRunning) log.end(System.currentTimeMillis())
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
