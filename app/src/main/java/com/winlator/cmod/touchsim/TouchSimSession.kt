package com.winlator.cmod.touchsim

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import com.winlator.cmod.xserver.Pointer
import com.winlator.cmod.xserver.XServer
import java.lang.ref.WeakReference

fun interface GuestMapper {
    fun map(x: Float, y: Float): IntArray
}

/**
 * Absolute touch-to-pointer gestures. The pointer jumps on contact.
 * With autoclick, a one-finger tap is a left click and a hold drags.
 * Without it, the left button waits until the finger has stayed down.
 * A second finger is a right click at the first finger, so the left button
 * comes up first. Extra fingers often arrive a frame later, so a button is
 * not committed until that short gap passes; a third finger cancels it.
 */
object TouchSimSession {
    private const val HOLD_BEFORE_LEFT_MS = 200L
    private const val FINGER_SLACK_MS = 40L

    private enum class Phase { IDLE, ONE, MULTI }
    private enum class LeftArm { NONE, AUTO, HOLD }

    private val handler = Handler(Looper.getMainLooper())
    private var serverRef: WeakReference<XServer>? = null
    private var active = false
    private var autoClick = true
    private var phase = Phase.IDLE
    private var primaryId = -1
    private var leftDown = false
    private var autoButton = Pointer.Button.BUTTON_LEFT
    private var leftArm = LeftArm.NONE
    private var extraFingers = false
    private var pendingRight = false
    private var pendingX = 0
    private var pendingY = 0
    private var rightX = 0
    private var rightY = 0

    private val commitLeft = Runnable {
        val server = serverRef?.get() ?: return@Runnable
        if (leftArm == LeftArm.NONE || phase != Phase.ONE || extraFingers) return@Runnable
        leftArm = LeftArm.NONE
        pressLeft(server)
    }

    private val fireRight = Runnable {
        val server = serverRef?.get() ?: return@Runnable
        if (!pendingRight || extraFingers) {
            pendingRight = false
            return@Runnable
        }
        pendingRight = false
        clickRight(server)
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
    fun setAutoButtonRight(right: Boolean) {
        val next = if (right) Pointer.Button.BUTTON_RIGHT else Pointer.Button.BUTTON_LEFT
        if (next == autoButton) return
        val server = serverRef?.get()
        val wasDown = leftDown
        if (wasDown && server != null) releaseLeft(server)
        autoButton = next
        if (wasDown && server != null) pressLeft(server)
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
            event.pointerCount == 2 -> armRight(event, xServer, mapToGuest)
            else -> trackOneFinger(event, xServer, mapToGuest)
        }
    }

    private fun onPointerDown(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        when {
            event.pointerCount >= 3 -> suppress(xServer)
            event.pointerCount == 2 && !extraFingers -> armRight(event, xServer, mapToGuest)
        }
    }

    private fun onMove(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        if (phase != Phase.ONE || event.pointerCount != 1) return
        val index = event.findPointerIndex(primaryId)
        if (index < 0) return
        movePointer(xServer, mapToGuest, event, index)
    }

    private fun onPointerUp(event: MotionEvent) {
        val remaining = event.pointerCount - 1
        when {
            remaining <= 0 -> endGesture()
            remaining >= 2 -> phase = Phase.MULTI
            else -> {
                val keepIndex = if (event.actionIndex == 0) 1 else 0
                if (keepIndex < event.pointerCount) primaryId = event.getPointerId(keepIndex)
                // The button choice already happened. The finger still down only
                // keeps the pointer under it.
                leftArm = LeftArm.NONE
                handler.removeCallbacks(commitLeft)
                phase = Phase.ONE
            }
        }
    }

    private fun trackOneFinger(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        cancelButtons()
        releaseLeft(xServer)
        phase = Phase.ONE
        movePointer(xServer, mapToGuest, event, 0)
        leftArm = if (autoClick) LeftArm.AUTO else LeftArm.HOLD
        val delay = if (autoClick) FINGER_SLACK_MS else HOLD_BEFORE_LEFT_MS
        handler.postDelayed(commitLeft, delay)
    }

    private fun armRight(event: MotionEvent, xServer: XServer, mapToGuest: GuestMapper) {
        cancelButtons()
        releaseLeft(xServer)
        val index = event.findPointerIndex(primaryId).let { if (it >= 0) it else 0 }
        movePointer(xServer, mapToGuest, event, index)
        rightX = pendingX
        rightY = pendingY
        phase = Phase.MULTI
        if (extraFingers) return
        pendingRight = true
        handler.postDelayed(fireRight, FINGER_SLACK_MS)
    }

    private fun suppress(xServer: XServer) {
        extraFingers = true
        pendingRight = false
        cancelButtons()
        releaseLeft(xServer)
        phase = Phase.MULTI
    }

    private fun endGesture() {
        val server = serverRef?.get()
        val tap = leftArm == LeftArm.AUTO && !extraFingers
        val right = pendingRight && !extraFingers
        cancelButtons()
        pendingRight = false
        if (server != null) {
            releaseLeft(server)
            if (tap) {
                pressLeft(server)
                releaseLeft(server)
            }
            if (right) clickRight(server)
        }
        phase = Phase.IDLE
        primaryId = -1
        extraFingers = false
        serverRef = null
    }

    private fun dropGesture() {
        cancelButtons()
        pendingRight = false
        serverRef?.get()?.let { releaseLeft(it) }
        phase = Phase.IDLE
        primaryId = -1
        extraFingers = false
        serverRef = null
    }

    private fun cancelButtons() {
        leftArm = LeftArm.NONE
        pendingRight = false
        handler.removeCallbacks(commitLeft)
        handler.removeCallbacks(fireRight)
    }

    private fun movePointer(xServer: XServer, mapToGuest: GuestMapper, event: MotionEvent, index: Int) {
        if (index < 0 || index >= event.pointerCount) return
        val mapped = mapToGuest.map(event.getX(index), event.getY(index))
        pendingX = clampX(xServer, mapped[0])
        pendingY = clampY(xServer, mapped[1])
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
        leftDown = true
    }

    private fun releaseLeft(xServer: XServer) {
        if (!leftDown || xServer.isMouseDisabled()) return
        xServer.injectPointerButtonRelease(autoButton)
        leftDown = false
    }

    private fun clickRight(xServer: XServer) {
        if (xServer.isMouseDisabled()) return
        xServer.injectPointerMove(rightX, rightY)
        xServer.injectPointerButtonPress(Pointer.Button.BUTTON_RIGHT)
        xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT)
    }
}
