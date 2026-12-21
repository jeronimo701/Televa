package ru.jeronimo701.evatv

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/** A non-interactive layer above scrolling shelves. Geometry is sampled in the fixed viewport. */
internal class ShelfFocus(private val viewport:FrameLayout,private val scroll:ViewGroup,private val accent:Int) :
    View.OnAttachStateChangeListener,ViewTreeObserver.OnGlobalFocusChangeListener,ViewTreeObserver.OnPreDrawListener {
    private val dp=viewport.resources.displayMetrics.density
    private val box=RectF()
    private val from=RectF()
    private val to=RectF()
    private val anchor=IntArray(2)
    private val at=IntArray(2)
    private val visible=Rect()
    private var target:View?=null
    private var fraction=1f
    private var observer:ViewTreeObserver?=null
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE}
    private val localClip=RectF()
    private val layer=object:View(viewport.context){
        override fun onDraw(canvas:Canvas){
            if(box.isEmpty||!hasWindowFocus())return
            val saved=canvas.save()
            canvas.clipRect(localClip)
            paint.color=Color.argb(230,0,0,0)
            paint.strokeWidth=5f*dp
            canvas.drawRoundRect(box,12f*dp,12f*dp,paint)
            paint.color=accent
            paint.strokeWidth=3f*dp
            canvas.drawRoundRect(box,12f*dp,12f*dp,paint)
            canvas.restoreToCount(saved)
        }
        override fun onWindowFocusChanged(hasWindowFocus:Boolean){
            super.onWindowFocusChanged(hasWindowFocus)
            invalidate()
        }
    }.apply{
        isFocusable=false
        isClickable=false
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val motion=ValueAnimator.ofFloat(0f,1f).apply{
        duration=150L
        interpolator=DecelerateInterpolator()
        addUpdateListener{fraction=it.animatedValue as Float;refresh()}
    }
    init{
        viewport.addView(layer,FrameLayout.LayoutParams(-1,-1))
        viewport.addOnAttachStateChangeListener(this)
        if(viewport.isAttachedToWindow)onViewAttachedToWindow(viewport)
    }
    override fun onViewAttachedToWindow(v:View){
        viewport.viewTreeObserver.also{
            observer=it
            it.addOnGlobalFocusChangeListener(this)
            it.addOnPreDrawListener(this)
        }
        syncTarget()
        refresh()
    }
    override fun onViewDetachedFromWindow(v:View){
        observer?.takeIf{it.isAlive}?.let{
            it.removeOnGlobalFocusChangeListener(this)
            it.removeOnPreDrawListener(this)
        }
        observer=null
        motion.cancel()
        target=null
        fraction=1f
        clear()
    }
    override fun onGlobalFocusChanged(oldFocus:View?,newFocus:View?){
        syncTarget()
        refresh()
    }
    override fun onPreDraw():Boolean{
        // Reconcile actual Android focus in case a recycled view missed a listener update.
        syncTarget()
        refresh()
        return true
    }
    private fun syncTarget(){
        val next=scroll.findFocus()?.let(::markedAncestor)?.takeIf{it.isAttachedToWindow&&it.isShown}
        if(next===target)return
        motion.cancel()
        val slide=next!=null&&target?.isAttachedToWindow==true&&!box.isEmpty
        if(slide)from.set(box)
        target=next
        fraction=if(slide)0f else 1f
        if(slide)motion.start()
        layer.invalidate()
    }
    private fun markedAncestor(child:View):View?{
        var current:View?=child
        while(current!=null&&current!==scroll){
            if(current.tag==MARK)return current
            current=current.parent as? View
        }
        return null
    }
    private fun clear(){
        if(!box.isEmpty){box.setEmpty();layer.invalidate()}
    }
    private fun refresh(){
        val child=target
        if(child==null||!child.isAttachedToWindow||!child.isShown||child.width==0||
            !child.getGlobalVisibleRect(visible)||!scroll.getGlobalVisibleRect(visible)){
            clear()
            return
        }
        layer.getLocationOnScreen(anchor)
        child.getLocationOnScreen(at)
        val x=(at[0]-anchor[0]).toFloat()
        val y=(at[1]-anchor[1]).toFloat()
        val gap=2.5f*dp
        to.set(x+gap,y+gap,x+child.width-gap,y+child.height-gap)
        // A gap between distant rows or a long swipe is not a destination for the highlight.
        val sameViewport=from.bottom>0&&from.top<layer.height &&
            kotlin.math.abs(to.centerY()-from.centerY())<layer.height*.60f
        val step=if(sameViewport)fraction else 1f
        fun mix(a:Float,b:Float)=a+(b-a)*step
        val l=mix(from.left,to.left);val t=mix(from.top,to.top)
        val r=mix(from.right,to.right);val b=mix(from.bottom,to.bottom)
        scroll.getLocationOnScreen(at)
        val cx=(at[0]-anchor[0]).toFloat();val cy=(at[1]-anchor[1]).toFloat()
        val cr=cx+scroll.width;val cb=cy+scroll.height
        if(box.left!=l||box.top!=t||box.right!=r||box.bottom!=b||
            localClip.left!=cx||localClip.top!=cy||localClip.right!=cr||localClip.bottom!=cb){
            box.set(l,t,r,b)
            localClip.set(cx,cy,cr,cb)
            layer.invalidate()
        }
    }
    companion object { const val MARK="evatv_shelf_card" }
}
