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
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** Records GPS speed in the foreground so it keeps going with the screen off. */
class SpeedService : Service(), LocationListener {
    private lateinit var store: SpeedStore
    private lateinit var locationManager: LocationManager
    private val filter = TopSpeedFilter()
    private var lastRefresh = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = SpeedStore(this)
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
        if (!location.hasSpeed()) return
        val speedAccuracy =
            if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond.toDouble() else null
        val result = filter.add(
            timeMs = location.elapsedRealtimeNanos / 1_000_000,
            speed = location.speed.toDouble(),
            accuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            speedAccuracy = speedAccuracy,
        ) ?: return

        current = result.current.toFloat()
        lastFixAt = SystemClock.elapsedRealtime()
        val newTop = result.confirmed?.let { store.record(it.toFloat()) } ?: false
        if (newTop || lastFixAt - lastRefresh >= REFRESH_MS) refresh()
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
