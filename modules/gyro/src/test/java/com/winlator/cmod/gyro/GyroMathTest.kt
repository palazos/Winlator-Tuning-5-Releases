package com.winlator.cmod.gyro

import org.junit.Assert.assertEquals
import org.junit.Test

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
    fun mouseKeepsTheFraction() {
        val step = GyroMath.mouseStep(1f, -1f, 0.01f, 0.4f, 0.2f)
        assertEquals(7, step.dx)
        assertEquals(-6, step.dy)
        assertEquals(0.4f, step.remX, 0.001f)
        assertEquals(-0.8f, step.remY, 0.001f)
    }

}
