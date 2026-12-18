package com.winlator.cmod.controllerimproves

import android.os.Build
import android.os.CombinedVibration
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
 * Both motors go out as one CombinedVibration. A queued tail is cleared with
 * a 1 ms minimum-amplitude pulse and then cancel(); many gamepad drivers
 * ignore cancel() and an amplitude of 0.
 */
internal object GamepadRumble {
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

    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val slots = HashMap<Int, Slot>()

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
        pulse(state.motor, strong, weak, durationMs)
        state.strongMag = strong
        state.weakMag = weak
        state.lastVibrateAt = now
        state.effectUntil = now + durationMs
    }

    private fun halt(state: Slot) {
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && motor.manager != null && motor.ids().isNotEmpty()) {
                val combo = CombinedVibration.startParallel()
                var added = false
                if (motor.strongId >= 0 && strong > 0) {
                    combo.addVibrator(motor.strongId, oneShot(durationMs, amplitude(strong)))
                    added = true
                }
                if (motor.weakId >= 0 && motor.weakId != motor.strongId && weak > 0) {
                    combo.addVibrator(motor.weakId, oneShot(durationMs, amplitude(weak)))
                    added = true
                }
                if (added) {
                    motor.manager.vibrate(combo.combine())
                    return
                }
            }
            val vibrator = motor.strongMotor ?: motor.weakMotor ?: return
            val mixed = if (motor.weakMotor == null || motor.weakMotor === motor.strongMotor) {
                blend(strong, weak)
            } else {
                maxOf(strong, weak)
            }
            if (mixed <= 0) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(oneShot(durationMs, amplitude(mixed)))
            } else {
                vibrator.vibrate(durationMs)
            }
        } catch (_: Throwable) {
        }
    }

    /** Clears a queued tail. Amplitude 0 is dropped; a 1 ms tap at amplitude 1 is applied. */
    private fun supersede(motor: Motor) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && motor.manager != null) {
                val ids = motor.ids()
                if (ids.isNotEmpty()) {
                    val combo = CombinedVibration.startParallel()
                    val tap = oneShot(1, SUPERSEDE_AMPLITUDE)
                    for (id in ids) combo.addVibrator(id, tap)
                    motor.manager.vibrate(combo.combine())
                }
                motor.manager.cancel()
                return
            }
            for (vibrator in listOfNotNull(motor.strongMotor, motor.weakMotor).distinct()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(oneShot(1, SUPERSEDE_AMPLITUDE))
                } else {
                    vibrator.vibrate(1)
                }
                vibrator.cancel()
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

    /** Single-motor pads have no separate high-frequency motor. Low dominates. */
    private fun blend(strong: Int, weak: Int): Int {
        return (strong * 0.80f + weak * 0.33f).toInt().coerceIn(0, 65535)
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
