package ru.jeronimo701.evatv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** A single focusable shelf tile. The holder owns click/long-click listeners. */
internal class ShelfTile(context: Context, colors: TvColors) : LinearLayout(context) {
    private var generation = 0
    private var bound: TvChannel? = null
    private val remoteHold = ChannelHold(this)
    private var baseDescription = ""
    private var programmeLookup: ((TvChannel, (TvProgramme?) -> Unit) -> Unit)? = null
    private var airing: TvProgramme? = null
    private var lastGuideCheck = 0L
    private var guidePending = false
    private var guideTicket = 0
    private val visibleBounds = Rect()
    private var pendingLogo: (() -> Unit)? = null

    /** Start actual work after layout, only when this tile is visible. */
    fun loadVisibleMedia() {
        if (!isAttachedToWindow || !isShown || !getLocalVisibleRect(visibleBounds)) return
        val request = pendingLogo
        pendingLogo = null
        request?.invoke()
        updateProgramme()
    }
    private val programmeTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || (programmeLookup == null && pendingLogo == null)) return
            val visible = isShown && getLocalVisibleRect(visibleBounds)
            if (visible) loadVisibleMedia()
            postDelayed(this, if (visible) 20_000L else 4_000L)
        }
    }
    private val fallback = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(colors.accent)
        setTypeface(typeface, Typeface.BOLD)
        textSize = 25f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val logo = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(7), dp(4), dp(7), dp(4))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val title = TextView(context).apply {
        setTextColor(colors.text)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        textSize = 14f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val programmeTitle = TextView(context).apply {
        setTextColor(colors.secondary)
        gravity = Gravity.CENTER
        textSize = 12f
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private val programmeProgress = ProgrammeProgress(context, colors).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private class ProgrammeProgress(context: Context, private val colors: TvColors) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var fraction = 0f
        override fun onDraw(canvas: Canvas) {
            val radius = height / 2f
            paint.color = (colors.secondary and 0x00ffffff) or (0x50 shl 24)
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
            if (fraction > 0f) {
                paint.color = colors.accent
                val right = width * fraction
                val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - right else 0f
                canvas.drawRoundRect(left, 0f, left + right, height.toFloat(), radius, radius, paint)
            }
        }
    }
    private val archive = ImageView(context).apply {
        setImageResource(R.drawable.archive_time)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val star = TextView(context).apply {
        setTextColor(colors.accent)
        text = "★"
        textSize = 15f
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        orientation = VERTICAL
        isFocusable = true
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) defaultFocusHighlightEnabled = false
        setPadding(dp(8), dp(8), dp(8), dp(5))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(colors.background, 12))
            addState(intArrayOf(), rounded(colors.surface, 12))
        }
        addView(FrameLayout(context).apply {
            background = rounded(colors.background, 8)
            addView(fallback, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(logo, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(archive, FrameLayout.LayoutParams(dp(23), dp(21), Gravity.TOP or Gravity.END))
            addView(star, FrameLayout.LayoutParams(dp(23), dp(21), Gravity.TOP or Gravity.START))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        addView(programmeTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(1) })
        addView(programmeProgress, LayoutParams(LayoutParams.MATCH_PARENT, dp(3)).apply {
            topMargin = dp(3)
            marginStart = dp(3)
            marginEnd = dp(3)
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleProgrammeTick()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(programmeTick)
        if (guidePending) lastGuideCheck = 0L
        guidePending = false
        guideTicket++
        super.onDetachedFromWindow()
    }

    private fun scheduleProgrammeTick() {
        removeCallbacks(programmeTick)
        if (isAttachedToWindow && (programmeLookup != null || pendingLogo != null)) postOnAnimation(programmeTick)
    }

    private fun updateProgramme() {
        val channel = bound ?: return
        val lookup = programmeLookup ?: return
        val now = System.currentTimeMillis()
        renderProgramme(now)
        if (airing?.let { now >= it.startMs && now < it.stopMs } == true ||
            guidePending || now - lastGuideCheck < 25_000L) return
        lastGuideCheck = now
        guidePending = true
        val version = generation
        val ticket = ++guideTicket
        lookup(channel) { item ->
            post {
                if (version != generation || ticket != guideTicket || !isAttachedToWindow || bound !== channel) return@post
                guidePending = false
                airing = item
                renderProgramme(System.currentTimeMillis())
            }
        }
    }

    private fun renderProgramme(now: Long) {
        val programme = airing?.takeIf { now >= it.startMs && now < it.stopMs }
        programmeTitle.visibility = if (programmeLookup == null) View.GONE else View.VISIBLE
        programmeTitle.text = programme?.title ?: "Нет данных о передаче"
        val progress = programme?.let { (now - it.startMs).toDouble() / (it.stopMs - it.startMs) }
        programmeProgress.visibility = when {
            programmeLookup == null -> View.GONE
            progress == null -> View.INVISIBLE
            else -> View.VISIBLE
        }
        programmeProgress.fraction = progress?.toFloat()?.coerceIn(0f, 1f) ?: 0f
        programmeProgress.invalidate()
        contentDescription = if (programme == null) baseDescription else
            "$baseDescription. Сейчас: ${programme.title}. Прошло ${((progress ?: 0.0) * 100).toInt()} процентов"
    }

    fun bind(channel: TvChannel, isFavourite: Boolean, hasArchive: Boolean,
        fallbackLogo: ((TvChannel, (String?) -> Unit) -> Unit)? = null,
        number: Int? = null,
        schedule: ((TvChannel, (TvProgramme?) -> Unit) -> Unit)? = null,
    ) {
        if (bound != channel) remoteHold.cancel()
        bound = channel
        val latest = ++generation
        programmeLookup = schedule
        airing = null
        guidePending = false
        lastGuideCheck = 0L
        title.text = (number?.let { "$it  ·  " } ?: "") + channel.name
        fallback.text = tvLogoInitials(channel.name)
        fallback.visibility = View.VISIBLE
        logo.setImageDrawable(null)
        archive.visibility = if (hasArchive) View.VISIBLE else View.GONE
        star.visibility = if (isFavourite) View.VISIBLE else View.GONE
        baseDescription = buildString {
            number?.let { append("Канал "); append(it); append(". ") }
            append(channel.name)
            if (isFavourite) append(". Избранное")
            if (hasArchive) append(". Доступен архив передач")
        }
        renderProgramme(System.currentTimeMillis())
        fun load(url: String?) {
            if (url.isNullOrBlank() || latest != generation) return
            TvLogoLoader.load(url) { image ->
                if (latest == generation && image != null) {
                    logo.setImageBitmap(image)
                    fallback.visibility = View.INVISIBLE
                }
            }
        }
        val primary = channel.logo?.takeIf(String::isNotBlank)
        pendingLogo = {
            if (primary != null) load(primary)
            else fallbackLogo?.invoke(channel) { url -> post { load(url) } }
        }
        scheduleProgrammeTick()
    }

    fun clear() {
        remoteHold.cancel()
        bound = null
        generation++
        programmeLookup = null
        pendingLogo = null
        airing = null
        guidePending = false
        lastGuideCheck = 0L
        baseDescription = ""
        removeCallbacks(programmeTick)
        renderProgramme(System.currentTimeMillis())
        logo.setImageDrawable(null)
        fallback.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }
}

