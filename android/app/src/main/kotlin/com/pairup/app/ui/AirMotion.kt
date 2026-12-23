package com.pairup.app.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * How the phone turns in the air, for the laser pointer and the air mouse: [onTurn] gets the speed
 * around the real vertical (left / right) and around the horizontal line across the pointing
 * direction (up / down) in rad/s, and the time since the last call. So it works however the phone
 * is rolled in the hand. Speeds below [still] (tremor, sensor noise) are 0 and ease in above it.
 */
class AirMotion(context: Context, private val still: Float, private val onTurn: (yaw: Float, pitch: Float, dt: Float) -> Unit) :
  SensorEventListener {
  private val sm = context.getSystemService(SensorManager::class.java)
  private val gyro = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
  private val gravity = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
  val available get() = gyro != null

  private val up = floatArrayOf(0f, 0f, 1f)
  private var last = 0L
  private var on = false

  fun start() {
    if (on || gyro == null) return
    on = true
    last = 0L
    sm?.registerListener(this, gravity, SensorManager.SENSOR_DELAY_GAME)
    sm?.registerListener(this, gyro, SensorManager.SENSOR_DELAY_FASTEST)
  }

  fun stop() {
    if (!on) return
    on = false
    sm?.unregisterListener(this)
  }

  override fun onSensorChanged(e: SensorEvent) {
    if (!on) return
    if (e.sensor.type != Sensor.TYPE_GYROSCOPE) {
      val n = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
      if (n > 1f) for (i in 0..2) up[i] = e.values[i] / n
      return
    }
    val dt = if (last == 0L) 0f else (e.timestamp - last) / 1e9f
    last = e.timestamp
    if (dt < 0f || dt > 0.25f) return
    val (gx, gy, gz) = e.values
    val yaw = gx * up[0] + gy * up[1] + gz * up[2]
    // Right-hand direction = pointing direction (the phone's top edge) x up.
    var rx = up[2]
    var rz = -up[0]
    val len = hypot(rx, rz)
    if (len < 0.25f) { rx = 1f; rz = 0f } else { rx /= len; rz /= len } // phone held upright
    val pitch = gx * rx + gz * rz
    val speed = hypot(yaw, pitch)
    val k = if (speed > still) (speed - still) / speed else 0f
    onTurn(yaw * k, pitch * k, dt)
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
