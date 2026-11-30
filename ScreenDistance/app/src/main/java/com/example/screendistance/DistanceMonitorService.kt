package com.example.screendistance

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.util.SizeF
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.roundToInt

class DistanceMonitorService : LifecycleService(), SensorEventListener {

    companion object {
        const val ACTION_RELOAD = "com.example.screendistance.RELOAD"
        const val ACTION_DISTANCE = "com.example.screendistance.DISTANCE"
        const val EXTRA_CM = "cm"

        private const val CHANNEL_ID = "monitor"
        private const val NOTIF_ID = 1

        private const val IPD_MM = 63f
        private const val FACE_WIDTH_MM = 140f

        private const val HYSTERESIS_CM = 4f
        private const val TRIGGER_FRAMES = 5
        private const val COOLDOWN_MS = 8000L
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var popup: PopupManager
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var detector: FaceDetector? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var sensorManager: SensorManager? = null
    private var proximitySensor: Sensor? = null
    private var proximityMaxRange = 5f

    private var running = false
    private var smoothedMm = -1f
    private var belowCount = 0
    private var lastPopup = 0L
    private var notifTick = 0

    private var focalMm = 3.5f
    private var sensorW = 4.0f
    private var sensorH = 3.0f

    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Prefs.KEY_THRESHOLD_CM || key == Prefs.KEY_CALIB ||
                key == Prefs.KEY_MODE || key == Prefs.KEY_HUD
            ) {
                popup.setHudVisible(Prefs.hud(this))
            }
        }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs.prefs(this)
        popup = PopupManager(this)
        createChannel()
        startForeground(NOTIF_ID, buildNotification(getString(R.string.notif_waiting)))

        detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setMinFaceSize(0.12f)
                .enableTracking()
                .build()
        )

        loadCameraParams()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        startMonitoring()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_RELOAD) {
            stopMonitoring()
            startMonitoring()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopMonitoring()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        detector?.close()
        executor.shutdown()
        super.onDestroy()
    }

    private fun startMonitoring() {
        if (running) return
        running = true
        smoothedMm = -1f
        belowCount = 0
        popup.setHudVisible(Prefs.hud(this))
        if (Prefs.mode(this) == Prefs.MODE_PROXIMITY) startProximity() else startCamera()
    }

    private fun stopMonitoring() {
        running = false
        smoothedMm = -1f
        belowCount = 0
        stopCamera()
        stopProximity()
        popup.release()
        updateNotification(getString(R.string.notif_waiting))
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindAnalysis()
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindAnalysis() {
        val provider = cameraProvider ?: return
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageFormat.YUV_420_888)
            .build()

        analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }

        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
        } catch (_: Exception) {
            updateNotification(getString(R.string.notif_camera_error))
        }
    }

    private fun stopCamera() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
    }

    @androidx.camera.core.ExperimentalGetImage
    private fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null) {
            proxy.close()
            return
        }
        val w = proxy.width
        val h = proxy.height
        val rot = proxy.imageInfo.rotationDegrees
        val input = InputImage.fromMediaImage(media, rot)

        detector?.process(input)
            ?.addOnSuccessListener { faces -> handleFaces(faces, w, h, rot) }
            ?.addOnCompleteListener { proxy.close() }
    }

    private fun handleFaces(faces: List<Face>, w: Int, h: Int, rot: Int) {
        if (faces.isEmpty()) {
            belowCount = 0
            return
        }
        val face = faces.maxByOrNull {
            it.boundingBox.width().toLong() * it.boundingBox.height()
        } ?: return

        var mm = -1f

        val left = face.getLandmark(FaceLandmark.LEFT_EYE)
        val right = face.getLandmark(FaceLandmark.RIGHT_EYE)
        if (left != null && right != null) {
            val d = hypot(
                (left.position.x - right.position.x).toDouble(),
                (left.position.y - right.position.y).toDouble()
            ).toFloat()
            if (d > 4f) mm = distanceMm(d, w, h, rot, IPD_MM)
        }

        if (mm < 0f) {
            mm = distanceMm(face.boundingBox.width().toFloat(), w, h, rot, FACE_WIDTH_MM)
        }

        if (mm <= 0f || mm > 2500f) return

        mm *= Prefs.calib(this)
        smoothedMm =
            if (smoothedMm < 0f) mm else smoothedMm * 0.7f + mm * 0.3f

        onDistance(smoothedMm / 10f)
    }

    private fun distanceMm(
        sizePx: Float,
        frameW: Int,
        frameH: Int,
        rotation: Int,
        realMm: Float
    ): Float {
        if (sizePx <= 1f) return -1f
        val focalPx = if (rotation == 90 || rotation == 270) {
            focalMm * frameH / sensorH
        } else {
            focalMm * frameW / sensorW
        }
        return focalPx * realMm / sizePx
    }

    private fun loadCameraParams() {
        try {
            val cm = getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it)
                    .get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_FRONT
            } ?: return
            val c = cm.getCameraCharacteristics(id)
            focalMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.firstOrNull() ?: focalMm
            val physical: SizeF? = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (physical != null && physical.width > 0f && physical.height > 0f) {
                sensorW = physical.width
                sensorH = physical.height
            }
        } catch (_: Exception) {
        }
    }

    private fun startProximity() {
        val sm = getSystemService(SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        if (sensor == null) {
            updateNotification(getString(R.string.notif_no_proximity))
            return
        }
        sensorManager = sm
        proximitySensor = sensor
        proximityMaxRange = sensor.maximumRange.takeIf { it > 0f } ?: 5f
        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun stopProximity() {
        sensorManager?.unregisterListener(this)
        sensorManager = null
        proximitySensor = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_PROXIMITY) return
        val v = event.values.firstOrNull() ?: return
        val near = v <= 1f || v < proximityMaxRange * 0.6f
        onDistance(if (near) 1f else 999f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun onDistance(cm: Float) {
        val i = Intent(ACTION_DISTANCE).setPackage(packageName)
            .putExtra(EXTRA_CM, cm)
        sendBroadcast(i)

        popup.updateHud(cm)
        notifTick++
        if (notifTick % 10 == 0) updateNotification(getString(R.string.notif_distance, cm.roundToInt()))

        val threshold = Prefs.thresholdCm(this)

        if (cm < threshold) {
            belowCount++
        } else if (cm > threshold + HYSTERESIS_CM) {
            belowCount = 0
            popup.hidePopup()
        }

        if (belowCount >= TRIGGER_FRAMES) {
            belowCount = 0
            val now = SystemClock.elapsedRealtime()
            if (now - lastPopup > COOLDOWN_MS) {
                lastPopup = now
                popup.showPopup(cm)
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            ch.setShowBadge(false)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_distance)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(text: String) {
        handler.post {
            try {
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIF_ID, buildNotification(text))
            } catch (_: Exception) {
            }
        }
    }
}