package com.example.screendistance

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.screendistance.databinding.ActivityMainBinding
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private var receiver: BroadcastReceiver? = null

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) {
            afterCameraGranted()
        } else {
            b.switchEnable.isChecked = false
            prefs.edit().putBoolean(Prefs.KEY_ENABLED, false).apply()
            toast(getString(R.string.need_camera))
        }
    }

    private val overlayLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { tryStart() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs.prefs(this)

        setupUi()
        loadPrefs()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
    }

    private fun setupUi() {
        b.switchEnable.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Prefs.KEY_ENABLED, checked).apply()
            if (checked) tryStart() else stopMonitor()
            updateOverlayState()
        }

        b.sliderThreshold.max = 70
        b.sliderThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val cm = 10 + progress
                b.tvThreshold.text = getString(R.string.cm_value, cm)
                if (fromUser) prefs.edit().putFloat(Prefs.KEY_THRESHOLD_CM, cm.toFloat()).apply()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        b.sliderCalib.max = 60
        b.sliderCalib.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val factor = 0.70f + progress * 0.01f
                b.tvCalib.text = getString(R.string.calib_value, (factor * 100).roundToInt())
                if (fromUser) prefs.edit().putFloat(Prefs.KEY_CALIB, factor).apply()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        b.radioMode.setOnCheckedChangeListener { _: RadioGroup?, id: Int ->
            val mode = if (id == R.id.radioProximity) Prefs.MODE_PROXIMITY else Prefs.MODE_CAMERA
            prefs.edit().putString(Prefs.KEY_MODE, mode).apply()
            reload()
        }

        b.switchHud.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Prefs.KEY_HUD, checked).apply()
            reload()
        }

        b.btnOverlay.setOnClickListener {
            overlayLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }

        b.btnBattery.setOnClickListener {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun loadPrefs() {
        b.switchEnable.isChecked = Prefs.enabled(this)
        val th = Prefs.thresholdCm(this).roundToInt().coerceIn(10, 80)
        b.sliderThreshold.progress = th - 10
        b.tvThreshold.text = getString(R.string.cm_value, th)

        val calib = Prefs.calib(this).coerceIn(0.70f, 1.30f)
        b.sliderCalib.progress = ((calib - 0.70f) * 100).roundToInt()
        b.tvCalib.text = getString(R.string.calib_value, (calib * 100).roundToInt())

        if (Prefs.mode(this) == Prefs.MODE_PROXIMITY) {
            b.radioProximity.isChecked = true
        } else {
            b.radioCamera.isChecked = true
        }
        b.switchHud.isChecked = Prefs.hud(this)
    }

    private fun tryStart() {
        if (!Prefs.enabled(this)) return

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            overlayLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        startMonitor()
    }

    private fun afterCameraGranted() {
        if (!Settings.canDrawOverlays(this)) {
            overlayLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } else {
            startMonitor()
        }
    }

    private fun startMonitor() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, DistanceMonitorService::class.java)
        )
    }

    private fun stopMonitor() {
        stopService(Intent(this, DistanceMonitorService::class.java))
        b.tvLive.text = getString(R.string.live_idle)
    }

    private fun reload() {
        if (!Prefs.enabled(this)) return
        startService(
            Intent(this, DistanceMonitorService::class.java)
                .setAction(DistanceMonitorService.ACTION_RELOAD)
        )
    }

    private fun updateOverlayState() {
        val ok = Settings.canDrawOverlays(this)
        b.tvOverlayState.text =
            getString(if (ok) R.string.overlay_ok else R.string.overlay_ng)
        b.btnOverlay.isEnabled = !ok
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onStart() {
        super.onStart()
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val cm = i?.getFloatExtra(DistanceMonitorService.EXTRA_CM, -1f) ?: return
                b.tvLive.text = if (cm > 500f) {
                    getString(R.string.live_far)
                } else {
                    getString(R.string.live_value, cm.roundToInt())
                }
            }
        }
        receiver = r
        ContextCompat.registerReceiver(
            this, r,
            IntentFilter(DistanceMonitorService.ACTION_DISTANCE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        receiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        receiver = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updateOverlayState()
        tryStart()
    }
}