
package ru.jeronimo701.evatv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.animation.DecelerateInterpolator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class PlaybackPanelTuning(val percent:Int=100,val left:Int=0,val right:Int=0,val gapDp:Int=PlaybackPanelGeometry.DEFAULT_DOCK_GAP_DP,val outlined:Boolean=true)

/** Full-width, bottom-anchored playback controls for D-pad, keyboard and touch. */
class TvPlaybackPanel(
    context: Context,
    private val onAction: (Action) -> Unit,
    private val onSeek: (Long) -> Unit,
    private val accent: Int = Color.rgb(174, 221, 255),
    private val onRecent: () -> Unit = {},
    private val onNowNext: () -> Unit = {},
    private val style: Style = Style.STANDARD,
    panelOpacity: Int? = null,
    tuning: PlaybackPanelTuning = PlaybackPanelTuning(),
) : LinearLayout(context) {
    enum class Style { STANDARD, SPLIT, DOCK }
    enum class Action {
        PLAY_PAUSE, PREVIOUS, NEXT, BACK_10, FORWARD_30, FROM_START, CHANNELS, GUIDE, DESCRIPTION, TOGGLE_FIT, SETTINGS, GO_LIVE,
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
    private var userOpacity = panelOpacity?.coerceIn(0,100)
    private var presentation = tuning
    private var measuredPercent=PlaybackPanelGeometry.clampScale(tuning.percent)
    private fun scale() = measuredPercent/100f
    private fun captionScale()=if(style==Style.DOCK)minOf(scale(),1.4f) else scale()
    private fun captionHeight(value:Int)=(dp(value)*captionScale()).roundToInt().coerceAtLeast(1)
    private fun sized(value:Int) = (dp(value)*scale()).roundToInt().coerceAtLeast(1)
    private fun inset(width:Int,value:Int) = width*value.coerceIn(0,24)/100
    private val icons = Action.values().associateWith { IconView(it) }
    private val actions = IconRows()
    private lateinit var controlsGlass:LinearLayout
    private val altTitle = text(30f).apply {
        setTypeface(typeface,android.graphics.Typeface.BOLD)
        ellipsize=TextUtils.TruncateAt.END
        setShadowLayer(dp(3).toFloat(),0f,dp(1).toFloat(),Color.BLACK)
    }
    private val altStream = text(12f).apply {
        setTextColor(Color.rgb(228,230,222))
        ellipsize=TextUtils.TruncateAt.END
        setShadowLayer(dp(3).toFloat(),0f,dp(1).toFloat(),Color.BLACK)
    }
    private val altMeta = LinearLayout(context).apply {
        orientation=VERTICAL
        gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(5),0,dp(5),0)
        addView(altTitle,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        addView(altStream,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        visibility=View.GONE
    }
    private val streamLabel = text(11f).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        setTextColor(Color.rgb(222, 222, 213))
        background = glassCapsule(0x553B3C34, 0x50232924, 0x28E0DED0)
        setPadding(dp(7), dp(3), dp(7), dp(3))
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    private val directions = text(12f).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(227, 227, 221))
        setShadowLayer(dp(3).toFloat(),0f,dp(1).toFloat(),Color.BLACK)
        setPadding(dp(2), dp(5), dp(2), dp(3))
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    private fun quickShortcut(label:String, above:Boolean) = text(12f).apply {
        text = label
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        textSize = 12f*captionScale()
        minHeight = captionHeight(if(style==Style.STANDARD)32 else 24)
        if(style == Style.STANDARD) {
            val r = dp(13).toFloat()
            val plate = glassCapsule(0x883B3C34.toInt(), 0x78232924, 0x42D4D2BC).apply {
                cornerRadii = if (above) floatArrayOf(r,r,r,r,0f,0f,0f,0f)
                    else floatArrayOf(0f,0f,0f,0f,r,r,r,r)
            }
            background = InsetDrawable(plate,0,if(above)0 else -dp(2),0,if(above)-dp(2) else 0)
        }else setShadowLayer(dp(3).toFloat(),0f,dp(1).toFloat(),Color.BLACK)
        setPadding(dp(12),dp(2),dp(12),dp(2))
        // Keep the classic touch affordance. The alternate layouts use legends only.
        if(style==Style.STANDARD){
            setOnClickListener{if(above)onNowNext() else onRecent()}
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }else {
            isClickable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        isFocusable=false
        isFocusableInTouchMode=false
    }
    private val nowShortcut = quickShortcut("↑  Сейчас / Далее",true)
    private val recentShortcut = quickShortcut("↓  Недавние каналы",false)
    private val elapsed = timeCapsule()
    private val total = timeCapsule()
    private val timeline = SeekBar(context).apply {
        id = View.generateViewId()
        this.max = 1000
        isFocusable = true
        progressTintList = ColorStateList.valueOf(accent)
        progressBackgroundTintList = ColorStateList.valueOf(0x53D5D6CC)
        thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(Color.WHITE, accent),
        )
        contentDescription = "Позиция воспроизведения"
        minimumHeight = dp(if(style==Style.DOCK)36 else 44)
        if(style==Style.DOCK) {
            setPadding(dp(6),0,dp(6),0)
        }
    }
    private val seekRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(elapsed, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(timeline, LayoutParams(0, if(style==Style.DOCK)dp(38) else LayoutParams.WRAP_CONTENT, 1f))
        addView(total, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    private var duration = 0L
    private var dragging = false
    private var playing = false
    private var cropped = false

    private fun hasDecorativeStroke()=PlaybackPanelEdge.outlined(style!=Style.STANDARD,presentation.outlined)

    private fun panelGlass(defaultTop:Int,defaultBottom:Int,defaultEdge:Int):Drawable {
        val opacity=userOpacity
        val (top,bottom,edge)=if(opacity==null) Triple(defaultTop,defaultBottom,defaultEdge)
            else {
                val alpha=(239*opacity/100) shl 24
                val border=(64*opacity/100) shl 24
                Triple(alpha or 0x0a0a0a,alpha or 0x0a0a0a,border or 0xB3B3A8)
            }
        if(hasDecorativeStroke())return glassCapsule(top,bottom,edge).apply{cornerRadius=dp(18).toFloat()}
        // Soften the glass boundary itself, without sampling or blurring the video.
        val upper=PlaybackPanelEdge.layerAlphas(top ushr 24)
        val lower=PlaybackPanelEdge.layerAlphas(bottom ushr 24)
        return LayerDrawable(Array<Drawable>(upper.size){i->
            val inset=dp(i)
            val fill=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(
                (top and 0xFFFFFF) or (upper[i] shl 24),(bottom and 0xFFFFFF) or (lower[i] shl 24)
            )).apply{cornerRadius=(dp(18)-inset).toFloat()}
            if(inset==0)fill else InsetDrawable(fill,inset)
        }).apply{setPaddingMode(LayerDrawable.PADDING_MODE_STACK)}
    }

    fun setPanelOpacity(percent:Int?) {
        userOpacity=percent?.coerceIn(0,100)
        actions.refreshGlass()
    }

    fun setTuning(value:PlaybackPanelTuning) {
        if(presentation==value)return
        val edgeChanged=presentation.outlined!=value.outlined
        presentation=value
        if(edgeChanged){actions.refreshGlass();icons.values.forEach{it.refreshStroke()}}
        updateMeasuredScale(PlaybackPanelGeometry.clampScale(value.percent))
        actions.requestLayout()
        actions.invalidate()
        requestLayout()
    }

    private fun updateMeasuredScale(percent:Int){
        if(measuredPercent==percent)return
        measuredPercent=percent
        val labelScale=captionScale()
        for(label in listOf(nowShortcut,recentShortcut)){
            label.textSize=12f*labelScale
            label.minHeight=captionHeight(if(style==Style.STANDARD)32 else 24)
            label.forceLayout()
        }
        altTitle.textSize=30f*labelScale
        altStream.textSize=12f*labelScale
        directions.textSize=12f*labelScale
        streamLabel.textSize=11f*labelScale
        elapsed.textSize=13f*labelScale
        total.textSize=13f*labelScale
        actions.forceLayout()
        (actions.parent as? View)?.forceLayout()
        controlsGlass.forceLayout()
        seekRow.forceLayout()
        icons.values.forEach(View::invalidate)
    }

    private fun glassCapsule(top: Int, bottom: Int, edge: Int) = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom),
    ).apply {
        cornerRadius = dp(13).toFloat()
        setStroke(dp(1), edge)
    }

    private fun timeCapsule() = text(13f).apply {
        setTextColor(Color.rgb(237, 236, 227))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = glassCapsule(0x44383A32, 0x441F241E, 0x29E0DED0)
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        val wide = resources.configuration.smallestScreenWidthDp >= 600
        val edge = dp(if (wide) 16 else if(style==Style.SPLIT)8 else 4)
        val inset = dp(5)
        val side = edge + dp(if (wide) 5 else 0)
        setPadding(side, dp(2), side, inset + dp(2))
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        fun shortcut(view: View) {
            addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
        if(style==Style.STANDARD){
            // Keep the HUD outside the joined shortcut/control plates.
            addView(directions,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
            addView(streamLabel,LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT).apply{
                gravity=Gravity.END
                marginEnd=dp(9);bottomMargin=dp(2)
            })
        }
        shortcut(nowShortcut)
        controlsGlass = LinearLayout(context).apply{
            orientation=VERTICAL
            clipChildren=false
            clipToPadding=false
            if(style==Style.STANDARD){
                // The upper shortcut's drawable extends behind this plate, like the lower shortcut.
                setPadding(dp(4),0,dp(4),dp(2))
                elevation=dp(2).toFloat()
            }
            val timelineLayout=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{
                marginStart=dp(6);marginEnd=dp(6)
            }
            if(style==Style.DOCK) addView(seekRow,timelineLayout)
            val lower=if(style==Style.DOCK)DockLine() else actions
            addView(lower,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
            if(style==Style.STANDARD)addView(seekRow,timelineLayout)
        }
        icons.values.forEach { actions.addView(it) }
        addView(controlsGlass,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        shortcut(recentShortcut)
        if(style==Style.SPLIT){
            // Keep both time capsules on their own seek row, below the remote hint.
            addView(seekRow,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply{
                marginStart=dp(7);marginEnd=dp(7);topMargin=dp(4)
            })
        }
        timeline.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                dragging = false
                if (duration > 0) onSeek(timeFor(seekBar.progress))
            }
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || duration <= 0) return
                val at = timeFor(progress)
                elapsed.text = clock(at)
                if (!dragging) onSeek(at) // D-pad, keyboard or accessibility action.
            }
        })
        altTitle.textSize=30f*captionScale()
        altStream.textSize=12f*captionScale()
        directions.textSize=12f*captionScale()
        streamLabel.textSize=11f*captionScale()
        elapsed.textSize=13f*captionScale()
        total.textSize=13f*captionScale()
        update(false, false, false, 0L, 0L)
    }

    private fun measureContent(percent:Int,widthMeasureSpec:Int,heightMeasureSpec:Int):Int {
        updateMeasuredScale(percent)
        if (View.MeasureSpec.getMode(widthMeasureSpec) != View.MeasureSpec.UNSPECIFIED) {
            val inner = (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            for(legend in listOf(nowShortcut,recentShortcut)){
                legend.layoutParams.width=if(style==Style.STANDARD)(inner*.90f).roundToInt() else LayoutParams.WRAP_CONTENT
                if(style!=Style.STANDARD){
                    val cap=minOf(inner,sized(210))
                    if(legend.maxWidth!=cap)legend.maxWidth=cap
                }
            }
        }
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        return measuredHeight
    }

    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val requested=PlaybackPanelGeometry.clampScale(presentation.percent)
        val mode=View.MeasureSpec.getMode(heightMeasureSpec)
        if(mode==View.MeasureSpec.UNSPECIFIED){
            measureContent(requested,widthMeasureSpec,heightMeasureSpec)
            return
        }
        val natural=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
        val available=View.MeasureSpec.getSize(heightMeasureSpec)
        val fitting=PlaybackPanelGeometry.fitScale(requested,available){percent->
            measureContent(percent,widthMeasureSpec,natural)
        }
        if(mode==View.MeasureSpec.EXACTLY||measuredPercent!=fitting||measuredHeight>available)
            measureContent(fitting,widthMeasureSpec,heightMeasureSpec)
    }

    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        super.onLayout(changed,l,t,r,b)
        if(style==Style.STANDARD || (style==Style.DOCK && width-paddingLeft-paddingRight<dp(520))) {
            nowShortcut.translationX=0f; recentShortcut.translationX=0f
            return
        }
        var col=actions.playbackGroupCenter()?:return
        var child:View=actions
        while(child!==this){
            col+=child.left
            child=child.parent as? View?:return
        }
        for(legend in listOf(nowShortcut,recentShortcut)){
            val start=PlaybackPanelGeometry.legendLeft(col,legend.width,paddingLeft,width-paddingRight)
            legend.translationX=(start-legend.left).toFloat()
        }
    }

    fun setDirections(label: String) {
        directions.text = label
        directions.visibility = if(label.isBlank() || style!=Style.STANDARD) View.GONE else View.VISIBLE
    }

    fun reveal() {
        if (visibility == View.VISIBLE) return
        animate().cancel()
        visibility = View.VISIBLE
        // Start visibly; the panel must remain readable even when animations are disabled.
        alpha = .84f
        translationY = dp(5).toFloat()
        scaleX = .99f
        scaleY = .99f
        animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(220L).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun text(sp: Float) = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = sp
        maxLines = 1
        includeFontPadding = false
    }

    private fun timeFor(progress: Int): Long = (duration * (progress / 1000.0)).toLong().coerceIn(0L, duration)

    private fun clock(ms: Long): String {
        val sec = ms.coerceAtLeast(0L) / 1000
        return if (sec >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
        else String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
    }

    fun focusPrimary(): Boolean = icons.getValue(Action.PLAY_PAUSE).requestFocus()

    fun update(
        playing: Boolean,
        archive: Boolean,
        seekable: Boolean,
        positionMs: Long,
        durationMs: Long,
        cropped: Boolean = false,
        streamInfo: String = "",
        channelTitle: String = "",
    ) {
        this.playing = playing
        if (streamLabel.text.toString() != streamInfo) {
            streamLabel.text = streamInfo
            val showStream = streamInfo.isNotBlank()
            streamLabel.visibility = if (showStream) View.VISIBLE else View.GONE
        }
        this.cropped = cropped
        if(style==Style.DOCK){
            val caption=if(archive)listOf("Архив",streamInfo).filter{it.isNotBlank()}.joinToString(" · ") else streamInfo
            if(altTitle.text.toString()!=channelTitle){
                altTitle.text=channelTitle
                altTitle.contentDescription=channelTitle
            }
            if(altStream.text.toString()!=caption)altStream.text=caption
            altTitle.visibility=if(channelTitle.isNotBlank())View.VISIBLE else View.GONE
            altStream.visibility=if(caption.isNotBlank())View.VISIBLE else View.GONE
            altMeta.visibility=if(channelTitle.isNotBlank()||caption.isNotBlank())View.VISIBLE else View.GONE
        }
        duration = durationMs.coerceAtLeast(0L)
        val showTimeline = PlaybackPanelGeometry.showTimeline(archive,seekable,duration)
        val showRelative = archive && showTimeline
        val alternate = style!=Style.STANDARD
        val active = findFocus()
        val visible = setOfNotNull(
            Action.PLAY_PAUSE, Action.TOGGLE_FIT, Action.SETTINGS, Action.GUIDE, Action.DESCRIPTION, Action.CHANNELS,
            Action.PREVIOUS.takeIf { style==Style.SPLIT && !archive },
            Action.NEXT.takeIf { style==Style.SPLIT && !archive },
            Action.BACK_10.takeIf { showRelative },
            Action.FORWARD_30.takeIf { showRelative },
            Action.FROM_START.takeIf { showRelative },
            Action.GO_LIVE.takeIf { archive },
        )
        if ((active is IconView && active.action !in visible) || (active == timeline && !showTimeline)) focusPrimary()
        for ((action, icon) in icons) {
            icon.visibility = if (action in visible) View.VISIBLE else View.GONE
            val label = label(action)
            if (icon.contentDescription != label) icon.contentDescription = label
            if (icon.isFocused) actions.invalidate()
            icon.invalidate()
        }
        seekRow.visibility = if (showTimeline) View.VISIBLE else View.GONE
        wireHorizontalFocus(actions.orderedIcons())
        if (showTimeline) {
            total.text = clock(duration)
            val position = positionMs.coerceIn(0L, duration)
            // About 10 seconds per D-pad press, with at least one progress step.
            timeline.keyProgressIncrement = ((10_000.0 / duration) * timeline.max).roundToInt().coerceIn(1, timeline.max)
            if (!dragging) {
                elapsed.text = clock(position)
                timeline.progress = ((position.toDouble() / duration) * timeline.max).roundToInt()
            }
        }
    }

    private fun wireHorizontalFocus(ordered: List<IconView>) {
        val chain = ordered + listOfNotNull(timeline.takeIf { seekRow.visibility == View.VISIBLE })
        chain.forEachIndexed { i, view ->
            view.nextFocusLeftId = chain[(i + chain.size - 1) % chain.size].id
            view.nextFocusRightId = chain[(i + 1) % chain.size].id
        }
    }

    private data class IconSlot(val action:Action,val x:Int,val y:Int,val w:Int,val h:Int)

    private fun label(action: Action): String = when (action) {
        Action.PLAY_PAUSE -> if (playing) "Пауза" else "Воспроизвести"
        Action.PREVIOUS -> "Предыдущий канал"
        Action.NEXT -> "Следующий канал"
        Action.BACK_10 -> "Назад на 10 секунд"
        Action.FORWARD_30 -> "Вперёд на 30 секунд"
        Action.FROM_START -> "С начала"
        Action.TOGGLE_FIT -> if (cropped) "Вписать видео" else "Заполнить экран"
        Action.CHANNELS -> "Список каналов"
        Action.GUIDE -> "Телепрограмма"
        Action.DESCRIPTION -> "Описание передачи"
        Action.SETTINGS -> "Настройки плеера"
        Action.GO_LIVE -> "Вернуться в эфир"
    }

    private inner class IconRows : ViewGroup(context) {
        private val cell get() = sized(44)
        private val primaryCell get() = sized(when(style){Style.STANDARD->62;Style.SPLIT->54;Style.DOCK->48})
        private val plateGap get() = sized(10)
        private val buttonGap get() = if(style==Style.DOCK&&presentation.gapDp>0)sized(PlaybackPanelGeometry.clampDockGap(presentation.gapDp)) else 0
        private val plateInset get() = sized(if(style==Style.SPLIT)5 else 2)
        private fun actionGlass()=if(style==Style.STANDARD)
            panelGlass(0x9B32342C.toInt(),0xBE1D201B.toInt(),0x42E4E0C7)
            else panelGlass(0xBF151812.toInt(),0xCC10120F.toInt(),0x4BE4E0C7)
        private var plateGlass=actionGlass()
        private var lastPlates:List<PlaybackPanelGeometry.Rect> = emptyList()
        fun playbackGroupCenter():Int?=lastPlates.firstOrNull()?.let{it.x+it.width/2}
        fun refreshGlass(){
            plateGlass=actionGlass()
            invalidate()
        }
        override fun dispatchDraw(canvas:Canvas){
            for(r in lastPlates){
                plateGlass.setBounds(r.x,r.y,r.x+r.width,r.y+r.height)
                plateGlass.draw(canvas)
            }
            super.dispatchDraw(canvas)
        }
        private val info = listOf(Action.CHANNELS,Action.GUIDE,Action.DESCRIPTION)
        private val transport = listOf(Action.BACK_10,Action.FORWARD_30,Action.FROM_START,Action.GO_LIVE,
            Action.TOGGLE_FIT,Action.SETTINGS)
        init {
            clipChildren = false
            clipToPadding = false
        }

        private fun shown(action:Action) = icons.getValue(action).visibility != View.GONE

        private val toolOrder=listOf(Action.CHANNELS,Action.GUIDE,Action.DESCRIPTION,Action.TOGGLE_FIT,
            Action.SETTINGS,Action.FROM_START,Action.GO_LIVE)

        private fun alternateGroups():List<List<Action>>{
            val before=listOf(Action.PREVIOUS,Action.BACK_10).filter(::shown)
            val after=listOf(Action.NEXT,Action.FORWARD_30).filter(::shown)
            val primary=listOf(Action.PLAY_PAUSE).filter(::shown)
            val right=toolOrder.filter(::shown)
            return if(style==Style.SPLIT)listOf(before+primary+after,right) else listOf(primary+before+after+right)
        }

        fun desiredWidth():Int{
            if(style==Style.STANDARD)return primaryCell+max(transport.count(::shown),info.count(::shown))*cell*2
            val groups=alternateGroups().filter{it.isNotEmpty()}
            return groups.sumOf { group -> plateInset*2+group.sumOf(::targetWidth)+(group.size-1)*buttonGap }+
                (groups.size-1).coerceAtLeast(0)*plateGap
        }

        private fun targetWidth(action:Action)=if(action==Action.PLAY_PAUSE)primaryCell else cell
        private fun plan(width:Int):List<IconSlot> {
            if(width<=0){lastPlates=emptyList();return emptyList()}
            if(style!=Style.STANDARD){
                val plan=PlaybackPanelGeometry.layout(width,cell,primaryCell,plateGap,plateInset,
                    alternateGroups().map{group->group.map{action->PlaybackPanelGeometry.Button(action,targetWidth(action))}},
                    split=style==Style.SPLIT,moveLeft=inset(width,presentation.left),moveRight=inset(width,presentation.right),
                    buttonGap=buttonGap)
                lastPlates=plan.plates
                return plan.buttons.map{slot->IconSlot(slot.key,slot.x,slot.y,slot.width,slot.height)}
            }
            val primaryWidth = minOf(primaryCell,width)
            val primaryLeft = (width-primaryWidth)/2
            val available = minOf(primaryLeft,width-primaryLeft-primaryWidth)
            val sideSlots = available / cell
            val left = transport.filter(::shown)
            val right = info.filter(::shown)
            val firstLeft = left.take(sideSlots)
            val firstRight = right.take(sideSlots)
            fun xRight(count:Int)=width-count*cell
            val centeredY = (primaryCell-cell)/2
            val slots=buildList<IconSlot> {
                firstLeft.forEachIndexed { i,a -> add(IconSlot(a,i*cell,centeredY,cell,cell)) }
                if(shown(Action.PLAY_PAUSE))add(IconSlot(Action.PLAY_PAUSE,primaryLeft,0,primaryWidth,primaryCell))
                firstRight.forEachIndexed { i,a -> add(IconSlot(a,xRight(firstRight.size)+i*cell,centeredY,cell,cell)) }
                var restLeft = left.drop(firstLeft.size)
                var restRight = right.drop(firstRight.size)
                var y = primaryCell
                val cols = max(1,width/cell)
                val w = minOf(width,cell)
                while(restLeft.isNotEmpty() || restRight.isNotEmpty()){
                    val rightCount = minOf(restRight.size,if(restLeft.isEmpty())cols else max(1,cols/2))
                    val leftCount = minOf(restLeft.size,cols-rightCount)
                    restLeft.take(leftCount).forEachIndexed { i,a -> add(IconSlot(a,i*w,y,w,cell)) }
                    restRight.take(rightCount).forEachIndexed { i,a -> add(IconSlot(a,width-rightCount*w+i*w,y,w,cell)) }
                    restLeft = restLeft.drop(leftCount)
                    restRight = restRight.drop(rightCount)
                    y += cell
                }
            }
            val overflow=(slots.maxOfOrNull{it.y+it.h}?.minus(primaryCell)?:0).coerceAtLeast(0)
            val band=PlaybackPanelGeometry.standardBands(width,primaryCell,overflow,sized(6),sized(3))
            lastPlates=band.plates
            return slots.map{slot ->
                slot.copy(y=if(slot.y<primaryCell)band.primaryTop+slot.y else band.overflowTop+slot.y-primaryCell)
            }
        }

        fun orderedIcons():List<IconView> =
            if(width>0)plan(width).map{icons.getValue(it.action)}
            else if(style==Style.STANDARD)(transport.take(3)+Action.PLAY_PAUSE+info+transport.drop(3)).filter(::shown).map{icons.getValue(it)}
            else alternateGroups().flatten().map{icons.getValue(it)}

        override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
            val width=resolveSize(desiredWidth(),widthMeasureSpec)
            val places=plan(width)
            for(p in places)icons.getValue(p.action).measure(
                MeasureSpec.makeMeasureSpec(p.w,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(p.h,MeasureSpec.EXACTLY),
            )
            val buttonBottom=places.maxOfOrNull{it.y+it.h}?:0
            val paintedBottom=lastPlates.maxOfOrNull{it.y+it.height}?:buttonBottom
            setMeasuredDimension(width,resolveSize(max(buttonBottom,paintedBottom),heightMeasureSpec))
        }

        override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
            val places=plan(width)
            places.forEach { p -> icons.getValue(p.action).layout(p.x,p.y,p.x+p.w,p.y+p.h) }
            wireHorizontalFocus(places.map{icons.getValue(it.action)})
        }
    }

    private inner class DockLine : ViewGroup(context) {
        private var stack=false
        private var dockInset=0
        private val separation=dp(10)
        init { addView(altMeta);addView(actions) }
        override fun onMeasure(w:Int,h:Int){
            val width=MeasureSpec.getSize(w)
            val metaVisible=altMeta.visibility!=View.GONE
            val placement=PlaybackPanelGeometry.dockPlacement(width,actions.desiredWidth(),metaVisible,
                inset(width,presentation.right),dp(118),separation,sized(110))
            val actionW=placement.actionWidth
            dockInset=placement.shift
            stack=placement.stacked
            val metaW=placement.titleWidth
            val unspecified=MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED)
            if(metaVisible)altMeta.measure(MeasureSpec.makeMeasureSpec(metaW,MeasureSpec.EXACTLY),unspecified)
            actions.measure(MeasureSpec.makeMeasureSpec(actionW,MeasureSpec.EXACTLY),unspecified)
            val metaH=if(metaVisible)altMeta.measuredHeight else 0
            val height=if(stack) metaH+actions.measuredHeight+dp(2) else max(metaH,actions.measuredHeight)
            setMeasuredDimension(resolveSize(width,w),resolveSize(height,h))
        }
        override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
            val metaH=if(altMeta.visibility!=View.GONE)altMeta.measuredHeight else 0
            if(metaH>0){
                val y=if(stack)0 else (height-metaH)/2
                altMeta.layout(dockInset,y,dockInset+altMeta.measuredWidth,y+metaH)
            }
            val y=if(stack)metaH+dp(2) else (height-actions.measuredHeight)/2
            val right=width-dockInset
            actions.layout(right-actions.measuredWidth,y,right,y+actions.measuredHeight)
        }
    }

    private inner class IconView(val action: Action) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val rect = RectF()
        private val raised = action == Action.PLAY_PAUSE
        private val primaryInk = if (Color.luminance(accent) >= .37f) 0xFF151912.toInt() else Color.WHITE
        private val decorativeEdge=if(raised)0x75FFFFFF else 0x2FD7D4C5
        private val capsule = glassCapsule(
            if (raised) (accent and 0xFFFFFF) or 0xF3000000.toInt() else 0x503F4038,
            if (raised) (accent and 0xFFFFFF) or 0xDB000000.toInt() else 0x402C3029,
            if(hasDecorativeStroke())decorativeEdge else Color.TRANSPARENT,
        ).apply {
            if(raised&&style!=Style.STANDARD)shape=android.graphics.drawable.GradientDrawable.OVAL
            else if(raised)cornerRadius=dp(19).toFloat()
        }

        init {
            id = View.generateViewId()
            isFocusable = true
            if(android.os.Build.VERSION.SDK_INT>=26)defaultFocusHighlightEnabled=false
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener { onAction(action) }
            setOnFocusChangeListener { _, _ -> invalidate() }
        }

        fun refreshStroke(){
            val outlined=hasDecorativeStroke()
            capsule.setStroke(if(outlined)dp(1) else 0,if(outlined)decorativeEdge else Color.TRANSPARENT)
            invalidate()
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.Button"
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val focus = isFocused || isPressed
            val inset = dp(3)
            val face=if(style==Style.DOCK)PlaybackPanelGeometry.squareFace(width,height,inset)
                else PlaybackPanelGeometry.Rect(inset,inset,width-2*inset,height-2*inset)
            capsule.setBounds(face.x,face.y,face.x+face.width,face.y+face.height)
            capsule.draw(canvas)
            if (focus) {
                rect.set(face.x.toFloat(),face.y.toFloat(),(face.x+face.width).toFloat(),(face.y+face.height).toFloat())
                val radius = if(raised&&style!=Style.STANDARD) minOf(rect.width(),rect.height())/2f
                    else dp(if(raised)19 else 11).toFloat()
                paint.style = Paint.Style.FILL
                paint.color = if(raised) (if(isPressed)0x4E000000 else 0x22FFFFFF)
                    else (accent and 0xFFFFFF) or ((if (isPressed) 0x54 else 0x2E) shl 24)
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(2).toFloat()
                paint.color = if(raised) Color.WHITE else accent
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
            val icon = minOf(sized(if (raised) 32 else 24), width, height).toFloat()
            val save = canvas.save()
            canvas.translate((width - icon) / 2, (height - icon) / 2)
            canvas.scale(icon / 24f, icon / 24f)
            paint.color = if (raised) primaryInk else if (focus) Color.WHITE else Color.rgb(224, 232, 241)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = 1.8f
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) = canvas.drawLine(x1, y1, x2, y2, paint)
            fun tri(x: Float, y: Float, right: Boolean) {
                val d = if (right) 1f else -1f
                paint.style = Paint.Style.FILL
                path.reset()
                path.moveTo(x - d * 3f, y - 5f)
                path.lineTo(x + d * 4f, y)
                path.lineTo(x - d * 3f, y + 5f)
                path.close()
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.STROKE
            }
            when (action) {
                Action.PLAY_PAUSE -> {
                    if (playing) {
                        paint.strokeWidth = 3.2f
                        line(9f, 5f, 9f, 19f)
                        line(15f, 5f, 15f, 19f)
                    } else {
                        canvas.save()
                        canvas.scale(1.37f, 1.37f, 12f, 12f)
                        tri(12f, 12f, true)
                        canvas.restore()
                    }
                }
                Action.PREVIOUS, Action.NEXT -> {
                    val next=action==Action.NEXT
                    val edge=if(next)18.5f else 5.5f
                    line(edge,6f,edge,18f)
                    tri(if(next)11f else 13f,12f,next)
                }
                Action.BACK_10, Action.FORWARD_30 -> {
                    val back = action == Action.BACK_10
                    rect.set(4f, 3f, 20f, 19f)
                    canvas.drawArc(rect, if (back) 215f else 325f, 290f, false, paint)
                    val ax = if (back) 4.7f else 19.3f
                    val inward = if (back) 1f else -1f
                    line(ax, 6f, ax, 2.8f)
                    line(ax, 6f, ax + inward * 3.5f, 6f)
                    paint.style = Paint.Style.FILL
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = 8.2f
                    paint.isFakeBoldText = true
                    canvas.drawText(if (back) "10" else "30", 12f, 14f, paint)
                    paint.isFakeBoldText = false
                }
                Action.FROM_START -> {
                    line(5f, 6f, 5f, 18f)
                    tri(13f, 12f, false)
                }
                Action.TOGGLE_FIT -> {
                    rect.set(2f, 5.5f, 22f, 18.5f)
                    canvas.drawRoundRect(rect, 1.5f, 1.5f, paint)
                    if (cropped) {
                        line(5f, 8.5f, 9f, 8.5f); line(5f, 8.5f, 5f, 12f)
                        line(19f, 15.5f, 15f, 15.5f); line(19f, 15.5f, 19f, 12f)
                    } else {
                        line(7f, 14f, 16.8f, 9f)
                        line(13.5f, 9f, 16.8f, 9f); line(16.8f, 9f, 16.8f, 12.3f)
                    }
                }
                Action.CHANNELS -> {
                    for(y in listOf(6f,12f,18f)){line(9f,y,20f,y);canvas.drawCircle(5f,y,.7f,paint)}
                }
                Action.GUIDE -> {
                    rect.set(4f, 5f, 20f, 20f)
                    canvas.drawRoundRect(rect, 2f, 2f, paint)
                    line(4f, 9f, 20f, 9f)
                    line(8f, 3f, 8f, 7f); line(16f, 3f, 16f, 7f)
                    line(8f, 13f, 16f, 13f); line(8f, 16f, 14f, 16f)
                }
                Action.DESCRIPTION -> {
                    canvas.drawCircle(12f, 12f, 8f, paint)
                    canvas.drawCircle(12f, 8f, .65f, paint)
                    line(12f, 11f, 12f, 16f)
                }
                Action.SETTINGS -> {
                    canvas.drawCircle(12f, 12f, 3.1f, paint)
                    path.reset()
                    for (i in 0 until 32) {
                        val angle = i * (Math.PI * 2 / 32.0)
                        val radius = if (i % 4 == 1 || i % 4 == 2) 9.0 else 7.3
                        val x = 12f + (kotlin.math.cos(angle) * radius).toFloat()
                        val y = 12f + (kotlin.math.sin(angle) * radius).toFloat()
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    canvas.drawPath(path, paint)
                }
                Action.GO_LIVE -> {
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(12f, 12f, 2.4f, paint)
                    paint.style = Paint.Style.STROKE
                    rect.set(6f, 6f, 18f, 18f)
                    canvas.drawArc(rect, -42f, 84f, false, paint)
                    canvas.drawArc(rect, 138f, 84f, false, paint)
                    rect.set(2f, 2f, 22f, 22f)
                    canvas.drawArc(rect, -42f, 84f, false, paint)
                    canvas.drawArc(rect, 138f, 84f, false, paint)
                }
            }
            canvas.restoreToCount(save)
        }
    }
}
