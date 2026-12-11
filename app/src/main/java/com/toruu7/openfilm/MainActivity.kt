package com.toruu7.openfilm

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.toruu7.openfilm.ui.CameraScreen
import com.toruu7.openfilm.ui.CameraViewModel
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmTheme
import kotlin.math.atan2

class MainActivity : ComponentActivity(), SensorEventListener {
    private val viewModel: CameraViewModel by viewModels()
    private val hasCameraPermission = mutableStateOf(false)
    private var savedBrightness: Float = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var brightnessBoosted = false
    private var orientationListener: OrientationEventListener? = null
    private var sensorManager: SensorManager? = null
    private var gravitySensor: Sensor? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        hasCameraPermission.value = granted
        if (granted) {
            viewModel.initializeCameraHardware()
            viewModel.refreshSavedRoll()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        applyHighRefreshRate()

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation != ORIENTATION_UNKNOWN) {
                    viewModel.updateDeviceRotation(orientation)
                }
            }
        }

        val cameraOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasCameraPermission.value = cameraOk
        if (cameraOk) {
            viewModel.initializeCameraHardware()
            viewModel.refreshSavedRoll()
        } else {
            requestRequiredPermissions()
        }

        setContent {
            OpenFilmTheme {
                if (hasCameraPermission.value) {
                    CameraScreen(
                        viewModel = viewModel,
                        onFrontFlashBrightness = ::setFrontFlashBrightness
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(OpenFilmColors.PureBlack)
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Camera permission required",
                            style = MaterialTheme.typography.titleLarge,
                            color = OpenFilmColors.Ivory
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Bromide captures photos locally and never uploads images.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = OpenFilmColors.EngravedSilver
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(
                            onClick = ::requestRequiredPermissions,
                            colors = ButtonDefaults.buttonColors(containerColor = OpenFilmColors.MeterAmber)
                        ) {
                            Text("Allow Camera", color = OpenFilmColors.PureBlack)
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Jobs recovered while the app was in the background start developing again once we are visible
        (application as OpenFilmApp).renderQueue.ensureServiceForPendingJobs()
    }

    override fun onResume() {
        super.onResume()
        applyHighRefreshRate()
        orientationListener?.enable()
        gravitySensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }
        if (hasCameraPermission.value) {
            viewModel.onActivityResumed()
            viewModel.refreshSavedRoll()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyHighRefreshRate()
        }
    }

    /**
     * Requests the display's native highest refresh-rate mode (e.g. 120 Hz on LTPO panels)
     * and disables Android 15+ power-savings frame-rate throttling so UI animations, dials,
     * Film Roll swiping, and Darkroom editing run at true 120 Hz.
     */
    private fun applyHighRefreshRate() {
        runCatching {
            val activeDisplay = display ?: return
            val currentMode = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter { it.physicalWidth == currentMode.physicalWidth && it.physicalHeight == currentMode.physicalHeight }
                .maxByOrNull { it.refreshRate }
                ?: currentMode

            val lp = window.attributes
            if (lp.preferredDisplayModeId != bestMode.modeId || lp.preferredRefreshRate != bestMode.refreshRate) {
                lp.preferredDisplayModeId = bestMode.modeId
                lp.preferredRefreshRate = bestMode.refreshRate
                window.attributes = lp
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                window.frameRateBoostOnTouchEnabled = true
                window.isFrameRatePowerSavingsBalanced = false
                window.decorView.requestedFrameRate = bestMode.refreshRate
                window.decorView.post {
                    runCatching { window.decorView.requestedFrameRate = bestMode.refreshRate }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        orientationListener?.disable()
        sensorManager?.unregisterListener(this)
        setFrontFlashBrightness(false)
        viewModel.onActivityPaused()
    }

    override fun onDestroy() {
        super.onDestroy()
        setFrontFlashBrightness(false)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.size < 2) return
        val gx = event.values[0]
        val gy = event.values[1]
        // Horizon roll angle in degrees relative to vertical portrait holding
        val rollDeg = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        viewModel.updateHorizonRoll(rollDeg)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (hasCameraPermission.value &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        ) {
            // Holding the key auto-repeats onKeyDown: only the initial press is a shutter press
            if (event?.repeatCount == 0) {
                viewModel.capturePhoto(::setFrontFlashBrightness)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setFrontFlashBrightness(boost: Boolean) {
        runOnUiThread {
            // Boost/restore must stay paired: a second boost would save 1.0 as the "original"
            // brightness and leave the screen stuck at full brightness after the selfie flash.
            if (boost == brightnessBoosted) return@runOnUiThread
            brightnessBoosted = boost
            val lp = window.attributes
            if (boost) {
                savedBrightness = lp.screenBrightness
                lp.screenBrightness = 1.0f
            } else {
                lp.screenBrightness = savedBrightness
            }
            window.attributes = lp
        }
    }

    private fun requestRequiredPermissions() {
        val perms = buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.READ_MEDIA_IMAGES)
            } else {
                // Android 11/12: needed to list Bromide photos saved before a reinstall
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
        permissionLauncher.launch(perms)
    }
}
