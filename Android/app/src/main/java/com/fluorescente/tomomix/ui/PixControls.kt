package com.fluorescente.tomomix.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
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
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

private val PixPadReach = 28.dp

@Composable
internal fun PixPads(controller: TamaController, pad: ButtonPadSize, enabled: Boolean, left: Dp, right: Dp,
                     onTouch: (PointerId) -> Unit = {}) {
    val haptic = LocalHapticFeedback.current
    var contact by remember { mutableIntStateOf(-1) }
    Box(contentAlignment = Alignment.Center) {
        // Retain the normal A/B/C semantics for TalkBack.
        ButtonPad(enabled, { controller.pixGesture(1 shl it) }, {}, size = pad)
        // The pads and a strip around them, across the page (left and right:
        // how far it goes past the row): a swipe that starts anywhere in it is
        // the toy's, never the pager's. Next to the pads, only a whole slide
        // across the row counts. A little above and below, too: three
        // fingertips side by side don't fit in a row one button tall.
        // iOS: PixPadSurface.
        if (enabled) Box(Modifier.matchParentSize().offset(x = (right - left) / 2)
            .requiredSize(pad.width() + left + right, pad.button + PixPadReach * 2).pointerInput(controller, pad, left, right) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // Around the pads too: not the page's empty space.
                onTouch(down.id)
                val reach = PixPadReach.toPx()
                val width = pad.width().toPx()
                fun along(x: Float) = ((x - left.toPx()) / width).coerceIn(0f, 1f)
                val onPads = down.position.y in reach..(size.height - reach) &&
                    down.position.x in left.toPx()..(left.toPx() + width)
                // Where a finger that started next to the pads did, until it slides.
                var outside = if (onPads) -1f else along(down.position.x)
                if (onPads) down.consume()
                // Three fingers down press all three buttons at once, which the Pix
                // asks for to end a playdate.
                var allThree = false
                // The toy's pads follow the finger, as on the real one: it tells
                // taps, slides and holds apart itself (see ios_pix_touch).
                fun follow(position: Float) {
                    val x = along(position)
                    if (outside >= 0f) {
                        // From one outer pad's side to the other (ios_pix_touch's bounds).
                        if (!(outside > 2 / 3f && x < 0.44f) && !(outside < 1 / 3f && x > 0.56f)) return
                        controller.pixTouch(outside)
                        outside = -1f
                    }
                    contact = controller.pixTouch(x)
                }
                if (onPads) follow(down.position.x)
                if (onPads && Settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                try {
                    while (true) {
                        val changes = awaitPointerEvent().changes
                        if (!allThree && changes.count { it.pressed } >= 3) {
                            allThree = true
                            controller.pixTouchAll()
                        }
                        if (allThree) changes.forEach { it.consume() }
                        val change = changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        // A quick slide can come as a few points in one event.
                        change.historical.forEach { follow(it.position.x) }
                        follow(change.position.x)
                        if (!change.pressed) break
                    }
                } finally {
                    controller.pixTouch(-1f)
                    contact = -1
                }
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
    // Devices without a camera get the photo picker by default. Same as iOS.
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    // A picture from the photo picker standing in for the camera, ready as
    // the sensor's 320x240 NV21, and whether it's what the Pix sees now.
    var photo by remember(controller) { mutableStateOf<ByteArray?>(null) }
    var usingPhoto by remember(controller) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val nv21 = withContext(Dispatchers.Default) { runCatching { sensorNv21(context, uri) }.getOrNull() }
                ?: return@launch
            photo = nv21
            usingPhoto = true
            live = false
        }
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    var refused by remember(controller) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it && sensor && enabled && !usingPhoto) live = true else if (!it) { refused = true; unavailable() }
    }
    // The game's camera shows the phone's camera live (or a picked photo);
    // the simulated colors are only the fallback when neither can be used.
    LaunchedEffect(sensor, enabled, usingPhoto) {
        if (!sensor || !enabled || usingPhoto) return@LaunchedEffect
        if (!hasCamera) {
            if (photo != null) usingPhoto = true else pick()
        } else if (!live && !refused) {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) live = true
            else permission.launch(Manifest.permission.CAMERA)
        }
    }
    // The core keeps the last picture it was given; giving it again now and
    // then covers a stopping camera's reset and the engine restarting.
    LaunchedEffect(sensor, enabled, usingPhoto, photo) {
        val still = photo
        while (sensor && enabled && usingPhoto && still != null) {
            NativeEngine.nPixCamera(still, SENSOR_W, SENSOR_H, 0, false)
            delay(500)
        }
    }
    if (sensor && live && enabled && !usingPhoto) {
        LifecycleResumeEffect(controller, front) {
            val camera = PixCamera(context) { unavailable() }
            camera.start(front)
            onPauseOrDispose { camera.stop() }
        }
    }
    Row(Modifier.height(52.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (sensor) IconButton(onClick = { pick() }) {
            Icon(Icons.Rounded.PhotoLibrary, context.getString(R.string.pix_photo))
        }
        // The toy's shutter follows the finger: a tap takes the photo, and holding
        // it in the living room opens the camera, as on the real one. onClick is
        // only TalkBack's or a keyboard's. iOS: PixShutterButton.
        val presses = remember { MutableInteractionSource() }
        FilledTonalIconButton(onClick = { controller.pixGesture(8) }, enabled = enabled, interactionSource = presses,
            modifier = Modifier.width(84.dp).pointerInput(controller, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    // Consumed before the button and the pager see it, so a finger
                    // that drifts while holding doesn't turn the page.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val press = PressInteraction.Press(down.position)
                    presses.tryEmit(press)
                    controller.pixShutter(true)
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                        }
                    } finally {
                        controller.pixShutter(false)
                        presses.tryEmit(PressInteraction.Release(press))
                    }
                }
            }, colors = glassIconColors()) {
            Icon(Icons.Rounded.PhotoCamera, context.getString(R.string.pix_shutter))
        }
        if (sensor) when {
            // Keeps the shutter centered against the photo button.
            !hasCamera -> Spacer(Modifier.size(48.dp))
            usingPhoto -> IconButton(onClick = { usingPhoto = false }) {
                Icon(Icons.Rounded.CameraAlt, context.getString(R.string.pix_use_camera))
            }
            else -> IconButton(onClick = { front = !front }, enabled = live) {
                Icon(Icons.Rounded.Cameraswitch, context.getString(R.string.pix_switch))
            }
        }
    }
}

