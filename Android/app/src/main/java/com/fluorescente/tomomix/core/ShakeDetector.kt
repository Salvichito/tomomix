package com.fluorescente.tomomix.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/**
 * Turns a sharp jolt of the phone into one tap on a first-gen toy's tap
 * sensor (Angel, Morino, Umino: used to scare off bats and predators).
 * Port of the iOS ShakeDetector. Battery: the sensor only runs while such
 * a page is live and on screen, at about 30 readings a second.
 */
class ShakeDetector(ctx: Context, private val onShake: () -> Unit) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private var last = 0L
    private var running = false

    fun start() {
        if (running) return
        val s = sm?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: return
        running = sm.registerListener(this, s, 33_333)
    }

    fun stop() {
        if (!running) return
        running = false
        sm?.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        val now = System.currentTimeMillis()
        // Walking or turning the phone stays well under 1 g; a deliberate
        // shake passes 1.3 g. One shake swings several times: count it once.
        if (g > THRESHOLD_G && now - last > COOLDOWN_MS) { last = now; onShake() }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        private const val THRESHOLD_G = 1.3f
        private const val COOLDOWN_MS = 500L
        fun hasTapSensor(deviceId: String) = deviceId in listOf("angel", "morino", "umino")
    }
}
