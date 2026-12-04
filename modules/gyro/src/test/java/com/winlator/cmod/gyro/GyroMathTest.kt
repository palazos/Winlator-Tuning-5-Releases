package com.winlator.cmod.gyro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GyroMathTest {
    @Test
    fun wrapCrossesTheCut() {
        val full = (Math.PI * 2.0).toFloat()
        assertEquals(-0.2f, GyroMath.wrapRadians(full - 0.2f), 0.001f)
        assertEquals(0.2f, GyroMath.wrapRadians(-full + 0.2f), 0.001f)
    }

    @Test
    fun deadzoneDropsSmallTilt() {
        val sample = floatArrayOf(0f, 0f, 1f)
        assertEquals(0f, GyroMath.axisOutput(sample, "roll", false, 25f, 0.12f), 0.001f)
    }

    @Test
    fun fullTiltReachesTheEnd() {
        val sample = floatArrayOf(0f, 0f, 25f)
        assertEquals(1f, GyroMath.axisOutput(sample, "roll", false, 25f, 0.12f), 0.02f)
    }

    @Test
    fun invertFlipsTheSign() {
        val sample = floatArrayOf(0f, 0f, 25f)
        assertEquals(-1f, GyroMath.axisOutput(sample, "roll", true, 25f, 0f), 0.001f)
    }

    @Test
    fun noneSourceStaysAtRest() {
        val sample = floatArrayOf(40f, 40f, 40f)
        assertEquals(0f, GyroMath.axisOutput(sample, "none", false, 25f, 0f), 0.001f)
    }

    @Test
    fun tiltPastUprightKeepsPitch() {
        val neutral = GyroMath.matrixFromOrientation(0f, 80f, 0f)
        val current = GyroMath.rotated(neutral, 0f, 30f, 0f)
        val relative = GyroMath.relativeDegrees(neutral, current)
        assertEquals(30f, relative[1], 0.5f)
        assertEquals(0f, relative[0], 0.5f)
        assertEquals(0f, relative[2], 0.5f)
        val absolutePitch = GyroMath.orientationDegrees(current)[1]
        assertTrue(abs(absolutePitch - 110f) > 20f)
    }

    fun ratePitchMatchesHoldOnLandscape() {
        val deg = (180.0 / Math.PI).toFloat()
        val portrait = GyroMath.screenDegreesPerSecond(0, 1f, 0f, 0f)
        assertEquals(0f, portrait[0], 0.01f)
        assertEquals(-deg, portrait[1], 0.01f)
        assertEquals(0f, portrait[2], 0.01f)
        val landscape = GyroMath.screenDegreesPerSecond(1, 0f, 1f, 0f)
        assertEquals(0f, landscape[0], 0.01f)
        assertEquals(-deg, landscape[1], 0.01f)
        assertEquals(0f, landscape[2], 0.01f)
    }

    fun headingDriftDoesNotTilt() {
        val neutral = GyroMath.matrixFromOrientation(5f, 40f, -15f)
        val current = GyroMath.matrixFromOrientation(17f, 40f, -15f)
        val sample = GyroMath.stableHoldDegrees(neutral, current)
        assertEquals(12f, sample[0], 0.5f)
        assertEquals(0f, sample[1], 0.5f)
        assertEquals(0f, sample[2], 0.5f)
    }

    fun holdPitchFromUprightStaysPitch() {
        val neutral = GyroMath.matrixFromOrientation(0f, 80f, 0f)
        val current = GyroMath.rotated(neutral, 0f, 30f, 0f)
        val sample = GyroMath.stableHoldDegrees(neutral, current)
        assertEquals(30f, sample[1], 1.5f)
        assertEquals(0f, sample[2], 1.5f)
    }

    fun sensitivityRisesAsTheScaleShrinks() {
        assertTrue(GyroMath.sensitivity(false, 5f) > GyroMath.sensitivity(false, 90f))
        assertEquals(1, GyroMath.sensitivity(false, 90f))
        assertEquals(100, GyroMath.sensitivity(false, 5f))
    }

    fun uprightTurnIsYawNotScreenSpin() {
        val upright = GyroMath.yawAboutUp(0f, 1f, 0f, 0f, 1f, 0f)
        val screenSpin = GyroMath.yawAboutUp(0f, 0f, 1f, 0f, 1f, 0f)
        assertEquals(57.3f, upright, 0.5f)
        assertEquals(0f, screenSpin, 0.01f)
    }

    fun landscapeTopEdgeIsPitchAndSideIsRoll() {
        val flat = GyroMath.screenGravity(1, 0f, 0f, 1f)
        val topUp = GyroMath.screenGravity(1, -0.42f, 0f, 0.91f)
        val sideUp = GyroMath.screenGravity(1, 0f, 0.42f, 0.91f)
        val pitched = GyroMath.tiltFromGravity(flat, topUp)
        val rolled = GyroMath.tiltFromGravity(flat, sideUp)
        assertTrue(pitched[1] > 20f)
        assertEquals(0f, pitched[2], 0.5f)
        assertEquals(0f, rolled[1], 0.5f)
        assertTrue(Math.abs(rolled[2]) > 20f)
    }

    fun tiltIgnoresATurnInPlace() {
        val neutral = floatArrayOf(0f, 0.2f, 0.98f)
        val sample = GyroMath.tiltFromGravity(neutral, neutral.copyOf())
        assertEquals(0f, sample[0], 0.001f)
        assertEquals(0f, sample[1], 0.001f)
        assertEquals(0f, sample[2], 0.001f)
    }

    fun pitchUpKeepsGoingPastVertical() {
        val neutral = floatArrayOf(0f, -0.84856f, 0.52910f)
        val further = GyroMath.tiltFromGravity(neutral, floatArrayOf(0f, -0.99013f, -0.14013f))
        val more = GyroMath.tiltFromGravity(neutral, floatArrayOf(0f, -0.78742f, -0.61642f))
        assertTrue(further[1] < -30f)
        assertTrue(more[1] < further[1])
        assertEquals(0f, further[2], 0.5f)
    }

    fun tiltTopTowardTheGroundIsPitch() {
        val neutral = floatArrayOf(0f, 0f, 1f)
        val current = floatArrayOf(0f, 0.42f, 0.91f)
        val sample = GyroMath.tiltFromGravity(neutral, current)
        assertEquals(0f, sample[0], 0.001f)
        assertEquals(24f, sample[1], 1.5f)
        assertEquals(0f, sample[2], 0.5f)
    }

    fun mouseKeepsTheFraction() {
        val step = GyroMath.mouseStep(1f, -1f, 0.01f, 0.4f, 0.2f)
        assertEquals(7, step.dx)
        assertEquals(-6, step.dy)
        assertEquals(0.4f, step.remX, 0.001f)
        assertEquals(-0.8f, step.remY, 0.001f)
    }

}
