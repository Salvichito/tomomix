package com.fluorescente.tomomix.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * The Tamagotchi Smart's motion sensor (Dec 2026), fed from the phone while
 * a Smart page is live and on screen (GalleryScreen). Port of the iOS
 * SmartSensors. The phone's acceleration goes in as it is, so shaking or
 * walking with the phone moves the toy; the game decides what counts. The
 * toy's microphone only ever listened for noise, so it hears the page's
 * Noise button instead of the phone's microphone (no permission needed).
 * Shake does the same while held.
 */
object SmartSensors : SensorEventListener {
    private var sensors: SensorManager? = null
    private var motionOn = false
    /** The Smart on screen. */
    @Volatile private var toy: TamaController? = null

    fun start(ctx: Context, c: TamaController) {
        toy = c
        if (motionOn) return
        val sm = ctx.applicationContext.getSystemService(SensorManager::class.java)
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensors = sm
        motionOn = sm.registerListener(this, accel, 20_000)
    }

    fun stop(c: TamaController) {
        c.smartMotion(0f, 0f, 1f)
        c.smartShake(false)
        c.smartMicLevel(0f)
        if (toy !== c) return // another one's page is up already
        toy = null
        if (motionOn) {
            sensors?.unregisterListener(this)
            motionOn = false
        }
    }

    /** The page's Shake and Noise buttons, while held. */
    fun holdShake(on: Boolean) { toy?.smartShake(on) }
    fun holdNoise(on: Boolean) { toy?.smartMicLevel(if (on) 0.7f else 0f) }

    // What the toy's sensor reads too (face up = +1 g on z), in g.
    override fun onSensorChanged(e: SensorEvent) {
        val g = SensorManager.GRAVITY_EARTH
        toy?.smartMotion(e.values[0] / g, e.values[1] / g, e.values[2] / g)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
