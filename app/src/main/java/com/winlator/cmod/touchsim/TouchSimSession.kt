package com.winlator.cmod.touchsim

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import com.winlator.cmod.winhandler.MouseEventFlags
import com.winlator.cmod.xserver.Pointer
import com.winlator.cmod.xserver.XServer
import java.lang.ref.WeakReference
import kotlin.math.hypot

fun interface GuestMapper {
    fun map(x: Float, y: Float): IntArray
}

/**
 * Absolute touch-to-pointer gestures. The pointer jumps on contact.
 * With autoclick, a one-finger tap is a left click and a hold drags.
 * Without it, the left button waits until the finger has stayed down.
 * A resting finger only places the pointer. The button stays up until the
 * finger actually moves, so a hold does not drag the view. Two fingers
 * hold the opposite of the selected button, and dragging them moves the
 * pointer. Two fingers that land together also pinch-scroll. Opening them
 * is wheel-back, closing them is wheel-forward, unless scroll is inverted.
 * Sensitivity 5 is one notch per 70px of pinch.
 */
object TouchSimSession {
    private const val HOLD_BEFORE_LEFT_MS = 200L
    // Two contacts this close also pinch. Later than this, the second contact only holds the button.
    private const val SIMULTANEOUS_MS = 160L
    // Ignore tremor while a finger is trying to stay still.
    private const val HOLD_SLOP_PX = 12f
    // One wheel notch per this much change in the distance between the two fingers, at sensitivity 5.
    private const val SCROLL_STEP_PX = 70f
    private const val SCROLL_SENSITIVITY_MIN = 1
    private const val SCROLL_SENSITIVITY_MAX = 10
    private const val SCROLL_SENSITIVITY_DEFAULT = 5

    private enum class Phase { IDLE, ONE, TWO, MULTI }
    private enum class LeftArm { NONE, AUTO, HOLD }

    private val handler = Handler(Looper.getMainLooper())
    private var serverRef: WeakReference<XServer>? = null
    private var active = false
    private var autoClick = true
    private var phase = Phase.IDLE
    private var primaryId = -1
    private var leftDown = false
    private var oppositeDown = false
    private var autoButton = Pointer.Button.BUTTON_LEFT
    private var leftArm = LeftArm.NONE
    private var extraFingers = false
    private var pendingX = 0
    private var pendingY = 0
    private var primaryDownAt = 0L
    private var anchorX = 0f
    private var anchorY = 0f
    private var moved = false
    private var pairScroll = false
    private var dragOriginX = 0
    private var dragOriginY = 0
    private var dragMappedX = 0
    private var dragMappedY = 0
    private var lastSpan = -1f
    private var scrollAccum = 0f
    private var scrollInverted = false
    private var scrollSensitivity = SCROLL_SENSITIVITY_DEFAULT
    // Proton 11 and an active controller profile read the button from Win32,
    // while the pointer position still comes from the X cursor.
    private var win32Buttons = false

    private val commitLeft = Runnable {
        val server = serverRef?.get() ?: return@Runnable
        if (leftArm == LeftArm.NONE || phase != Phase.ONE || extraFingers || !moved) return@Runnable
        leftArm = LeftArm.NONE
        pressLeft(server)
    }

    @JvmStatic
    fun isActive(): Boolean = TouchSimFeature.ENABLED && active

    @JvmStatic
    fun isAutoClick(): Boolean = autoClick

    @JvmStatic
    fun setAutoClick(enabled: Boolean) {
        autoClick = enabled
    }

    @JvmStatic
    fun setScrollInverted(inverted: Boolean) {
        scrollInverted = inverted
    }

    @JvmStatic
    fun setScrollSensitivity(level: Int) {
        scrollSensitivity = level.coerceIn(SCROLL_SENSITIVITY_MIN, SCROLL_SENSITIVITY_MAX)
    }

