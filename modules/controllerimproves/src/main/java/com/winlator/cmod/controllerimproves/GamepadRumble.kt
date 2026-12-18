package com.winlator.cmod.controllerimproves

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Plays the level the module's fakeinput already mixed.
 *
 * That library owns the effect timeline: upload does not start the motors,
 * play does, and a stop arrives as magnitude 0. Each non-zero packet asks for
 * a 1500 ms one-shot and is repeated about once a second while the level
 * holds. The same level does not start another pulse, or a pad that queues
 * one-shots keeps the extras and plays them later. A refresh close to the end
 * of the one-shot replaces it, so a pad that honors duration does not drop a
 * held trigger.
 *
 * Each motor gets its own one-shot. A queued tail is cleared with
 * a 1 ms minimum-amplitude pulse and then cancel(); many gamepad drivers
 * ignore cancel() and an amplitude of 0.
 */
internal object GamepadRumble {
    private const val PREFS = "controller_improves_vibration"
    private const val STRENGTH_KEY = "strength_percent"
    /** A second packet this soon, at the same level, is not a new hit. */
    private const val COALESCE_MS = 40L
    /** Fallback when a packet still says "keep going" and nothing refreshes it. */
    private const val SILENCE_MS = 1_000L
    /** One such packet never runs longer than this on its own. */
    private const val HOLD_CAP_MS = 2_000L
    /**
     * The library refreshes a 1500 ms one-shot at about 1 s, with 500 ms left.
     * Re-issue before that so a duration-honoring pad does not go quiet.
     */
    private const val RENEW_BEFORE_MS = 700L
    /** Linux leaves durations above this unspecified. Wine's 0xFFFF lands here. */
    private const val INFINITE_MS = 32_767
    private const val MAX_TIMED_MS = 2_000
    private const val SUPERSEDE_AMPLITUDE = 1
    /**
     * A phone honors cancel. A wall hit is only a few dozen milliseconds, so the
     * motor never spins up. Hold at least this long before stopping.
     */
    private const val MIN_FEEL_MS = 300L

    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val slots = HashMap<Int, Slot>()
    private var strengthPercent = 50

    fun loadStrength(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(STRENGTH_KEY, 50)
        synchronized(lock) { strengthPercent = saved.coerceIn(0, 100) }
    }

    /** 50 is the level the game asked for. 0 is silent, 100 is twice that. */
    fun strength(): Int = synchronized(lock) { strengthPercent }

    fun saveStrength(context: Context, percent: Int) {
        val next = percent.coerceIn(0, 100)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(STRENGTH_KEY, next).apply()
        synchronized(lock) {
            strengthPercent = next
            val now = SystemClock.elapsedRealtime()
            for (state in slots.values) {
                if (now >= state.deadline) continue
                val strong = scale(state.strongMag)
                val weak = scale(state.weakMag)
                val left = (state.effectUntil - now).coerceAtLeast(1L)
                if (strong <= 0 && weak <= 0) {
                    supersede(state.motor)
                } else {
                    supersede(state.motor)
                    pulse(state.motor, strong, weak, left)
                    state.effectUntil = now + left
                    state.lastVibrateAt = now
                }
            }
        }
    }

    private fun scale(magnitude: Int): Int {
        return (magnitude.toLong() * strengthPercent / 50L).toInt().coerceIn(0, 65535)
    }

    fun play(
        slot: Int,
        manager: VibratorManager?,
        strongId: Int,
        weakId: Int,
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean {
        if (manager == null && strongMotor == null && weakMotor == null) return false
        val motor = Motor(manager, strongId, weakId, strongMotor, weakMotor)
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val state = slots.getOrPut(slot) { Slot(slot, motor) }
            state.motor = motor
            if (strong <= 0 && weak <= 0) {
                halt(state)
                return true
            }
            val same = state.strongMag == strong && state.weakMag == weak
            // The play that follows an upload. Starting again would queue a second pulse.
            if (same && now - state.lastVibrateAt < COALESCE_MS) {
                return true
            }
            val window = windowMs(durationMs)
            if (same && now < state.deadline) {
                val extend = if (durationMs <= 0 || durationMs >= INFINITE_MS) SILENCE_MS else window
                state.deadline = now + extend
                if (state.effectUntil - now < RENEW_BEFORE_MS) {
                    fire(state, strong, weak, extend, now, replace = true)
                }
                arm(state)
                return true
            }
            val wasActive = now < state.deadline
            state.startedAt = now
            val span = if (durationMs <= 0 || durationMs >= INFINITE_MS) HOLD_CAP_MS else window
            state.deadline = now + span
            fire(state, strong, weak, span, now, replace = wasActive)
            arm(state)
        }
        return true
    }

    fun reset() {
        synchronized(lock) {
            for (state in slots.values) {
                handler.removeCallbacks(state.stop)
                supersede(state.motor)
            }
            slots.clear()
        }
    }

