package ru.jeronimo701.evatv

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale

/** An independent card-based catalogue; no player state is owned by this view. */
class ChannelGrid(
    activity: Activity,
    private val open: (TvChannel) -> Unit,
    private val favourite: (TvChannel) -> Unit,
    private val schedule: (TvChannel, (TvProgramme?) -> Unit) -> Unit,
    private val loadLogo: ((TvChannel, (Bitmap?) -> Unit) -> Unit)? = null,
    private val colors: TvColors = TvColors.forChoice("red"),
    private val fallbackLogo: ((TvChannel, (String?) -> Unit) -> Unit)? = null,
    private val openSettings: () -> Unit = {},
    private val openSearch: () -> Unit = {},
    private val openWatchLater: () -> Unit = {},
    private val focusRetainedPlayback: () -> Boolean = { false },
    private val numberFor: (TvChannel, List<TvChannel>) -> Int? = { _, _ -> null },
    initialDensity: Int = 0,
    private val headerInset:Int = 0,
) : FrameLayout(activity) {
    private data class Category(val key: String, val label: String, val items: List<TvChannel>)
    private data class ChannelKey(val name: String, val group: String, val tvgId: String?, val weekId: String?)
    private fun TvChannel.focusKey() = ChannelKey(name, group, tvgId, weekId)
    private val handler = Handler(Looper.getMainLooper())
    private val fill = colors.background
    private val panel = colors.surface
    private val focus = colors.accent
    private val soft = colors.secondary
    private val focusStroke = blend(focus, Color.WHITE, 0.30f)
    private val pressFill = blend(panel, focus, 0.30f)
    private var densityMode = initialDensity.coerceIn(0,2)
    private val gridLayout = GridLayoutManager(context, 2)
    private val cards = Cards()
    private val grid = RecyclerView(context).apply {
        layoutManager = gridLayout
        adapter = cards
        itemAnimator = null
        clipToPadding = false
        setPadding(dp(9), headerInset+dp(47), dp(9), dp(9))
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    }
    private val categoryButton = label("\u2190", 21, soft).apply {
        gravity = Gravity.CENTER
        // A directional hint, not a touch button. Keep a remote focus anchor.
        isFocusable = true
        disableSystemFocusHalo(this)
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Открыть категории каналов"
    }
    private val section = label("Все каналы", 21, colors.text, true).apply {
        maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private val channelCount = label("", 12, colors.secondary).apply {
        contentDescription="Число каналов в категории"
        maxLines=1
        gravity=Gravity.CENTER
        setPadding(dp(8),dp(4),dp(8),dp(4))
        background=tvGlass(resources.displayMetrics.density,colors,11,132)
    }
    private val empty = label("В этой категории пока нет каналов", 16, soft).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val body = FrameLayout(context).apply {
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))
        addView(empty, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,Gravity.CENTER))
        val sectionHeader=LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(10),0,dp(10),0)
            background=tvGlass(resources.displayMetrics.density,colors,11,185)
            addView(categoryButton,LinearLayout.LayoutParams(dp(44),dp(44)))
            addView(section,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f).apply{marginStart=dp(10)})
            addView(channelCount,LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT).apply{marginStart=dp(6)})
        }
        addView(sectionHeader,LayoutParams(LayoutParams.MATCH_PARENT,dp(44),Gravity.TOP).apply{topMargin=headerInset})
    }
    private fun drawerShortcut(title:String,run:()->Unit)=label(title,17,colors.text,true).apply{
        gravity=Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(14),0,dp(10),0)
        isFocusable=true
        maxLines=1
        ellipsize=android.text.TextUtils.TruncateAt.END
        disableSystemFocusHalo(this)
        background=StateListDrawable().apply{
            addState(intArrayOf(android.R.attr.state_pressed),bg(pressFill,radius=10))
            addState(intArrayOf(android.R.attr.state_focused),
                tvGlass(resources.displayMetrics.density,colors,10,235,focused=true))
            addState(intArrayOf(),tvGlass(resources.displayMetrics.density,colors,10,135))
        }
        setOnClickListener{run()}
    }
    private val drawerReminder=drawerShortcut("Посмотреть позже",openWatchLater)
    private val drawerSearch=drawerShortcut("Поиск",openSearch).apply{contentDescription="Поиск по телепрограмме"}
    fun updateWatchLaterCount(count:Int){
        val label=if(count>0)"Посмотреть позже · $count" else "Посмотреть позже"
        if(drawerReminder.text!=label)drawerReminder.text=label
    }
    private val drawerList = ListView(context).apply {
        divider = null
        isVerticalScrollBarEnabled = false
        isFocusable = true
        itemsCanFocus = false
        disableSystemFocusHalo(this)
        selector = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), bg(pressFill, radius = 8))
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
        choiceMode = ListView.CHOICE_MODE_SINGLE
        contentDescription = "Категории каналов"
    }
    private val drawer = FrameLayout(context).apply {
        background = tvGlass(resources.displayMetrics.density,colors,22,245)
        clipToOutline = true
        elevation = dp(6).toFloat()
        isClickable = true
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val title = label("Категории", 21, colors.text, true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(12), 0)
            }
            addView(title, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
            for(shortcut in listOf(drawerReminder,drawerSearch)){
                addView(shortcut,LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,dp(44)).apply{
                    marginStart=dp(10);marginEnd=dp(10);bottomMargin=dp(5)
                })
            }
            addView(drawerList, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
    private val overlay = FrameLayout(context).apply {
        visibility = View.GONE
        setBackgroundColor(0xB0000000.toInt())
        setOnClickListener { closeMenu() }
        addView(drawer, LayoutParams(dp(270), LayoutParams.MATCH_PARENT, Gravity.LEFT).apply{topMargin=headerInset})
    }
    private val focusFrame = FocusFrame()
    private val focusPreDraw = ViewTreeObserver.OnPreDrawListener {
        // notifyDataSetChanged can temporarily invalidate every holder's adapter position.
        // Retry the identity-based request after RecyclerView has laid out its current holders.
        val pending = requestedFocus
        if (pending != null && overlay.visibility != View.VISIBLE && !grid.isComputingLayout) {
            val position = cards.items.indexOfFirst { it.focusKey() == pending }
            if (position < 0) requestedFocus = null
            else grid.findViewHolderForAdapterPosition(position)?.itemView?.let { tryFocus(it, pending) }
        }
        focusFrame.sync()
        true
    }
    private var categories = emptyList<Category>()
    private var selection = "all"
    private var restorePosition = 0
    private var requestedFocus: ChannelKey? = null
    private var playingKey: ChannelKey? = null
    private var favourited = emptySet<TvChannel>()
    private var metadataRevision = 0
    // RecyclerView can bind speculative/prefetch rows while flinging. Only refresh after
    // the viewport settles, sharing one timer and a small budget across visible cards.
    private val visibleWork = Runnable {
        if (!canLoadVisibleMedia()) return@Runnable
        val now = System.currentTimeMillis()
        var budget = 4
        var deferred = false
        forVisibleCards { holder ->
            holder.updateGuide(now, false)
            if (holder.needsVisibleMedia(now)) {
                if (budget > 0) {
                    budget--
                    holder.startVisibleMedia(now)
                } else deferred = true
            }
        }
        if (deferred) handler.postDelayed(visibleWorkTask, 110)
    }
    // A getter lets the runnable reschedule itself without referencing its own initializer.
    private val visibleWorkTask: Runnable get() = visibleWork
    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            queueVisibleWork()
            handler.postDelayed(this, 30_000)
        }
    }

    private fun canLoadVisibleMedia() = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE &&
        overlay.visibility != View.VISIBLE && grid.scrollState == RecyclerView.SCROLL_STATE_IDLE

    private fun queueVisibleWork() {
        handler.removeCallbacks(visibleWorkTask)
        if (canLoadVisibleMedia()) handler.postDelayed(visibleWorkTask, 140)
    }

    private fun Card.inViewport(): Boolean =
        itemView.isAttachedToWindow && bindingAdapterPosition != RecyclerView.NO_POSITION &&
            itemView.visibility == View.VISIBLE && itemView.height > 0 &&
            itemView.bottom > 0 && itemView.top < grid.height

    private inline fun forVisibleCards(block:(Card)->Unit) {
        for (i in 0 until grid.childCount) {
            val holder = grid.getChildViewHolder(grid.getChildAt(i)) as? Card ?: continue
            if (holder.inViewport()) block(holder)
        }
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var swipeDirection = 0
    private var interceptingDrawerSwipe = false

    init {
        setBackgroundColor(fill)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        drawerList.setOnItemClickListener { _, _, position, _ ->
            val category = categories.getOrNull(position) ?: return@setOnItemClickListener
            if (category.key == "settings") {
                closeMenu()
                openSettings()
                return@setOnItemClickListener
            }
            applyCategory(category, true)
            restorePosition = 0
            closeMenu()
        }
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                queueVisibleWork() // cancels the timer while dragging or flinging
            }
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                queueVisibleWork() // includes D-pad and programmatic scrolls
            }
        })
        grid.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                queueVisibleWork()
                val pending = requestedFocus ?: return
                view.post { tryFocus(view, pending) }
            }
            override fun onChildViewDetachedFromWindow(view: View) {
                focusFrame.detach(view)
                (grid.getChildViewHolder(view) as? Card)?.cancelDetachedMedia()
            }
        })
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return super.onInterceptTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.y
                interceptingDrawerSwipe = false
                swipeDirection = when {
                    overlay.visibility == View.VISIBLE && event.x <= drawer.width -> -1
                    overlay.visibility != View.VISIBLE && event.x <= minOf(dp(68), width / 4).toFloat() -> 1
                    else -> 0
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount != 1) swipeDirection = 0
                if (swipeDirection != 0) {
                    val dx = event.x - touchStartX
                    val dy = kotlin.math.abs(event.y - touchStartY)
                    val sideways = dx * swipeDirection
                    if (dy > touchSlop && dy >= kotlin.math.abs(dx) * .85f) swipeDirection = 0
                    else if (sideways > maxOf(dp(34), touchSlop * 3) && sideways > dy * 1.55f) {
                        interceptingDrawerSwipe = true
                        return true
                    } else if (sideways < -touchSlop) swipeDirection = 0
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_DOWN -> swipeDirection = 0
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interceptingDrawerSwipe) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> swipeDirection = 0
            MotionEvent.ACTION_UP -> {
                val direction = swipeDirection
                val dx = (event.x - touchStartX) * direction
                val dy = kotlin.math.abs(event.y - touchStartY)
                interceptingDrawerSwipe = false
                swipeDirection = 0
                if (dx >= dp(34) && dx > dy * 1.4f) {
                    if (direction > 0) openMenu() else if (direction < 0) closeMenu()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                interceptingDrawerSwipe = false
                swipeDirection = 0
            }
        }
        return true
    }

    private fun blend(from: Int, to: Int, amount: Float): Int {
        fun channel(low: Int, high: Int) = (low + (high - low) * amount).toInt()
        return Color.rgb(
            channel(Color.red(from), Color.red(to)),
            channel(Color.green(from), Color.green(to)),
            channel(Color.blue(from), Color.blue(to)),
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun label(text: String, size: Int, color: Int, strong: Boolean = false) =
        TextView(context).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(color)
            if (strong) setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    private fun bg(color: Int, stroke: Int = 0, radius: Int = 12) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
        if (stroke != 0) setStroke(dp(2), stroke)
    }
    private fun cardBackground() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), bg(pressFill))
        addState(intArrayOf(), bg(panel))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateColumns(w)
        val width = minOf(dp(280), (w * 0.82f).toInt())
        if (width > 0 && drawer.layoutParams.width != width) {
            drawer.layoutParams = LayoutParams(width, LayoutParams.MATCH_PARENT, Gravity.LEFT)
        }
    }

    private fun updateColumns(w: Int) {
        if(w<=0)return
        val automatic = when {
            w >= dp(950) -> 4
            w >= dp(640) -> 3
            else -> 2
        }
        val columns = when(densityMode){
            1 -> (w/dp(122)).coerceIn(2,6).coerceAtLeast(automatic)
            2 -> (automatic-1).coerceAtLeast(1)
            else -> automatic
        }
        if(gridLayout.spanCount!=columns)gridLayout.spanCount=columns
    }

    fun setCardDensity(mode:Int){
        val next=mode.coerceIn(0,2)
        if(next==densityMode)return
        val oldPosition=focusedPosition()
        densityMode=next
        updateColumns(width)
        cards.notifyDataSetChanged()
        if(oldPosition>=0&&!isInTouchMode&&overlay.visibility!=View.VISIBLE)focusCard(oldPosition)
        queueVisibleWork()
    }

    private fun tileHeight()=dp(when(densityMode){1->126;2->182;else->150})

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(focusPreDraw)
        handler.post(tick)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(focusPreDraw)
        focusFrame.clear()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(visibleWorkTask)
        forVisibleCards { it.cancelDetachedMedia() }
        requestedFocus = null
        super.onDetachedFromWindow()
    }

    fun refreshVisibleGuideMetadata() {
        // Invalidate retained offscreen rows via the revision on their next visible pass.
        metadataRevision++
        queueVisibleWork()
    }

    fun openCategories() = openMenu()
    fun currentItems(): List<TvChannel> = cards.items
    fun currentCategoryKey(): String = selection
    fun restoreCategory(key: String) { selection = key }

    fun show(channels: List<TvChannel>, recents: List<TvChannel>, favourites: List<TvChannel>,
        showFavorites: Boolean = true, showRecent: Boolean = true,
    ) {
        val oldPosition = focusedPosition()
        val current = cards.items.getOrNull(oldPosition)
        favourited = favourites.toHashSet()
        categories = buildList {
            if (showFavorites) add(Category("fav", "Избранное", favourites))
            if (showRecent) add(Category("recent", "Последние", recents))
            add(Category("all", "Все каналы", channels))
            channels.groupBy { it.group.ifBlank { "Другие" } }.forEach { (group, items) ->
                add(Category("g:" + group, group, items))
            }
        }
        categories = categories + Category("settings", "Настройки", emptyList())
        val category = categories.firstOrNull { it.key == selection && it.key != "settings" }
            ?: categories.first { it.key == "all" }
        applyCategory(category, false)
        if (oldPosition >= 0 && overlay.visibility != View.VISIBLE && !isInTouchMode) {
            val newPosition = channelPosition(current)
            focusCard(if (newPosition >= 0) newPosition else oldPosition)
        }
        if (overlay.visibility == View.VISIBLE) bindDrawer()
    }

    fun focusFirst() = focusCard(0)
    fun focusChannel(channel: TvChannel?) = focusCard(channelPosition(channel).coerceAtLeast(0))

    /** Cold inline resume only; leaves the existing Fullscreen -> Back path alone. */
    fun revealRestoredPlayback(channel:TvChannel,takeFocus:Boolean) {
        val position=channelPosition(channel)
        if(position<0||overlay.visibility==View.VISIBLE)return
        if(takeFocus){
            if(isInTouchMode)requestFocusFromTouch()
            focusCard(position)
        }else grid.scrollToPosition(position)
    }

    /** Preview state is a small marker, never a second focus highlight. */
    fun markPlaying(channel: TvChannel?) {
        val next = channel?.focusKey()
        if (playingKey == next) return
        playingKey = next
        for (i in 0 until grid.childCount) {
            (grid.getChildViewHolder(grid.getChildAt(i)) as? Card)?.refreshPlayingMarker()
        }
    }

    private fun channelPosition(channel: TvChannel?): Int {
        channel ?: return -1
        val key = channel.focusKey()
        val exact = cards.items.indexOfFirst { it.focusKey() == key }
        return if (exact >= 0) exact else cards.items.indexOfFirst { it.name == key.name && it.group == key.group }
    }

    fun closeMenu(): Boolean {
        if (overlay.visibility != View.VISIBLE) return false
        focusFrame.clear()
        overlay.visibility = View.GONE
        resumeDrawerKey=null
        body.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        body.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (!isInTouchMode) focusCard(restorePosition)
        queueVisibleWork()
        return true
    }

    private fun focusedPosition(): Int =
        focusedCard()?.bindingAdapterPosition ?: RecyclerView.NO_POSITION

    private fun focusedCard(): Card? {
        val focused = findFocus() ?: return null
        val holder = grid.findContainingViewHolder(focused) as? Card ?: return null
        return holder.takeIf { it.focusAnchor === focused && focused.isFocused &&
            it.bindingAdapterPosition != RecyclerView.NO_POSITION && it.itemView.isAttachedToWindow }
    }

    private fun openMenu() {
        if (overlay.visibility == View.VISIBLE) return
        restorePosition = focusedPosition().coerceAtLeast(0)
        body.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        body.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        focusFrame.clear()
        overlay.visibility = View.VISIBLE
        handler.removeCallbacks(visibleWorkTask)
        requestedFocus = null
        bindDrawer()
        drawerKey=0
        // Do not focus the search shortcut just because it is the first drawer child.
        drawerList.requestFocusFromTouch()
        drawerList.requestFocus()
        drawerList.setSelection(categories.indexOfFirst{it.key==selection}.coerceAtLeast(0))
    }

    private fun bindDrawer() {
        drawerList.adapter = object : ArrayAdapter<Category>(context, android.R.layout.simple_list_item_1, categories) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)!!
                return (convertView as? LinearLayout ?: LinearLayout(context).apply {
                    orientation=LinearLayout.HORIZONTAL
                    gravity=Gravity.CENTER_VERTICAL
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    minimumHeight=dp(50)
                    setPaddingRelative(dp(16),dp(4),dp(12),dp(4))
                    addView(label("",17,colors.text),
                        LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
                    addView(label("",12,soft).apply{
                        gravity=Gravity.CENTER
                        setPaddingRelative(dp(7),dp(3),dp(7),dp(3))
                        background=tvGlass(resources.displayMetrics.density,colors,8,144)
                    },LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT).apply{
                        marginStart=dp(8)
                    })
                }).apply {
                    (getChildAt(0) as TextView).apply{
                        text=item.label
                        setTextColor(if(item.key==selection)focusStroke else colors.text)
                    }
                    val showCount=item.key!="settings"
                    (getChildAt(1) as TextView).apply{
                        visibility=if(showCount)View.VISIBLE else View.GONE
                        text=item.items.size.toString()
                        setTextColor(if(item.key==selection)focusStroke else soft)
                    }
                    contentDescription=if(showCount)item.label+", каналов: "+item.items.size else item.label
                }
            }
        }
        val selected = categories.indexOfFirst { it.key == selection }.coerceAtLeast(0)
        drawerList.setItemChecked(selected, true)
        drawerList.setSelection(selected)
    }

    private fun applyCategory(category: Category, resetScroll: Boolean) {
        if (selection != category.key) {
            requestedFocus = null
            focusFrame.clear()
        }
        selection = category.key
        section.text = category.label
        val n=category.items.size
        val noun=if(n%100 in 11..14)"каналов" else when(n%10){
            1->"канал";in 2..4->"канала";else->"каналов"
        }
        channelCount.text="$n $noun"
        channelCount.contentDescription=channelCount.text
        if (cards.items != category.items) {
            cards.items = category.items
            cards.notifyDataSetChanged()
        } else {
            // Favourite badges may change even when the visible channel list is unchanged.
            for (i in 0 until grid.childCount) {
                (grid.getChildViewHolder(grid.getChildAt(i)) as? Card)?.let { card ->
                    card.refreshTitle()
                    card.updateGuide(System.currentTimeMillis(), false)
                }
            }
        }
        empty.visibility = if (cards.items.isEmpty()) View.VISIBLE else View.GONE
        if (resetScroll) grid.scrollToPosition(0)
        queueVisibleWork()
    }

    private fun tryFocus(item: View, expected: ChannelKey): Boolean {
        if (requestedFocus != expected || overlay.visibility == View.VISIBLE || !item.isAttachedToWindow) return false
        val position = grid.getChildAdapterPosition(item)
        if (cards.items.getOrNull(position)?.focusKey() != expected) return false
        val holder = grid.getChildViewHolder(item) as? Card ?: return false
        if (holder.bound?.focusKey() != expected || !holder.focusAnchor.requestFocus()) return false
        requestedFocus = null
        return true
    }

    private fun focusCard(position: Int) {
        if (cards.itemCount == 0) {
            requestedFocus = null
            categoryButton.requestFocus()
            return
        }
        val target = position.coerceIn(0, cards.itemCount - 1)
        val expected = cards.items[target].focusKey()
        requestedFocus = expected
        val attached = grid.findViewHolderForAdapterPosition(target)?.itemView
        if (attached != null && tryFocus(attached, expected)) return
        grid.scrollToPosition(target)
        grid.post {
            val refreshed = cards.items.indexOfFirst { it.focusKey() == expected }
            if (refreshed >= 0 && requestedFocus == expected) {
                grid.findViewHolderForAdapterPosition(refreshed)?.itemView?.let { tryFocus(it, expected) }
            }
        }
    }

    private var drawerKey=0
    private var resumeDrawerKey:String?=null

    /** Return external preview focus to the still-open category drawer, without switching category. */
    fun focusOpenDrawer():Boolean {
        if(overlay.visibility!=View.VISIBLE)return false
        val key=resumeDrawerKey?:selection
        val pos=categories.indexOfFirst{it.key==key}.takeIf{it>=0}
            ?:categories.indexOfFirst{it.key==selection}.coerceAtLeast(0)
        drawerList.requestFocusFromTouch()
        drawerList.requestFocus()
        drawerList.setSelection(pos)
        resumeDrawerKey=null
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) requestedFocus = null
        val drawerOpen = overlay.visibility == View.VISIBLE
        val position = focusedPosition()
        if(drawerOpen){
            val focus=findFocus()
            val key=event.keyCode
            if(event.action==KeyEvent.ACTION_UP&&drawerKey==key){drawerKey=0;return true}
            if(event.action==KeyEvent.ACTION_DOWN){
                if(event.repeatCount>0&&drawerKey==key)return true
                val next=when{
                    focus===drawerList&&key==KeyEvent.KEYCODE_DPAD_UP&&
                        ShowcaseDrawerFocus.upEntersSearch(drawerList.selectedItemPosition, categories.indexOfFirst{it.key==selection})->drawerSearch
                    focus===drawerSearch&&key==KeyEvent.KEYCODE_DPAD_UP->drawerReminder
                    focus===drawerSearch&&key==KeyEvent.KEYCODE_DPAD_DOWN->drawerList
                    focus===drawerReminder&&key==KeyEvent.KEYCODE_DPAD_DOWN->drawerSearch
                    focus===drawerReminder&&key==KeyEvent.KEYCODE_DPAD_UP->drawerReminder
                    else->null
                }
                if(next!=null){
                    next.requestFocus()
                    if(next===drawerList)drawerList.setSelection(ShowcaseDrawerFocus.firstCategory)
                    drawerKey=key
                    return true
                }
            }
        }
        if(!drawerOpen && findFocus() === categoryButton &&
            event.keyCode in intArrayOf(KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER)){
            if(event.action == KeyEvent.ACTION_UP && !event.isCanceled)openMenu()
            return true
        }
        val enterGrid = !drawerOpen && findFocus() === categoryButton && cards.itemCount > 0 &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        if (enterGrid) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) focusCard(0)
            return true
        }
        if (!drawerOpen && position in 0 until gridLayout.spanCount && event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) categoryButton.requestFocus()
            return true
        }
        val intercepted = (drawerOpen && (event.keyCode == KeyEvent.KEYCODE_BACK ||
            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) ||
            (!drawerOpen && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                (findFocus() === categoryButton || position >= 0 && position % gridLayout.spanCount == 0))
        if (intercepted) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (drawerOpen) {
                    if(event.keyCode==KeyEvent.KEYCODE_DPAD_LEFT){
                        resumeDrawerKey=categories.getOrNull(drawerList.selectedItemPosition)?.key?:selection
                        if(!focusRetainedPlayback())resumeDrawerKey=null
                    }else closeMenu()
                } else openMenu()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun disableSystemFocusHalo(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) view.defaultFocusHighlightEnabled = false
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        focusFrame.draw(canvas)
    }

    /**
     * A single frame follows focus, not a row-owned animation. While the list scrolls, its
     * moving destination is measured again before draw and clipped to the actual viewport.
     */
    private inner class FocusFrame {
        private var target: View? = null
        private val from = RectF()
        private val to = RectF()
        private val current = RectF()
        private val measured = RectF()
        private val clip = RectF()
        private val viewport = RectF()
        private val localPosition = IntArray(2)
        private val anchorPosition = IntArray(2)
        private var animator: ValueAnimator? = null
        private var fraction = 1f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        fun sync() {
            if (!isShown || !hasWindowFocus() || isInTouchMode || !hasFocus()) {
                clear()
                return
            }
            val drawerOpen = overlay.visibility == View.VISIBLE
            val candidate = if (drawerOpen) {
                if (drawerList.hasFocus()) drawerList.selectedView else null
            } else {
                if (categoryButton.isFocused) categoryButton else focusedCard()?.focusAnchor
            }
            if (candidate == null || !candidate.isShown || candidate.width == 0 || candidate.height == 0) {
                clear()
                return
            }
            getLocationInWindow(anchorPosition)
            boundsOf(candidate, measured)
            measured.inset(dp(3).toFloat(), dp(3).toFloat())
            boundsOf(if (drawerOpen) drawerList else if (candidate === categoryButton) this@ChannelGrid else grid, viewport)
            if (measured.isEmpty || !RectF.intersects(measured, viewport)) {
                clear()
                return
            }
            var changed = false
            if (clip != viewport) {
                clip.set(viewport)
                changed = true
            }
            if (to != measured) {
                to.set(measured)
                changed = true
            }
            if (target !== candidate) {
                val hadTarget = target != null && !current.isEmpty
                animator?.cancel()
                animator = null
                target = candidate
                changed = true
                if (hadTarget && (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled())) {
                    from.set(current)
                    fraction = 0f
                    animator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 250
                        interpolator = AccelerateDecelerateInterpolator()
                        addUpdateListener {
                            fraction = it.animatedFraction
                            invalidate()
                        }
                        start()
                    }
                } else fraction = 1f
            }
            if (changed) invalidate()
        }

        private fun boundsOf(view: View, rect: RectF) {
            view.getLocationInWindow(localPosition)
            val left = (localPosition[0] - anchorPosition[0]).toFloat()
            val top = (localPosition[1] - anchorPosition[1]).toFloat()
            rect.set(left, top, left + view.width, top + view.height)
        }

        fun draw(canvas: Canvas) {
            if (target == null) return
            if (fraction >= 1f) current.set(to) else current.set(
                from.left + (to.left - from.left) * fraction,
                from.top + (to.top - from.top) * fraction,
                from.right + (to.right - from.right) * fraction,
                from.bottom + (to.bottom - from.bottom) * fraction,
            )
            val state = canvas.save()
            canvas.clipRect(clip)
            val radius = dp(if (target === categoryButton) 11 else 9).toFloat()
            // Dark backing makes the light stroke remain legible on a bright logo.
            paint.color = fill
            paint.strokeWidth = dp(6).toFloat()
            canvas.drawRoundRect(current, radius, radius, paint)
            paint.color = focusStroke
            paint.strokeWidth = dp(3).toFloat()
            canvas.drawRoundRect(current, radius, radius, paint)
            canvas.restoreToCount(state)
        }

        fun detach(item: View) {
            if (target?.parent === item) clear()
        }

        fun clear() {
            if (target == null) return
            animator?.cancel()
            animator = null
            target = null
            current.setEmpty()
            to.setEmpty()
            fraction = 1f
            invalidate()
        }
    }

    private inner class Cards : RecyclerView.Adapter<Card>() {
        private val knownIds = HashMap<Pair<ChannelKey, Int>, Long>()
        private var nextId = 1L
        private var ids = LongArray(0)
        var items = emptyList<TvChannel>()
            set(value) {
                field = value
                val occurrences = HashMap<ChannelKey, Int>()
                ids = LongArray(value.size) { index ->
                    val key = value[index].focusKey()
                    val number = occurrences.getOrDefault(key, 0)
                    occurrences[key] = number + 1
                    knownIds.getOrPut(key to number) { nextId++ }
                }
            }
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = ids[position]
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card()
        override fun onBindViewHolder(holder: Card, position: Int) = holder.bind(items[position])
        override fun onViewRecycled(holder: Card) {
            holder.recycle()
        }
    }

    private inner class Card : RecyclerView.ViewHolder(FrameLayout(context)) {
        private val card = LinearLayout(context)
        val focusAnchor: View get() = card
        private val playingMark = label("\u25B6", 11, focus, true).apply {
            gravity = Gravity.CENTER
            background = bg(fill, radius = 9)
            visibility = View.GONE
        }
        private val remoteHold = ChannelHold(card)
        private val badge = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(focus)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 26f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val logo = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        private val title = label("", 18, colors.text, true)
        private val programme = label("", 14, soft)
        private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(focus)
            progressBackgroundTintList = ColorStateList.valueOf(blend(panel, colors.secondary, 0.23f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        var bound: TvChannel? = null
        private var serial = 0
        private var loadedRevision = -1
        private var logoPending = false
        private var logoTried = false
        private var number: Int? = null
        private var current: TvProgramme? = null
        private var archiveAvailable = false
        private var pending = false
        private var queried = 0L

        init {
            val root = itemView as FrameLayout
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, tileHeight())
            root.setPadding(dp(5), dp(5), dp(5), dp(5))
            card.apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = cardBackground()
                isFocusable = true
                disableSystemFocusHalo(this)
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                setOnClickListener { bound?.let(open) }
                setOnLongClickListener {
                    bound?.let(favourite) ?: return@setOnLongClickListener false
                    true
                }
                addView(FrameLayout(context).apply {
                    background = bg(blend(fill, panel, 0.45f), radius = 7)
                    addView(badge, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    addView(logo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    addView(playingMark, LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                        topMargin = dp(4)
                        marginEnd = dp(4)
                    })
                }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                addView(title, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
                addView(programme, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                addView(progress, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(8)))
            }
            root.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            root.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        fun cancelDetachedMedia() {
            serial++
            if (pending) queried = 0
            pending = false
            logoPending = false
        }

        fun recycle() {
            bound = null
            cancelDetachedMedia()
            remoteHold.cancel()
            logo.setImageDrawable(null)
            logoTried = false
        }

        private fun refreshMetadataRevision() {
            if (loadedRevision == metadataRevision) return
            cancelDetachedMedia()
            loadedRevision = metadataRevision
            // A finished EPG refresh may supply a previously missing programme or logo.
            current = null
            queried = 0
            if (logo.drawable == null) logoTried = false
        }

        fun bind(channel: TvChannel) {
            val h=tileHeight()
            if(itemView.layoutParams.height!=h)
                itemView.layoutParams=itemView.layoutParams.apply{height=h}
            title.textSize=if(densityMode==1)16f else 18f
            programme.textSize=if(densityMode==1)13f else 14f
            val same = bound == channel
            if (!same) {
                remoteHold.cancel()
                cancelDetachedMedia()
                queried = 0
                current = null
                logoTried = false
                logo.setImageDrawable(null)
                badge.visibility = View.VISIBLE
                badge.text = tvLogoInitials(channel.name)
            }
            bound = channel
            refreshMetadataRevision()
            archiveAvailable = channel.urls.any { source ->
                val metadata = channel.streamMetadata[source]
                val mode = (metadata?.catchupMode ?: channel.catchupMode).orEmpty().lowercase(Locale.ROOT)
                val days = metadata?.catchupDays ?: channel.catchupDays
                val template = metadata?.catchupSource ?: channel.catchupSource
                days != 0 && mode in listOf("", "default", "append", "shift", "siptv") &&
                    (mode == "shift" || mode == "siptv" || !template.isNullOrBlank())
            }
            title.compoundDrawablePadding = dp(5)
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(if (archiveAvailable) R.drawable.archive_time else 0, 0, 0, 0)
            refreshTitle()
            refreshPlayingMarker()
            updateGuide(System.currentTimeMillis(), false)
            queueVisibleWork()
        }

        fun needsVisibleMedia(now:Long):Boolean =
            loadedRevision != metadataRevision || !logoTried && !logoPending ||
                (current?.stopMs ?: 0L) <= now && !pending && now - queried >= 30_000

        fun startVisibleMedia(now:Long) {
            refreshMetadataRevision()
            updateGuide(now, true)
            loadVisibleLogo()
        }

        private fun loadVisibleLogo() {
            val channel = bound ?: return
            if (logoPending || logoTried) return
            logoPending = true
            val version = serial
            val primary = channel.logo?.takeIf(String::isNotBlank)
            fun stillCurrent() = serial == version && bound == channel
            fun mayContinue() = stillCurrent() && canLoadVisibleMedia() && inViewport()
            fun finish(image: Bitmap?) {
                if (!stillCurrent()) return
                logoPending = false
                if (!mayContinue()) return
                logoTried = true
                if (image != null) {
                    logo.setImageBitmap(image)
                    badge.visibility = View.INVISIBLE
                }
            }
            fun secondary() {
                val fetch = fallbackLogo
                if (!mayContinue() || fetch == null) {
                    finish(null)
                    return
                }
                fetch(channel) { url ->
                    if (mayContinue() && !url.isNullOrBlank() && url != primary) TvLogoLoader.load(url, ::finish)
                    else finish(null)
                }
            }
            if (primary == null) secondary()
            else {
                val receive: (Bitmap?) -> Unit = { image ->
                    if (image != null) finish(image) else secondary()
                }
                if (loadLogo != null) loadLogo.invoke(channel, receive)
                else TvLogoLoader.load(primary, receive)
            }
        }

        fun refreshTitle() {
            val channel = bound ?: return
            number = numberFor(channel, cards.items)
            title.text = (if (channel in favourited) "★  " else "") +
                (number?.let { "$it  ·  " } ?: "") + channel.name
        }

        fun refreshPlayingMarker() {
            val visible = bound?.focusKey()?.let { it == playingKey } == true
            val next = if (visible) View.VISIBLE else View.GONE
            if (playingMark.visibility != next) {
                playingMark.visibility = next
                updateGuide(System.currentTimeMillis(), false)
            }
        }

        fun updateGuide(now: Long, refresh: Boolean) {
            val channel = bound ?: return
            val airing = current?.takeIf { now >= it.startMs && now < it.stopMs }
            val pct = airing?.let { p ->
                ((now - p.startMs).toDouble() / (p.stopMs - p.startMs) * 100).toInt().coerceIn(0, 100)
            }
            programme.text = airing?.title ?: "Нет данных о передаче"
            progress.visibility = if (pct == null) View.INVISIBLE else View.VISIBLE
            progress.progress = pct ?: 0
            card.contentDescription = buildString {
                number?.let { append("Канал "); append(it); append(". ") }
                append(channel.name)
                if (channel.focusKey() == playingKey) append(". \u0421\u0435\u0439\u0447\u0430\u0441 \u0432\u043e\u0441\u043f\u0440\u043e\u0438\u0437\u0432\u043e\u0434\u0438\u0442\u0441\u044f")
                if (channel in favourited) append(". Избранное")
                if (archiveAvailable) append(". Доступен архив передач")
                airing?.let { append(". Сейчас: "); append(it.title) }
                pct?.let { append(". Прошло "); append(it); append(" процентов") }
            }
            if (!refresh || airing != null || pending || now - queried < 30_000) return
            pending = true
            queried = now
            val version = serial
            schedule(channel) { found ->
                handler.post {
                    if (serial != version || bound != channel) return@post
                    pending = false
                    if (!canLoadVisibleMedia() || !inViewport()) {
                        queried = 0
                        return@post
                    }
                    current = found
                    updateGuide(System.currentTimeMillis(), false)
                }
            }
        }
    }

}
