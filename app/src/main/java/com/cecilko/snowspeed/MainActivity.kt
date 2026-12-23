package com.cecilko.snowspeed

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var store: SpeedStore
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SpeedStore(this)
        setContentView(R.layout.activity_main)
        keepClearOfSystemBars(findViewById(R.id.root))

        findViewById<View>(R.id.toggle).setOnClickListener {
            if (SpeedService.isRunning) SpeedService.stop(this) else startRecording()
        }
        findViewById<View>(R.id.unit_toggle).setOnClickListener {
            store.useMph = !store.useMph
            render()
            SpeedWidget.refresh(this)
        }
        findViewById<View>(R.id.battery).setOnClickListener { fixBattery() }
        findViewById<View>(R.id.share).setOnClickListener { shareDiagnostics() }
        findViewById<View>(R.id.reset).setOnClickListener { confirmReset() }

        if (savedInstanceState == null) handleStart(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStart(intent)
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun handleStart(intent: Intent) {
        // Reopening from the recents list replays the old intent; that must not start recording.
        val replayed = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (intent.action == ACTION_START && !replayed && !SpeedService.isRunning) startRecording()
    }

    private fun startRecording() {
        if (SpeedService.hasPermission(this)) {
            SpeedService.start(this)
            return
        }
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(permissions.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != REQUEST_PERMISSIONS || results.isEmpty()) return
        if (SpeedService.hasPermission(this)) {
            SpeedService.start(this)
        } else {
            AlertDialog.Builder(this)
                .setTitle(R.string.permission_title)
                .setMessage(R.string.permission_message)
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    )
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private val power get() = getSystemService(PowerManager::class.java)

    // Recording a ride with the screen off is the app's whole purpose, so asking directly is justified.
    @SuppressLint("BatteryLife")
    private fun fixBattery() {
        val intent = if (power.isPowerSaveMode) {
            Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        } else {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null))
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun shareDiagnostics() {
        val text = Diagnostics(this).text()
        if (text == null) {
            Toast.makeText(this, R.string.no_diagnostics, Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, getString(R.string.share_diagnostics)))
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle(R.string.reset_title)
            .setMessage(R.string.reset_message)
            .setPositiveButton(R.string.reset_confirm) { _, _ ->
                store.reset()
                render()
                SpeedWidget.refresh(this)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun render() {
        val running = SpeedService.isRunning
        val speed = SpeedService.currentSpeed()
        text(R.id.speed).text = if (speed != null) store.whole(speed) else if (running) "–" else "0"
        text(R.id.speed_unit).text = store.unit
        text(R.id.status).setText(
            when {
                !running -> R.string.status_idle
                !SpeedService.gpsEnabled -> R.string.status_gps_off
                speed == null -> R.string.status_searching
                else -> R.string.status_recording
            }
        )
        text(R.id.last_recording).apply {
            val summary = if (running) null else RecordingLog(this@MainActivity).summary()
            text = summary
            visibility = if (summary == null) View.GONE else View.VISIBLE
        }
        text(R.id.battery).apply {
            val saver = power.isPowerSaveMode
            setText(if (saver) R.string.battery_saver else R.string.battery_optimized)
            val fine = !saver && power.isIgnoringBatteryOptimizations(packageName)
            visibility = if (fine) View.GONE else View.VISIBLE
        }
        text(R.id.best).text = store.precise(store.best)
        text(R.id.best_date).text = store.bestDateText() ?: getString(R.string.no_run_yet)
        text(R.id.today).text = store.precise(store.today)
        text(R.id.unit_toggle).text = getString(if (store.useMph) R.string.use_kmh else R.string.use_mph)
        findViewById<View>(R.id.reset).visibility = if (store.best > 0f) View.VISIBLE else View.INVISIBLE
        findViewById<Button>(R.id.toggle).apply {
            setText(if (running) R.string.stop else R.string.start)
            setBackgroundResource(if (running) R.drawable.button_stop else R.drawable.button_start)
        }
    }

    private fun text(id: Int): TextView = findViewById(id)

    @Suppress("DEPRECATION")
    private fun keepClearOfSystemBars(root: View) {
        val base = root.paddingLeft
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(base + bars.left, base + bars.top, base + bars.right, base + bars.bottom)
            } else {
                view.setPadding(
                    base + insets.systemWindowInsetLeft, base + insets.systemWindowInsetTop,
                    base + insets.systemWindowInsetRight, base + insets.systemWindowInsetBottom
                )
            }
            insets
        }
    }

    companion object {
        const val ACTION_START = "com.cecilko.snowspeed.START"
        private const val REQUEST_PERMISSIONS = 1
    }
}