    private fun onAlarm(slot: Int) {
        synchronized(lock) {
            val state = slots[slot] ?: return
            val now = SystemClock.elapsedRealtime()
            if (now + 5 < state.deadline) {
                arm(state)
                return
            }
            halt(state)
        }
    }

    private fun fire(state: Slot, strong: Int, weak: Int, durationMs: Long, now: Long, replace: Boolean) {
        if (replace) supersede(state.motor)
        val scaledStrong = scale(strong)
        val scaledWeak = scale(weak)
        if (scaledStrong > 0 || scaledWeak > 0) {
            pulse(state.motor, scaledStrong, scaledWeak, durationMs)
        } else {
            supersede(state.motor)
        }
        state.strongMag = strong
        state.weakMag = weak
        state.lastVibrateAt = now
        state.effectUntil = now + durationMs
    }

    private fun halt(state: Slot) {
        val feelUntil = state.startedAt + MIN_FEEL_MS
        if (state.startedAt > 0 && SystemClock.elapsedRealtime() < feelUntil) {
            state.deadline = feelUntil
            arm(state)
            return
        }
        handler.removeCallbacks(state.stop)
        supersede(state.motor)
        slots.remove(state.slot)
    }

    private fun arm(state: Slot) {
        handler.removeCallbacks(state.stop)
        val delay = (state.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        handler.postDelayed(state.stop, delay)
    }

    private fun windowMs(durationMs: Int): Long {
        return if (durationMs <= 0 || durationMs >= INFINITE_MS) {
            SILENCE_MS
        } else {
            durationMs.coerceIn(1, MAX_TIMED_MS).toLong()
        }
    }

    private fun pulse(motor: Motor, strong: Int, weak: Int, durationMs: Long) {
        try {
            val strongV = motor.strongMotor
            val weakV = motor.weakMotor
            // Each motor gets its own one-shot. A combined effect is dropped by
            // several Xbox-mode pads that do rumble on the plain vibrator call.
            if (strongV != null && weakV != null && strongV !== weakV) {
                drive(strongV, if (strong > 0) amplitude(strong) else 0, durationMs)
                drive(weakV, if (weak > 0) amplitude(weak) else 0, durationMs)
                return
            }
            val vibrator = strongV ?: weakV ?: return
            val mixed = if (oneMotor(motor)) blend(strong, weak) else maxOf(strong, weak)
            if (mixed <= 0) return
            drive(vibrator, amplitude(mixed), durationMs)
        } catch (_: Throwable) {
        }
    }

    private fun drive(vibrator: Vibrator, amplitude: Int, durationMs: Long) {
        if (amplitude <= 0) {
            vibrator.cancel()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(oneShot(durationMs, amplitude))
        } else {
            vibrator.vibrate(durationMs)
        }
    }

    /** Clears a queued tail. Amplitude 0 is dropped; a 1 ms tap at amplitude 1 is applied. */
    private fun supersede(motor: Motor) {
        val vibrators = listOfNotNull(motor.strongMotor, motor.weakMotor).distinct()
        if (vibrators.isNotEmpty()) {
            for (vibrator in vibrators) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(oneShot(1, SUPERSEDE_AMPLITUDE))
                    } else {
                        vibrator.vibrate(1)
                    }
                    vibrator.cancel()
                } catch (_: Throwable) {
                }
            }
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && motor.manager != null) {
                motor.manager.cancel()
            }
        } catch (_: Throwable) {
        }
    }

    private fun oneShot(durationMs: Long, amplitude: Int): VibrationEffect {
        return VibrationEffect.createOneShot(durationMs.coerceAtLeast(1L), amplitude.coerceIn(1, 255))
    }

    private fun amplitude(magnitude: Int): Int {
        return ((magnitude / 65535f) * 255f).toInt().coerceIn(1, 255)
    }

    /** One vibrator. A fast-motor-only hit is the whole hit; with both, the low one leads. */
    private fun blend(strong: Int, weak: Int): Int {
        if (strong <= 0) return weak.coerceIn(0, 65535)
        return (strong * 0.80f + weak * 0.33f).toInt().coerceIn(0, 65535)
    }

    private fun oneMotor(motor: Motor): Boolean {
        if (motor.weakId >= 0 && motor.weakId != motor.strongId) return false
        return motor.weakMotor == null || motor.weakMotor === motor.strongMotor
    }

    private class Motor(
        val manager: VibratorManager?,
        val strongId: Int,
        val weakId: Int,
        val strongMotor: Vibrator?,
        val weakMotor: Vibrator?
    ) {
        fun ids(): IntArray {
            return intArrayOf(strongId, weakId).filter { it >= 0 }.distinct().toIntArray()
        }
    }

    private class Slot(val slot: Int, var motor: Motor) {
        var strongMag: Int = Int.MIN_VALUE
        var weakMag: Int = Int.MIN_VALUE
        var startedAt: Long = 0L
        var lastVibrateAt: Long = 0L
        var deadline: Long = 0L
        var effectUntil: Long = 0L
        val stop = Runnable { onAlarm(slot) }
    }
}
