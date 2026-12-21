package ru.jeronimo701.evatv

import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration

/** Handles TV remotes that send repeats and remotes that only send down/up. */
internal class ChannelHold(private val view: View) : View.OnKeyListener, View.OnAttachStateChangeListener {
    private var heldKey = KeyEvent.KEYCODE_UNKNOWN
    private var longPressed = false
    private val timeout = Runnable { performLongPress() }

    init {
        view.setOnKeyListener(this)
        view.addOnAttachStateChangeListener(this)
        view.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) cancel() }
    }

    override fun onKey(v: View, keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER &&
            keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER && keyCode != KeyEvent.KEYCODE_BUTTON_A) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    cancel()
                    heldKey = keyCode
                    view.isPressed = true
                    view.postDelayed(timeout, ViewConfiguration.getLongPressTimeout().toLong())
                } else if (event.isLongPress && heldKey == keyCode) {
                    performLongPress()
                }
                true
            }
            KeyEvent.ACTION_UP -> {
                if (heldKey == keyCode && !event.isCanceled && !longPressed &&
                    event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) performLongPress()
                val click = heldKey == keyCode && !longPressed && !event.isCanceled && view.hasFocus()
                cancel()
                if (click) view.performClick()
                true
            }
            else -> false
        }
    }

    private fun performLongPress() {
        if (heldKey == KeyEvent.KEYCODE_UNKNOWN || longPressed || !view.hasFocus() ||
            !view.hasWindowFocus() || !view.isShown || !view.isEnabled || !view.isLongClickable) return
        longPressed = true
        view.isPressed = false
        view.performLongClick()
    }

    fun cancel() {
        view.removeCallbacks(timeout)
        heldKey = KeyEvent.KEYCODE_UNKNOWN
        longPressed = false
        view.isPressed = false
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = cancel()
}