    @JvmStatic
    fun setAutoButtonRight(right: Boolean) {
        val next = if (right) Pointer.Button.BUTTON_RIGHT else Pointer.Button.BUTTON_LEFT
        if (next == autoButton) return
        val server = serverRef?.get()
        val wasDown = leftDown
        val wasOpposite = oppositeDown
        if (wasDown && server != null) releaseLeft(server)
        if (wasOpposite && server != null) releaseOpposite(server)
        autoButton = next
        if (wasDown && server != null) pressLeft(server)
        if (wasOpposite && server != null) pressOpposite(server)
    }

    @JvmStatic
    fun setWin32Buttons(enabled: Boolean) {
        win32Buttons = enabled
    }

    @JvmStatic
    fun setActive(enabled: Boolean) {
        if (!TouchSimFeature.ENABLED) return
        active = enabled
        if (!enabled) dropGesture()
    }

    @JvmStatic
    fun handle(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper): Boolean {
        if (!TouchSimFeature.ENABLED || !active) return false
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        serverRef = WeakReference(xServer)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(event, xServer, mapToGuest)
            MotionEvent.ACTION_POINTER_DOWN -> onPointerDown(event, xServer, mapToGuest)
            MotionEvent.ACTION_MOVE -> onMove(event, xServer, mapToGuest)
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(event)
            MotionEvent.ACTION_UP -> endGesture()
            MotionEvent.ACTION_CANCEL -> dropGesture()
        }
        return true
    }

    private fun onDown(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        if (phase != Phase.IDLE) dropGesture()
        extraFingers = false
        primaryId = event.getPointerId(0)
        when {
            event.pointerCount >= 3 -> suppress(xServer)
            event.pointerCount == 2 -> beginPair(event, xServer, mapToGuest, true)
            else -> trackOneFinger(event, xServer, mapToGuest)
        }
    }

    private fun onPointerDown(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        when {
            event.pointerCount >= 3 -> suppress(xServer)
            event.pointerCount == 2 && phase == Phase.ONE && !extraFingers -> {
                val together = SystemClock.uptimeMillis() - primaryDownAt <= SIMULTANEOUS_MS
                beginPair(event, xServer, mapToGuest, together)
            }
        }
    }

    private fun onMove(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        if (phase == Phase.TWO) {
            if (pairScroll) pinch(event, xServer)
            dragPair(event, xServer, mapToGuest)
            return
        }
        if (phase != Phase.ONE) return
        val index = event.findPointerIndex(primaryId)
        if (index < 0) return
        val dx = event.getX(index) - anchorX
        val dy = event.getY(index) - anchorY
        if (!moved && hypot(dx.toDouble(), dy.toDouble()) < HOLD_SLOP_PX) return
        if (!moved) {
            moved = true
            val heldLongEnough = SystemClock.uptimeMillis() - primaryDownAt >= HOLD_BEFORE_LEFT_MS
            if (autoClick || heldLongEnough) pressLeft(xServer)
        }
        movePointer(xServer, mapToGuest, event, index)
    }

    private fun onPointerUp(event: MotionEvent) {
        val server = serverRef?.get()
        val remaining = event.pointerCount - 1
        when {
            remaining <= 0 -> endGesture()
            remaining >= 2 -> {
                server?.let { releaseOpposite(it) }
                phase = Phase.MULTI
            }
            else -> {
                // One finger left. The opposite click ends with the second finger.
                server?.let { releaseOpposite(it) }
                val keepIndex = if (event.actionIndex == 0) 1 else 0
                if (keepIndex < event.pointerCount) {
                    primaryId = event.getPointerId(keepIndex)
                    anchorX = event.getX(keepIndex)
                    anchorY = event.getY(keepIndex)
                }
                moved = false
                leftArm = LeftArm.NONE
                pairScroll = false
                lastSpan = -1f
                scrollAccum = 0f
                phase = Phase.ONE
            }
        }
    }

    private fun trackOneFinger(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        cancelButtons()
        releaseLeft(xServer)
        releaseOpposite(xServer)
        phase = Phase.ONE
        primaryDownAt = SystemClock.uptimeMillis()
        anchorX = event.getX(0)
        anchorY = event.getY(0)
        moved = false
        movePointer(xServer, mapToGuest, event, 0)
        leftArm = if (autoClick) LeftArm.AUTO else LeftArm.HOLD
        // Wait out a second finger that Android reports a few frames later,
        // so the selected button does not click before the opposite hold starts.
        val delay = if (autoClick) SIMULTANEOUS_MS else HOLD_BEFORE_LEFT_MS
        handler.postDelayed(commitLeft, delay)
    }

    private fun beginPair(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper, scroll: Boolean) {
        cancelButtons()
        releaseLeft(xServer)
        val c = centroid(event) ?: return
        pairScroll = scroll
        phase = Phase.TWO
        anchorX = c[0]
        anchorY = c[1]
        moved = false
        lastSpan = if (scroll) span(event) else -1f
        scrollAccum = 0f
        // Two fingers that land in the same event have no pointer yet.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val mapped = mapToGuest.map(c[0], c[1])
            placePointer(xServer, mapped[0], mapped[1])
        }
        pressOpposite(xServer)
    }

    private fun dragPair(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        val c = centroid(event) ?: return
        val dx = c[0] - anchorX
        val dy = c[1] - anchorY
        if (!moved && hypot(dx.toDouble(), dy.toDouble()) < HOLD_SLOP_PX) return
        if (!moved) {
            moved = true
            anchorX = c[0]
            anchorY = c[1]
            val mapped = mapToGuest.map(anchorX, anchorY)
            dragMappedX = mapped[0]
            dragMappedY = mapped[1]
            dragOriginX = pendingX
            dragOriginY = pendingY
            return
        }
        val mapped = mapToGuest.map(c[0], c[1])
        placePointer(
            xServer,
            dragOriginX + (mapped[0] - dragMappedX),
            dragOriginY + (mapped[1] - dragMappedY)
        )
    }

    private fun oppositeButton(): Pointer.Button {
        return if (autoButton == Pointer.Button.BUTTON_RIGHT) Pointer.Button.BUTTON_LEFT else Pointer.Button.BUTTON_RIGHT
    }

    private fun suppress(xServer: XServer) {
        extraFingers = true
        cancelButtons()
        releaseLeft(xServer)
        releaseOpposite(xServer)
        phase = Phase.MULTI
    }

    private fun endGesture() {
        val server = serverRef?.get()
        val heldLongEnough = SystemClock.uptimeMillis() - primaryDownAt >= HOLD_BEFORE_LEFT_MS
        val tap = !moved && !extraFingers && (leftArm == LeftArm.AUTO || (leftArm == LeftArm.HOLD && heldLongEnough))
        cancelButtons()
        if (server != null) {
            releaseOpposite(server)
            releaseLeft(server)
            if (tap) {
                pressLeft(server)
                releaseLeft(server)
            }
        }
        resetPointers()
    }

    private fun dropGesture() {
        cancelButtons()
        serverRef?.get()?.let {
            releaseOpposite(it)
            releaseLeft(it)
        }
        resetPointers()
    }

    private fun resetPointers() {
        phase = Phase.IDLE
        primaryId = -1
        extraFingers = false
        moved = false
        pairScroll = false
        oppositeDown = false
        lastSpan = -1f
        scrollAccum = 0f
        serverRef = null
    }

    private fun pinch(event: MotionEvent, xServer: XServer) {
        val distance = span(event)
        if (distance < 0f) return
        if (lastSpan < 0f) {
            lastSpan = distance
            return
        }
        // Level 5 matches the original notch. Higher levels need less finger travel.
        var delta = (distance - lastSpan) * (scrollSensitivity / SCROLL_SENSITIVITY_DEFAULT.toFloat())
        if (scrollInverted) delta = -delta
        scrollAccum += delta
        lastSpan = distance
        while (scrollAccum >= SCROLL_STEP_PX) {
            scrollAccum -= SCROLL_STEP_PX
            wheel(xServer, Pointer.Button.BUTTON_SCROLL_DOWN)
        }
        while (scrollAccum <= -SCROLL_STEP_PX) {
            scrollAccum += SCROLL_STEP_PX
            wheel(xServer, Pointer.Button.BUTTON_SCROLL_UP)
        }
    }

    private fun span(event: MotionEvent): Float {
        if (event.pointerCount < 2) return -1f
        return hypot(
            (event.getX(0) - event.getX(1)).toDouble(),
            (event.getY(0) - event.getY(1)).toDouble()
        ).toFloat()
    }

    private fun centroid(event: MotionEvent): FloatArray? {
        if (event.pointerCount < 2) return null
        return floatArrayOf(
            (event.getX(0) + event.getX(1)) / 2f,
            (event.getY(0) + event.getY(1)) / 2f
        )
    }

    private fun cancelButtons() {
        leftArm = LeftArm.NONE
        handler.removeCallbacks(commitLeft)
    }

    private fun movePointer(xServer: XServer, mapToGuest: GuestMapper, event: MotionEvent, index: Int) {
        if (index < 0 || index >= event.pointerCount) return
        val mapped = mapToGuest.map(event.getX(index), event.getY(index))
        placePointer(xServer, mapped[0], mapped[1])
    }

    private fun placePointer(xServer: XServer, x: Int, y: Int) {
        pendingX = clampX(xServer, x)
        pendingY = clampY(xServer, y)
        if (!xServer.isMouseDisabled()) xServer.injectPointerMove(pendingX, pendingY)
    }

    private fun clampX(xServer: XServer, x: Int): Int {
        val maxX = (xServer.screenInfo.width - 1).coerceAtLeast(0)
        return x.coerceIn(0, maxX)
    }

    private fun clampY(xServer: XServer, y: Int): Int {
        val maxY = (xServer.screenInfo.height - 1).coerceAtLeast(0)
        return y.coerceIn(0, maxY)
    }

    private fun pressLeft(xServer: XServer) {
        if (leftDown || xServer.isMouseDisabled()) return
        xServer.injectPointerButtonPress(autoButton)
        sendWin32Button(xServer, autoButton, true, 0)
        leftDown = true
    }

    private fun releaseLeft(xServer: XServer) {
        if (!leftDown || xServer.isMouseDisabled()) return
        xServer.injectPointerButtonRelease(autoButton)
        sendWin32Button(xServer, autoButton, false, 0)
        leftDown = false
    }

    private fun pressOpposite(xServer: XServer) {
        if (oppositeDown || xServer.isMouseDisabled()) return
        xServer.injectPointerButtonPress(oppositeButton())
        sendWin32Button(xServer, oppositeButton(), true, 0)
        oppositeDown = true
    }

    private fun releaseOpposite(xServer: XServer) {
        if (!oppositeDown) return
        oppositeDown = false
        if (!xServer.isMouseDisabled()) xServer.injectPointerButtonRelease(oppositeButton())
        sendWin32Button(xServer, oppositeButton(), false, 0)
    }

    private fun wheel(xServer: XServer, button: Pointer.Button) {
        if (xServer.isMouseDisabled()) return
        xServer.injectPointerButtonPress(button)
        xServer.injectPointerButtonRelease(button)
        val delta = if (button == Pointer.Button.BUTTON_SCROLL_UP) 120 else -120
        sendWin32Button(xServer, button, true, delta)
    }

    // Relative mode already forwards the X button into WinHandler. Sending it
    // again would click twice. A zero delta presses the button without moving.
    private fun sendWin32Button(xServer: XServer, button: Pointer.Button, down: Boolean, wheelDelta: Int) {
        if (!win32Buttons || xServer.isRelativeMouseMovement()) return
        val handler = xServer.winHandler ?: return
        val flags = MouseEventFlags.getFlagFor(button, down)
        if (flags == 0) return
        handler.mouseEvent(flags, 0, 0, wheelDelta)
    }
}
