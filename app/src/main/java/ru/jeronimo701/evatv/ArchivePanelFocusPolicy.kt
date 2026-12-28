package ru.jeronimo701.evatv

/** Presentation-only rules. Never handles key events, clicks, or seeks. */
internal object ArchivePanelFocusPolicy {
    fun legacyHints(archive:Boolean)=!archive
    fun focusedDescription(archive:Boolean,timeline:Boolean,action:String?):String? =
        if(!archive)null else if(timeline)"Перемотка" else action?.takeIf{it.isNotBlank()}
    fun touchShortcuts(archive:Boolean,touch:Boolean,classic:Boolean)=archive&&touch&&classic
    const val REMAINDER_COLOR=0x53D5D6CC
    fun elapsedColor(accent:Int)=accent
    fun chevronColor(accent:Int):Int {
        fun linear(shift:Int):Double {
            val c=(accent ushr shift and 255)/255.0
            return if(c<=.04045)c/12.92 else Math.pow((c+.055)/1.055,2.4)
        }
        val luminosity=.2126*linear(16)+.7152*linear(8)+.0722*linear(0)
        return if(luminosity>=.179)0xFF18120D.toInt() else 0xFFFFFFFF.toInt()
    }
    const val BUBBLE_SP=18f
    const val BUBBLE_RAIL_DP=36
    const val FOCUSED_HALO_WIDTH_DP=44
    const val FOCUSED_HALO_HEIGHT_DP=34
    const val THUMB_EDGE_DP=22
    fun bubbleTextPx(desired:Float,naturalWidth:Float,available:Int):Float{
        if(desired<=0f)return 1f
        if(naturalWidth<=0f||available>=naturalWidth)return desired
        return (desired*available.coerceAtLeast(1)/naturalWidth).coerceIn(1f,desired.coerceAtLeast(1f))
    }
    fun progressLevel(progress:Int,max:Int):Int=if(max<=0)0 else ((progress.coerceIn(0,max).toLong()*10000L)/max).toInt()
    fun elapsedWidth(width:Float,level:Int):Float=width.coerceAtLeast(0f)*level.coerceIn(0,10000)/10000f
    fun captionLeft(railWidth:Int,labelWidth:Int,center:Float):Float{
        val w=railWidth.coerceAtLeast(0)
        val label=labelWidth.coerceAtLeast(0)
        return ((center.takeIf{it.isFinite()}?:0f)-label/2f).coerceIn(0f,(w-label).coerceAtLeast(0).toFloat())
    }
    const val MORPH_DURATION_MS=180L
    fun morphSize(idle:Int,focused:Int,fraction:Float):Float=idle+(focused-idle)*fraction.coerceIn(0f,1f)
    fun morphAlpha(alpha:Int,fraction:Float):Int=(alpha.coerceIn(0,255)*fraction.coerceIn(0f,1f)).toInt()
    fun morphDuration(start:Float,target:Float):Long=(MORPH_DURATION_MS*kotlin.math.abs(start.coerceIn(0f,1f)-target.coerceIn(0f,1f))).toLong().coerceAtLeast(1L)
    const val CLICK_DURATION_MS=180L
    fun clickScale(from:Float,time:Float):Float {
        val t=time.coerceIn(0f,1f)
        val start=from.coerceIn(.95f,1f)
        return if(t<=1f/3f){val x=t*3f;start+(.95f-start)*(1f-(1f-x)*(1f-x))}
            else {val x=(t-1f/3f)*1.5f;.95f+.05f*(1f-(1f-x)*(1f-x))}
    }
    fun smoothSeek(manual:Boolean,dragging:Boolean,shown:Boolean,animations:Boolean)=manual&&!dragging&&shown&&animations
    fun trackDp(focused:Boolean)=if(focused)8 else 4
    fun thumbDp(focused:Boolean)=if(focused)38 else 14
    fun thumbHeightDp(focused:Boolean)=if(focused)28 else 14
    const val DOCK_TRACK_ROW_DP=40
    data class ChevronGeometry(val center:Float,val halfWidth:Float,val halfHeight:Float,val stroke:Float){
        val innerGap:Float get()=2f*(center-halfWidth)-stroke
        fun edgeMargin(bodyWidth:Float)=bodyWidth/2f-center-halfWidth-stroke/2f
    }
    /** At final 38x28dp: visible glyph width 7dp, centre gap8dp, margins8dp; round cap included. */
    fun chevronGeometry(width:Float,height:Float):ChevronGeometry {
        val w=width.coerceAtLeast(0f);val h=height.coerceAtLeast(0f)
        val stroke=h*(1.8f/28f)
        val halfWidth=w*(2.6f/38f)
        val center=(w*(8f/38f)+stroke)/2f+halfWidth
        return ChevronGeometry(center,halfWidth,h*(4.7f/28f),stroke)
    }
    fun bubbleLeft(width:Int,bubbleWidth:Int,leftPadding:Int,rightPadding:Int,fraction:Float,rtl:Boolean):Float {
        val w=width.coerceAtLeast(0)
        val left=leftPadding.coerceIn(0,w)
        val right=rightPadding.coerceIn(0,w-left)
        val f=fraction.takeIf{it.isFinite()}?.coerceIn(0f,1f)?:0f
        val centre=left+(w-left-right)*(if(rtl)1f-f else f)
        return (centre-bubbleWidth.coerceAtLeast(0)/2f).coerceIn(0f,(w-bubbleWidth.coerceAtLeast(0)).coerceAtLeast(0).toFloat())
    }
}