private const val SENSOR_W = 320
private const val SENSOR_H = 240

/** The photo, upright and center-cropped to fill the sensor's 4:3, as NV21. */
private fun sensorNv21(context: Context, uri: Uri): ByteArray {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    // ImageDecoder applies the photo's rotation itself.
    val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(max(1, minOf(info.size.width / SENSOR_W, info.size.height / SENSOR_H) / 2))
    }
    val bmp = Bitmap.createBitmap(SENSOR_W, SENSOR_H, Bitmap.Config.ARGB_8888)
    val scale = max(SENSOR_W.toFloat() / decoded.width, SENSOR_H.toFloat() / decoded.height)
    val w = decoded.width * scale
    val h = decoded.height * scale
    Canvas(bmp).drawBitmap(decoded, null, RectF((SENSOR_W - w) / 2, (SENSOR_H - h) / 2, (SENSOR_W + w) / 2, (SENSOR_H + h) / 2),
        Paint(Paint.FILTER_BITMAP_FLAG))
    decoded.recycle()
    val argb = IntArray(SENSOR_W * SENSOR_H)
    bmp.getPixels(argb, 0, SENSOR_W, 0, 0, SENSOR_W, SENSOR_H)
    bmp.recycle()
    val out = ByteArray(SENSOR_W * SENSOR_H * 3 / 2)
    val chroma = SENSOR_W * SENSOR_H
    for (y in 0 until SENSOR_H) for (x in 0 until SENSOR_W) {
        val c = argb[y * SENSOR_W + x]
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        out[y * SENSOR_W + x] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
        if (y % 2 == 0 && x % 2 == 0) {
            // NV21: one V,U pair per 2x2 block, V first.
            val i = chroma + (y / 2) * SENSOR_W + x
            out[i] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
            out[i + 1] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
        }
    }
    return out
}

/** An opt-in preview stream. No audio, files or photo-library access (a picked photo comes from the system picker). */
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
