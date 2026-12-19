package com.fluorescente.tomomix.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
internal fun PixPads(controller: TamaController, pad: ButtonPadSize, enabled: Boolean) {
    val haptic = LocalHapticFeedback.current
    var contact by remember { mutableIntStateOf(-1) }
    Box(contentAlignment = Alignment.Center) {
        // Retain the normal A/B/C semantics for TalkBack.
        ButtonPad(enabled, { controller.pixGesture(1 shl it) }, {}, size = pad)
        if (enabled) Box(Modifier.matchParentSize().pointerInput(controller) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                var origin = down.position.x
                var slid = false
                val width = size.width.toFloat()
                fun index(x: Float) = (x * 3 / width).toInt().coerceIn(0, 2)
                contact = index(origin)
                if (Settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        val x = change.position.x
                        val dx = x - origin
                        contact = index(x)
                        if (abs(dx) >= width * 0.42f) {
                            controller.pixGesture(if (dx > 0) 5 else 6)
                            origin = x
                            slid = true
                        }
                        if (!change.pressed) {
                            if (!slid && abs(dx) < width * 0.20f &&
                                change.position.y in -20.dp.toPx()..(size.height + 20.dp.toPx())) {
                                controller.pixGesture(1 shl index(origin))
                            }
                            break
                        }
                    }
                } finally { contact = -1 }
            }
        })
        if (contact >= 0) Box(Modifier.offset(x = (pad.button + pad.spacing) * (contact - 1))
            .size(pad.button).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.13f), CircleShape))
    }
}

@Composable
internal fun PixShutter(controller: TamaController, enabled: Boolean) {
    val context = LocalContext.current
    var sensor by remember(controller) { mutableStateOf(false) }
    var live by remember(controller) { mutableStateOf(false) }
    var front by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(enabled, controller) {
        while (enabled) {
            sensor = NativeEngine.nPixCameraActive()
            if (!sensor) live = false
            delay(90)
        }
        sensor = false
        live = false
    }
    fun unavailable() {
        live = false
        Toast.makeText(context, R.string.pix_fallback, Toast.LENGTH_SHORT).show()
    }
    var refused by remember(controller) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it && sensor && enabled) live = true else if (!it) { refused = true; unavailable() }
    }
    // The game's camera shows the phone's camera live; the simulated colors
    // are only the fallback when the camera can't be used. Same as iOS.
    LaunchedEffect(sensor, enabled) {
        if (sensor && enabled && !live && !refused) {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) live = true
            else permission.launch(Manifest.permission.CAMERA)
        }
    }
    if (sensor && live && enabled) {
        LifecycleResumeEffect(controller, front) {
            val camera = PixCamera(context) { unavailable() }
            camera.start(front)
            onPauseOrDispose { camera.stop() }
        }
    }
    Row(Modifier.height(52.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        // Keeps the shutter centered against the switch button.
        if (sensor) Spacer(Modifier.size(48.dp))
        FilledTonalIconButton(onClick = { controller.pixGesture(8) }, enabled = enabled,
            modifier = Modifier.width(84.dp), colors = glassIconColors()) {
            Icon(Icons.Rounded.PhotoCamera, context.getString(R.string.pix_shutter))
        }
        if (sensor) IconButton(onClick = { front = !front }, enabled = live) {
            Icon(Icons.Rounded.Cameraswitch, context.getString(R.string.pix_switch))
        }
    }
}

/** An opt-in preview stream. No audio, files or photo-library access. */
private class PixCamera(private val context: Context, private val unavailable: () -> Unit) {
    private val thread = HandlerThread("PixCamera").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(android.os.Looper.getMainLooper())
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    @Volatile private var stopped = false

    private fun failed() {
        main.post { if (!stopped) unavailable() }
    }

    @SuppressLint("MissingPermission")
    fun start(front: Boolean) {
        handler.post {
            if (stopped) return@post
            runCatching {
                val manager = context.getSystemService(CameraManager::class.java)
                val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
                val id = manager.cameraIdList.first {
                    manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == facing
                }
                val info = manager.getCameraCharacteristics(id)
                val sizes = info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!
                    .getOutputSizes(ImageFormat.YUV_420_888)
                val size = sizes.minBy { abs(it.width - 640) + abs(it.height - 480) }
                val w = size.width
                val h = size.height
                val sensor = info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0
                @Suppress("DEPRECATION")
                val display = context.getSystemService(WindowManager::class.java).defaultDisplay.rotation * 90
                val rotation = (sensor + (if (front) display else -display) + 360) % 360
                val nv21 = ByteArray(w * h * 3 / 2)
                val stream = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3)
                reader = stream
                stream.setOnImageAvailableListener({ source ->
                    if (stopped) return@setOnImageAvailableListener
                    source.acquireLatestImage()?.use { image ->
                        image.planes.forEachIndexed { planeIndex, plane ->
                            val buffer = plane.buffer
                            val base = buffer.position()
                            val chroma = planeIndex != 0
                            val rows = if (chroma) h / 2 else h
                            val cols = if (chroma) w / 2 else w
                            val stride = plane.pixelStride
                            for (row in 0 until rows) {
                                val offset = base + row * plane.rowStride
                                if (!chroma && stride == 1) {
                                    buffer.position(offset)
                                    buffer.get(nv21, row * w, w)
                                } else {
                                    val target = row * w + if (chroma) w * h + (2 - planeIndex) else 0
                                    for (col in 0 until cols)
                                        nv21[target + col * (if (chroma) 2 else 1)] = buffer.get(offset + col * stride)
                                }
                            }
                        }
                        if (!stopped) NativeEngine.nPixCamera(nv21, w, h, rotation, front)
                    }
                }, handler)
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (stopped) { camera.close(); return }
                        device = camera
                        runCatching {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(listOf(stream.surface), object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (stopped) { session.close(); return }
                                    runCatching {
                                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                        request.addTarget(stream.surface)
                                        session.setRepeatingRequest(request.build(), null, handler)
                                    }.onFailure { failed() }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) = failed()
                            }, handler)
                        }.onFailure { failed() }
                    }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); failed() }
                    override fun onError(camera: CameraDevice, error: Int) { camera.close(); failed() }
                }, handler)
            }.onFailure { failed() }
        }
    }

    fun stop() {
        stopped = true
        handler.post {
            device?.close()
            reader?.close()
            NativeEngine.nPixCamera(null, 0, 0, 0, false)
            thread.quitSafely()
        }
    }
}
