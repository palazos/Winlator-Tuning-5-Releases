package com.winlator.cmod.gyro

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import com.winlator.cmod.gyro.api.GyroSessionHost

internal class GyroRuntime(context: Context) {
    private val appContext = context.applicationContext
    private val store = GyroStore(appContext)
    private val sensors = GyroSensors(context.applicationContext)
    private val main = Handler(Looper.getMainLooper())

    private var host: GyroSessionHost? = null
    private var profileId = 0
    private var config = GyroConfig.DEFAULT
    private var button: View? = null
    @Volatile private var epoch = 0
    private var remX = 0f
    private var remY = 0f
    private var holdX = 0f
    private var holdY = 0f
    private var holdAdopt = false

    private val listener = object : GyroListener {
        override fun onHold(degrees: FloatArray, dtSec: Float) {
            postSample(degrees, dtSec, rate = false)
        }

        override fun onRate(degreesPerSec: FloatArray, dtSec: Float) {
            postSample(degreesPerSec, dtSec, rate = true)
        }
    }

    fun deleteProfile(profileId: Int) {
        store.delete(profileId)
        if (profileId == this.profileId) {
            this.profileId = 0
            if (host != null) apply()
        }
    }

    fun load(profileId: Int): GyroConfig = store.load(profileId)

    fun save(profileId: Int, config: GyroConfig) {
        store.save(profileId, config)
        if (profileId != this.profileId || host == null) return
        val previous = this.config
        this.config = config
        val session = host ?: return
        if (config.enabled) {
            if (!previous.enabled) sensors.setNeutral(config.neutral)
            if (previous.rate != config.rate) {
                epoch++
                remX = 0f
                remY = 0f
                if (!config.rate) holdAdopt = true
            }
            sensors.ensureStarted(listener) { session.displayRotation() }
            if (previous.drivesStick() && !config.drivesStick()) session.clearStick()
        } else if (previous.enabled) {
            epoch++
            sensors.stop()
            session.clearStick()
        }
        refreshButton(running())
    }

    fun calibrate(profileId: Int, rotation: Int, onNeutral: (GyroNeutral) -> Unit) {
        if (profileId <= 0) return
        sensors.readNeutral(rotation) { gravity, rot ->
            val neutral = GyroNeutral(0f, 0f, 0f, rot, gravity = gravity)
            val updated = store.load(profileId).copy(neutral = neutral)
            store.save(profileId, updated)
            if (profileId == this.profileId) {
                config = updated
                sensors.setNeutral(neutral)
                remX = 0f
                remY = 0f
                holdX = 0f
                holdY = 0f
                holdAdopt = false
                if (updated.drivesMouse()) host?.centerPointer()
            }
            onNeutral(neutral)
            val label = appContext.gyroText("gyro_recalibrated", "Recalibrated")
            Toast.makeText(appContext, label, Toast.LENGTH_SHORT).show()
        }
    }

    fun bindSession(profileId: Int, host: GyroSessionHost) {
        this.host = host
        this.profileId = profileId
        apply()
    }

    fun onProfileChanged(profileId: Int) {
        this.profileId = profileId
        if (host != null) apply()
    }

    fun endSession() {
        epoch++
        sensors.stop()
        host?.clearStick()
        host = null
        profileId = 0
        config = GyroConfig.DEFAULT
        refreshButton(false)
    }

    fun bindSidebar(button: View) {
        this.button = button
        button.setOnClickListener {
            val id = profileId
            val rotation = host?.displayRotation() ?: return@setOnClickListener
            calibrate(id, rotation) { }
        }
        refreshButton(running())
    }

    private fun postSample(sample: FloatArray, dtSec: Float, rate: Boolean) {
        val copy = sample.copyOf()
        val token = epoch
        main.post {
            if (token != epoch) return@post
            publish(copy, dtSec, rate)
        }
    }

    private fun publish(sample: FloatArray, dtSec: Float, rate: Boolean) {
        val current = config
        val session = host ?: return
        if (!current.enabled || current.rate != rate) return
        fun output(axis: GyroAxis, vertical: Boolean): Float {
            val scale = if (rate) {
                if (vertical) current.rateDegreesY else current.rateDegreesX
            } else {
                if (vertical) current.holdDegreesY else current.holdDegreesX
            }
            return GyroMath.axisOutput(sample, axis.source, axis.invert, scale, current.deadzone)
        }
        if (current.drivesStick()) {
            session.onStick(
                output(current.leftX, false),
                output(current.leftY, true),
                output(current.rightX, false),
                output(current.rightY, true)
            )
        }
        if (current.drivesMouse()) {
            val x = output(current.mouseX, false)
            val y = output(current.mouseY, true)
            val spanX = session.pointerSpanX().coerceAtLeast(1) / 2f
            val spanY = session.pointerSpanY().coerceAtLeast(1) / 2f
            if (rate) {
                val step = GyroMath.mouseStep(x, y, dtSec, remX, remY, spanX, spanY)
                remX = step.remX
                remY = step.remY
                if (step.dx != 0 || step.dy != 0) session.onMouse(step.dx, step.dy)
            } else {
                publishHoldMouse(session, x * spanX, y * spanY)
            }
        }
    }

    private fun publishHoldMouse(session: GyroSessionHost, targetX: Float, targetY: Float) {
        if (holdAdopt) {
            holdX = targetX
            holdY = targetY
            holdAdopt = false
            return
        }
        val accX = remX + (targetX - holdX)
        val accY = remY + (targetY - holdY)
        holdX = targetX
        holdY = targetY
        val dx = accX.toInt()
        val dy = accY.toInt()
        remX = accX - dx
        remY = accY - dy
        if (dx != 0 || dy != 0) session.onMouse(dx, dy)
    }

    private fun apply() {
        config = if (profileId > 0) store.load(profileId) else GyroConfig.DEFAULT
        remX = 0f
        remY = 0f
        holdX = 0f
        holdY = 0f
        holdAdopt = false
        val session = host
        if (session != null && profileId > 0 && config.enabled) {
            sensors.setNeutral(config.neutral)
            sensors.ensureStarted(listener) { session.displayRotation() }
            if (!config.drivesStick()) session.clearStick()
        } else {
            epoch++
            sensors.stop()
            session?.clearStick()
        }
        refreshButton(running())
    }

    private fun running(): Boolean = host != null && profileId > 0 && config.enabled

    private fun refreshButton(show: Boolean) {
        button?.visibility = if (show) View.VISIBLE else View.GONE
    }
}

private fun Context.gyroText(name: String, fallback: String): String {
    val id = resources.getIdentifier(name, "string", packageName)
    return if (id != 0) getString(id) else fallback
}
