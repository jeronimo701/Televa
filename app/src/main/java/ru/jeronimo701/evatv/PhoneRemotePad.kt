package ru.jeronimo701.evatv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt

/** Touch-only overlay for testing the TV controls on a phone. */
internal class PhoneRemotePad(
    context: Context,
    private val colors: TvColors,
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    onKey: (Int) -> Unit,
    onDirectionalHold: (Int,Int) -> Boolean,
    onDrag: (Int,Int) -> Unit,
) : FrameLayout(context) {

    private enum class Icon { REMOTE, COLLAPSE, GRIP, UP, DOWN, LEFT, RIGHT, OK, BACK, MENU }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private val cell = dp(46)

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (expanded) {
            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = capsule(0xBD30332A.toInt(), 0xE11A1D18.toInt(), 0x4FE6E0CE)
            }
            fun controls(vararg views: View?) = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                for (view in views) {
                    addView(view ?: View(context), LinearLayout.LayoutParams(cell, cell))
                }
            }
            fun key(icon: Icon, label: String, code: Int) = PadButton(icon, label) { onKey(code) }.apply{
                if(code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT){
                    var held=false
                    setOnTouchListener{view,event->
                        when(event.actionMasked){
                            android.view.MotionEvent.ACTION_DOWN -> {
                                held=onDirectionalHold(code,event.actionMasked)
                                if(held)view.isPressed=true
                                held
                            }
                            android.view.MotionEvent.ACTION_UP,android.view.MotionEvent.ACTION_CANCEL -> {
                                if(!held)false else{
                                    held=false;view.isPressed=false;onDirectionalHold(code,event.actionMasked);true
                                }
                            }
                            else -> held
                        }
                    }
                    addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
                        override fun onViewAttachedToWindow(v:View)=Unit
                        override fun onViewDetachedFromWindow(v:View){
                            if(held){held=false;onDirectionalHold(code,android.view.MotionEvent.ACTION_CANCEL)}
                        }
                    })
                }
            }
            val grip=PadButton(Icon.GRIP,"Переместить пульт"){}.apply{
                canDrag(this,onDrag,performTap=false)
            }
            body.addView(controls(grip, key(Icon.UP, "Вверх", KeyEvent.KEYCODE_DPAD_UP),
                PadButton(Icon.COLLAPSE, "Свернуть пульт") { onExpanded(false) }))
            body.addView(controls(key(Icon.LEFT, "Влево", KeyEvent.KEYCODE_DPAD_LEFT),
                key(Icon.OK, "ОК", KeyEvent.KEYCODE_DPAD_CENTER),
                key(Icon.RIGHT, "Вправо", KeyEvent.KEYCODE_DPAD_RIGHT)))
            body.addView(controls(key(Icon.BACK, "Назад", KeyEvent.KEYCODE_BACK),
                key(Icon.DOWN, "Вниз", KeyEvent.KEYCODE_DPAD_DOWN),
                key(Icon.MENU, "Меню", KeyEvent.KEYCODE_MENU)))
            addView(body, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM))
        } else {
            val collapsed=PadButton(Icon.REMOTE,"Открыть экранный пульт"){onExpanded(true)}
            canDrag(collapsed,onDrag,performTap=true)
            addView(collapsed,LayoutParams(cell,cell,Gravity.END or Gravity.BOTTOM))
        }
    }

    private fun canDrag(view:View,relocate:(Int,Int)->Unit,performTap:Boolean){
        val slop=android.view.ViewConfiguration.get(context).scaledTouchSlop
        var x=0f;var y=0f;var dragging=false
        view.setOnTouchListener { target,event ->
            when(event.actionMasked){
                android.view.MotionEvent.ACTION_DOWN -> {
                    dragging=false;x=event.rawX;y=event.rawY;target.isPressed=true;true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx=event.rawX-x;val dy=event.rawY-y
                    if(dragging||kotlin.math.abs(dx)>slop||kotlin.math.abs(dy)>slop){
                        dragging=true;target.isPressed=false;x=event.rawX;y=event.rawY
                        relocate(dx.roundToInt(),dy.roundToInt())
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    target.isPressed=false
                    if(performTap&&!dragging)target.performClick()
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {target.isPressed=false;true}
                else -> true
            }
        }
    }

    private fun capsule(top: Int, bottom: Int, edge: Int) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), edge)
        }

    private inner class PadButton(private val icon: Icon, label: String, action: () -> Unit) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init {
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = label
            val featured = icon == Icon.REMOTE || icon == Icon.OK
            val surface = capsule(
                if (featured) 0xD742463A.toInt() else 0x69474B40,
                if (featured) 0xE52B3026.toInt() else 0x63292F26,
                if (featured) ((colors.accent and 0xFFFFFF) or 0x6B000000) else 0x35E2DED1,
            )
            background = RippleDrawable(
                ColorStateList.valueOf((colors.accent and 0xFFFFFF) or 0x50000000),
                InsetDrawable(surface, dp(3)), null,
            )
            setOnClickListener { action() }
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = android.widget.Button::class.java.name
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val size = minOf(width, height, dp(22)).toFloat()
            val restore = canvas.save()
            canvas.translate((width - size) / 2, (height - size) / 2)
            canvas.scale(size / 24f, size / 24f)
            pen.color = if (icon == Icon.OK) colors.accent else Color.rgb(247, 245, 238)
            pen.style = Paint.Style.STROKE
            pen.strokeCap = Paint.Cap.ROUND
            pen.strokeJoin = Paint.Join.ROUND
            pen.strokeWidth = 2f
            fun line(a: Float, b: Float, c: Float, d: Float) = canvas.drawLine(a, b, c, d, pen)
            fun up() { line(6f, 14.5f, 12f, 8.5f); line(12f, 8.5f, 18f, 14.5f) }
            when (icon) {
                Icon.UP -> up()
                Icon.RIGHT -> { canvas.rotate(90f, 12f, 12f); up() }
                Icon.DOWN -> { canvas.rotate(180f, 12f, 12f); up() }
                Icon.LEFT -> { canvas.rotate(270f, 12f, 12f); up() }
                Icon.OK -> {
                    pen.style = Paint.Style.FILL
                    pen.textAlign = Paint.Align.CENTER
                    pen.textSize = 12.8f
                    pen.isFakeBoldText = true
                    val fm = pen.fontMetrics
                    canvas.drawText("OK", 12f, 12f - (fm.ascent + fm.descent) / 2f, pen)
                }
                Icon.BACK -> {
                    line(4.5f, 12f, 19.5f, 12f)
                    line(4.5f, 12f, 10f, 6.5f)
                    line(4.5f, 12f, 10f, 17.5f)
                }
                Icon.MENU -> for (y in floatArrayOf(7f, 12f, 17f)) line(5f, y, 19f, y)
                Icon.GRIP -> {
                    pen.style=Paint.Style.FILL
                    for(x in floatArrayOf(9f,15f))for(y in floatArrayOf(6f,12f,18f))
                        canvas.drawCircle(x,y,1.45f,pen)
                }
                Icon.COLLAPSE -> line(6f, 12f, 18f, 12f)
                Icon.REMOTE -> {
                    rect.set(6f, 2.2f, 18f, 21.8f)
                    canvas.drawRoundRect(rect, 3.4f, 3.4f, pen)
                    canvas.drawCircle(12f, 8.5f, 2.05f, pen)
                    pen.style = Paint.Style.FILL
                    canvas.drawCircle(9.8f, 15f, 1.1f, pen)
                    canvas.drawCircle(14.2f, 15f, 1.1f, pen)
                }
            }
            canvas.restoreToCount(restore)
        }
    }
}
