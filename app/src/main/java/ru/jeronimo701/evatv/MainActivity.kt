package ru.jeronimo701.evatv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.TextClock
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val appUpdates by lazy {
        TelevaUpdater(this,{message->toast(message)}){title,message,label,action->
            val alert=AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton(if(label==null)"Готово" else "Отмена",null)
            if(label!=null&&action!=null)alert.setPositiveButton(label){_,_->action()}
            alert.showWithRemote()
        }
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val transferWorker = Executors.newSingleThreadExecutor()
    private var transferBusy=false
    private var restoreCommitInProgress=false
    private val playlistWorker=Executors.newSingleThreadExecutor()
    private val playlistNetwork=Executors.newSingleThreadExecutor()
    private val guideProbeWorker=Executors.newFixedThreadPool(2)
    private val playlistStorageLock=PlaylistBackgroundUpdate.cacheLock
    private val quickGuideWorker=java.util.concurrent.ThreadPoolExecutor(
        3,3,15L,java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(28),
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    ).apply{allowCoreThreadTimeOut(true)}
    private val guideLookup = Executors.newFixedThreadPool(2)
    private val programmeSearchWorker=Executors.newSingleThreadExecutor()
    private var programmeSearchJob:java.util.concurrent.Future<*>?=null
    private var programmeSearchPending:Runnable?=null
    private var grid:ChannelGrid?=null
    private var allChannelsShelf: RecyclerView? = null
    private var viewingBox:LinearLayout?=null
    private var continuePreviewButton:Button?=null
    private var previewReturnFocus:java.lang.ref.WeakReference<View>?=null
    private fun retainedPreviewAvailable()=!playerFullscreen&&playing!=null&&player!=null&&
        sources.isNotEmpty()&&viewingBox?.isShown==true
    private fun focusRetainedPreview():Boolean{
        val parent=viewingBox?:return false
        val button=continuePreviewButton?:return false
        if(!retainedPreviewAvailable()||!button.isShown)return false
        parent.descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
        button.isFocusable=true
        val ok=button.requestFocusFromTouch()||button.requestFocus()
        if(ok)handledRemoteKeys.add(KeyEvent.KEYCODE_DPAD_LEFT)
        else {button.isFocusable=false;parent.descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS}
        return ok
    }
    private fun continueRetainedPreview(){
        if(retainedPreviewAvailable())setFullscreen(true)
    }
    private fun routeRetainedPreview(event:KeyEvent):Boolean{
        if(playerFullscreen||phoneRemoteDialog()?.isShowing==true||!retainedPreviewAvailable())return false
        if(event.action!=KeyEvent.ACTION_DOWN)return false
        val key=event.keyCode
        val focus=currentFocus
        if(focus===continuePreviewButton&&key in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_BACK)){
            if(event.repeatCount==0&&(key==KeyEvent.KEYCODE_DPAD_RIGHT||key==KeyEvent.KEYCODE_BACK)){
                if(grid?.focusOpenDrawer()!=true){
                    val target=previewReturnFocus?.get()?.takeIf{it.isShown&&it.isAttachedToWindow}
                    if(target?.requestFocus()!=true)playing?.let{restoreCatalogFocus(it,remoteScopeKey)}
                }
                previewReturnFocus=null
            }
            handledRemoteKeys.add(key)
            return true
        }
        // Shelves have no category drawer: use only their first tile's existing left boundary.
        if(grid==null&&key==KeyEvent.KEYCODE_DPAD_LEFT&&event.repeatCount==0&&focus!=null&&
            shelfFocusTargets.containsKey(focus)){
            val row=focus.parent as? RecyclerView
            if(row?.getChildAdapterPosition(focus)==0){
                previewReturnFocus=java.lang.ref.WeakReference(focus)
                return focusRetainedPreview()
            }
        }
        return false
    }
    private var lastExitBackAt=0L
    private val shelfFocusTargets=java.util.WeakHashMap<View,Pair<String,TvChannel>>()
    private fun fullscreenByDefault()=cfg.getBoolean("channel_fullscreen",false)
    private fun gridMode()=cfg.getBoolean("grid_layout",true)
    private fun cardDensity()=cfg.getInt("card_density",0).coerceIn(0,2)

    private fun playbackPanelStyle():TvPlaybackPanel.Style =
        cfg.getString("playback_panel_style",null)?.let { stored ->
            TvPlaybackPanel.Style.entries.firstOrNull { it.name==stored }
        } ?: TvPlaybackPanel.Style.STANDARD
    @Suppress("DEPRECATION")
    private fun ensurePlaybackPanelStyle(){
        if(cfg.contains("playback_panel_style"))return
        val fresh=runCatching{
            val install=packageManager.getPackageInfo(packageName,0)
            PlaybackPanelGeometry.isFirstInstall(install.firstInstallTime,install.lastUpdateTime)
        }.getOrDefault(false)
        val inferred=if(fresh)TvPlaybackPanel.Style.DOCK else TvPlaybackPanel.Style.STANDARD
        cfg.edit().putString("playback_panel_style",inferred.name).apply()
    }
    private fun playbackPanelOpacity():Int? = if(cfg.contains("playback_panel_opacity"))
        cfg.getInt("playback_panel_opacity",72).coerceIn(0,100) else null
    private fun panelPreference(style:TvPlaybackPanel.Style,kind:String)="playback_panel_"+style.name.lowercase(Locale.ROOT)+"_"+kind
    private fun playbackPanelTuning(style:TvPlaybackPanel.Style=playbackPanelStyle()):PlaybackPanelTuning{
        val tv=packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)||
            resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK==Configuration.UI_MODE_TYPE_TELEVISION
        return PlaybackPanelTuning(
            PlaybackPanelGeometry.clampScale(cfg.getInt(panelPreference(style,"size"),if(tv)120 else 100)),
            cfg.getInt(panelPreference(style,"left"),0).coerceIn(0,24),
            cfg.getInt(panelPreference(style,"right"),0).coerceIn(0,24),
            PlaybackPanelGeometry.clampDockGap(cfg.getInt(panelPreference(style,"gap"),PlaybackPanelGeometry.DEFAULT_DOCK_GAP_DP)),
            cfg.getBoolean(panelPreference(style,"outline"),true))
    }
    private fun playbackPanelAppearance(){
        val modes=listOf(TvPlaybackPanel.Style.STANDARD,TvPlaybackPanel.Style.SPLIT,TvPlaybackPanel.Style.DOCK)
        val labels=listOf("Классическая","Две группы","Правый док")
        val shell=ScrollView(this)
        val body=vbox().apply { setPadding(px(14),px(4),px(14),px(10)) }
        shell.addView(body)
        val preview=PlaybackPanelPreview(this)
        val mode=remoteReadySpinner("Вид панели плеера").apply{
            adapter=spinnerLabels(labels)
            setSelection(modes.indexOf(playbackPanelStyle()).coerceAtLeast(0))
            minimumHeight=px(44)
        }
        val sample=remoteReadySpinner("Режим предпросмотра").apply{
            adapter=spinnerLabels(listOf("Прямой эфир","Архив"))
            minimumHeight=px(44)
        }
        val shadeLabel=text("",14f,true)
        val shade=android.widget.SeekBar(this).apply{
            max=100
            keyProgressIncrement=5
            minHeight=px(44)
            isFocusable=true
            progressTintList=android.content.res.ColorStateList.valueOf(colors.accent)
            thumbTintList=android.content.res.ColorStateList.valueOf(colors.accent)
            contentDescription="Затенение панели"
        }
        fun chosen()=modes.getOrElse(mode.selectedItemPosition){modes.first()}
        fun defaultPercent()=if(chosen()==TvPlaybackPanel.Style.STANDARD)72 else 82
        fun slider(label:String,low:Int,high:Int,key:String,dockLabel:String?=null,value:(PlaybackPanelTuning)->Int):Pair<LinearLayout,(TvPlaybackPanel.Style,PlaybackPanelTuning)->Unit>{
            val title=text(label,14f,true)
            val bar=SeekBar(this).apply{
                max=high-low;keyProgressIncrement=when(key){"size"->5;"gap"->1;else->2};minHeight=px(44);isFocusable=true
                contentDescription=label
                progressTintList=android.content.res.ColorStateList.valueOf(colors.accent)
                thumbTintList=android.content.res.ColorStateList.valueOf(colors.accent)
            }
            val row=vbox().apply{addView(title);addView(bar,LinearLayout.LayoutParams(-1,-2))}
            fun render(style:TvPlaybackPanel.Style,state:PlaybackPanelTuning){
                row.visibility=if(key=="size"||key=="left"&&style==TvPlaybackPanel.Style.SPLIT||
                    key=="right"&&style!=TvPlaybackPanel.Style.STANDARD||key=="gap"&&style==TvPlaybackPanel.Style.DOCK)View.VISIBLE else View.GONE
                bar.progress=value(state)-low
                val displayedLabel=if(style==TvPlaybackPanel.Style.DOCK)dockLabel?:label else label
                bar.contentDescription=displayedLabel
                title.text=displayedLabel+" · "+value(state)+if(key=="gap")" dp" else "%"
            }
            bar.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(view:SeekBar?,progress:Int,fromUser:Boolean){
                    if(!fromUser)return
                    val style=chosen()
                    cfg.edit().putInt(panelPreference(style,key),progress+low).apply()
                    val state=playbackPanelTuning(style)
                    render(style,state)
                    preview.show(style,colors.accent,playbackPanelOpacity(),sample.selectedItemPosition==1,state)
                }
                override fun onStartTrackingTouch(view:SeekBar?)=Unit
                override fun onStopTrackingTouch(view:SeekBar?)=Unit
            })
            return row to ::render
        }
        val scaleSlider=slider("Размер кнопок и подсказок",PlaybackPanelGeometry.MIN_SCALE_PERCENT,PlaybackPanelGeometry.MAX_SCALE_PERCENT,"size"){it.percent}
        val leftSlider=slider("Сдвиг левой панели к центру",0,24,"left"){it.left}
        val rightSlider=slider("Сдвиг правой панели к центру",0,24,"right",dockLabel="Сдвиг к центру"){it.right}
        val gapSlider=slider("Расстояние между кнопками",0,PlaybackPanelGeometry.MAX_DOCK_GAP_DP,"gap"){it.gapDp}
        val sliders=listOf(scaleSlider,leftSlider,rightSlider,gapSlider)
        val outlineOption=CheckBox(this).apply{
            text="Кайма панелей и кнопок"
            minHeight=px(44)
            isFocusable=true
            setTextColor(Color.WHITE)
            buttonTintList=android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(colors.accent,Color.LTGRAY))
        }
        lateinit var resetTuning:Button
        fun redraw(){
            val value=playbackPanelOpacity()
            shade.progress=value?:defaultPercent()
            shadeLabel.text=if(value==null)"Затенение · по умолчанию" else "Затенение · ${value}%"
            val style=chosen()
            val tuning=playbackPanelTuning(style)
            sliders.forEach{it.second(style,tuning)}
            outlineOption.visibility=if(style==TvPlaybackPanel.Style.STANDARD)View.GONE else View.VISIBLE
            outlineOption.isChecked=tuning.outlined
            resetTuning.text=if(style==TvPlaybackPanel.Style.DOCK)"Сбросить размер, сдвиг и расстояние" else "Сбросить размер и сдвиг"
            preview.show(style,colors.accent,value,sample.selectedItemPosition==1,tuning)
        }
        fun selectChanged(action:()->Unit)=object:AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){action()}
            override fun onNothingSelected(parent:AdapterView<*>?){}
        }
        body.addView(mode,LinearLayout.LayoutParams(-1,-2))
        body.addView(sample,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(4)})
        body.addView(preview,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(8);bottomMargin=px(10)})
        sliders.forEach{body.addView(it.first,LinearLayout.LayoutParams(-1,-2))}
        resetTuning=button("Сбросить размер и сдвиг"){
            val style=chosen()
            cfg.edit().remove(panelPreference(style,"size")).remove(panelPreference(style,"left"))
                .remove(panelPreference(style,"right")).remove(panelPreference(style,"gap")).apply()
            redraw()
        }
        body.addView(resetTuning,LinearLayout.LayoutParams(-1,-2))
        body.addView(outlineOption,LinearLayout.LayoutParams(-1,-2))
        outlineOption.setOnClickListener{
            cfg.edit().putBoolean(panelPreference(chosen(),"outline"),outlineOption.isChecked).apply()
            redraw()
        }
        body.addView(shadeLabel,LinearLayout.LayoutParams(-1,-2))
        body.addView(shade,LinearLayout.LayoutParams(-1,-2))
        body.addView(text("0% — прозрачная · 100% — почти чёрная",13f,true),LinearLayout.LayoutParams(-1,-2))
        body.addView(button("Сбросить затенение"){cfg.edit().remove("playback_panel_opacity").apply();redraw()},
            LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(8)})
        mode.onItemSelectedListener=selectChanged{
            val current=chosen()
            if(current!=playbackPanelStyle())cfg.edit().putString("playback_panel_style",current.name).apply()
            redraw()
        }
        sample.onItemSelectedListener=selectChanged{redraw()}
        shade.setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(bar:android.widget.SeekBar?,value:Int,fromUser:Boolean){
                if(!fromUser)return
                cfg.edit().putInt("playback_panel_opacity",value).apply()
                shadeLabel.text="Затенение · ${value}%"
                preview.show(chosen(),colors.accent,value,sample.selectedItemPosition==1,playbackPanelTuning(chosen()))
            }
            override fun onStartTrackingTouch(bar:android.widget.SeekBar?){}
            override fun onStopTrackingTouch(bar:android.widget.SeekBar?){}
        })
        redraw()
        AlertDialog.Builder(this).setTitle("Панель плеера").setView(shell).setNegativeButton("Готово",null).showWithRemote()
    }

    private val main = Handler(Looper.getMainLooper())
    private val cfg by lazy { getSharedPreferences("private_tv_settings", MODE_PRIVATE) }
    private fun guideProgrammePreviewEnabled()=cfg.getBoolean(GuideProgrammePreviewPreference.KEY,GuideProgrammePreviewPreference.DEFAULT_ENABLED)
    private lateinit var screen: LinearLayout
    private var catalogueHeader:LinearLayout?=null
    private var catalogueSearch:View?=null
    private val shelfViewportRefresh = Runnable {
        if (!isDestroyed && !playerFullscreen && grid == null && ::shelves.isInitialized) {
            val bounds = android.graphics.Rect()
            fun refresh(view:View) {
                if (!view.isShown || !view.getLocalVisibleRect(bounds)) return
                if(view is ShelfTile) view.loadVisibleMedia()
                else if(view is ViewGroup) for(i in 0 until view.childCount) refresh(view.getChildAt(i))
            }
            refresh(shelves)
        }
    }
    private var catalogueScroll:ScrollView?=null
    private var beforeHeader:View?=null
    private var headerArrow=0
    private val catalogueHeaderHeight get()=px(72)
    private lateinit var shelves: LinearLayout
    private var shelfSettingsButton:View?=null
    private lateinit var note: TextView
    private lateinit var now: TextView
    private var archiveControls: List<Button> = emptyList()
    private var archiveActionRow: LinearLayout? = null
    private var archiveFullscreenActions: LinearLayout? = null
    private var lastGuideUiStamp=0L
    private var lastGuideUiRevision=0L
    private var lastGuideLogoPreview=0L
    private var lastGuideProgrammePreview=0L
    private var lastGuideUiKey=""
    private val guideUiListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,changedKey ->
        if(changedKey!="programme_preview_signal"||guideProgrammePreviewEnabled())main.post {
            if(isDestroyed||loadedMode.isBlank()) return@post
            val key=loadedMode
            if(lastGuideUiKey!=key){lastGuideUiKey=key;lastGuideUiRevision=0L;lastGuideUiStamp=0L;lastGuideLogoPreview=0L;lastGuideProgrammePreview=0L}
            val preview=GuideJobs.previewRevision(key)
            val programmePreview=if(guideProgrammePreviewEnabled())GuideJobs.programmePreviewRevision(key)else 0L
            val previewChanged=preview!=lastGuideLogoPreview||programmePreview!=lastGuideProgrammePreview
            lastGuideLogoPreview=preview;lastGuideProgrammePreview=programmePreview
            val revision=GuideJobs.indexRevision(applicationContext,key)
            val committed=revision!=0L&&revision!=lastGuideUiRevision
            if(committed){lastGuideUiRevision=revision;syncOfflineTransferPolicy()}
            val progress=GuideJobs.progress(applicationContext,key)
            val completed=progress!=null&&progress.phase in setOf(GuideJobs.Phase.DONE,GuideJobs.Phase.FAILED)&&
                progress.finishedAt!=lastGuideUiStamp
            if(completed&&progress!=null){
                syncOfflineTransferPolicy()
                lastGuideUiStamp=progress.finishedAt
                when {
                    progress.partial -> toast("Телепрограмма обновлена частично. Подробности в настройках.",NoticeTone.WARNING)
                    progress.storageLimited -> toast("Мало места. Сохранённая телепрограмма доступна.",NoticeTone.WARNING)
                    progress.phase==GuideJobs.Phase.FAILED &&
                        progress.feeds.any{it==GuideJobs.FeedResult.KEPT_CACHE} ->
                        toast("Осталась сохранённая телепрограмма. Подробности в настройках.",NoticeTone.WARNING)
                    progress.phase==GuideJobs.Phase.FAILED ->
                        toast("Не удалось обновить телепрограмму. Подробности в настройках.",NoticeTone.ERROR)
                    else -> toast("Телепрограмма обновлена")
                }
            }
            if(committed||(guideProgrammePreviewEnabled()&&previewChanged))refreshNowNext?.invoke()
            if((!committed&&!previewChanged)||playerFullscreen)return@post
            val displayed=grid
            if(displayed!=null)displayed.refreshVisibleGuideMetadata()
            else refreshVisibleShelfLogos(shelves)
        }
    }
    private fun refreshVisibleShelfLogos(container:ViewGroup){
        for(i in 0 until container.childCount) {
            val child=container.getChildAt(i)
            if(child is RecyclerView){
                child.post{
                    if(child.isAttachedToWindow)for(n in 0 until child.childCount) {
                        val index=child.getChildAdapterPosition(child.getChildAt(n))
                        if(index!=RecyclerView.NO_POSITION)child.adapter?.notifyItemChanged(index)
                    }
                }
            }else if(child is ViewGroup)refreshVisibleShelfLogos(child)
        }
    }
    private enum class NoticeTone { NORMAL, WARNING, ERROR }
    private var noticeView: TextView? = null
    private var settingsDialog: AlertDialog? = null
    private var phoneRemote: PhoneRemotePad? = null
    private var phoneRemoteExpanded=false
    private var phoneRemoteToken: android.os.IBinder? = null
    private var phoneRemoteWindow:WindowManager.LayoutParams? = null
    private var phoneRemoteInsetX:Int? = null
    private var phoneRemoteInsetY:Int? = null
    private val phoneRemoteRememberedFocus=java.util.WeakHashMap<View,java.lang.ref.WeakReference<View>>()
    private val phoneRemoteObserved=java.util.WeakHashMap<View,Boolean>()

    private fun watchPhoneRemoteFocus(decor:View){
        if(phoneRemoteObserved.put(decor,true)==true)return
        decor.findFocus()?.takeIf{!decor.isInTouchMode}?.let{
            phoneRemoteRememberedFocus[decor]=java.lang.ref.WeakReference(it)
        }
        // Touching the transparent pad may put the window in touch mode and clear TV focus.
        // Remember the last focused real control, independently for each dialog.
        decor.viewTreeObserver.addOnGlobalFocusChangeListener{ old,new ->
            val candidate=if(decor.isInTouchMode)old else new?:old
            if(candidate!=null&&candidate.isShown&&isChildOf(candidate,decor))
                phoneRemoteRememberedFocus[decor]=java.lang.ref.WeakReference(candidate)
        }
    }

    private fun phoneRemoteEnabled():Boolean {
        val realTv=(resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature("android.software.leanback")
        return !realTv&&cfg.getBoolean("show_screen_remote",controlMode()==2)
    }

    private val phoneRemoteAuxDialogs=ArrayList<AlertDialog>()

    private fun phoneRemoteDialog():android.app.Dialog? =
        phoneRemoteAuxDialogs.lastOrNull{it.isShowing}
            ?: listOf(portalDialog,remoteDialog,settingsDialog).firstOrNull{it?.isShowing==true}

    private fun dialogControlBackground()=StateListDrawable().apply{
        addState(intArrayOf(android.R.attr.state_pressed),glass(12,248,pressed=true))
        addState(intArrayOf(android.R.attr.state_focused),glass(12,248,focused=true))
        addState(intArrayOf(),glass(12,218))
    }

    private fun AlertDialog.styleTelevaDialog(){
        window?.setBackgroundDrawable(android.graphics.drawable.InsetDrawable(glass(22,250),px(8)))
        val titleId=resources.getIdentifier("alertTitle","id","android")
        if(titleId!=0)findViewById<TextView>(titleId)?.apply{
            setTextColor(Color.WHITE)
            setTypeface(typeface,Typeface.BOLD)
        }
        findViewById<TextView>(android.R.id.message)?.apply{
            setTextColor(Color.WHITE)
            setLineSpacing(px(2).toFloat(),1f)
        }
        for(which in listOf(AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL)){
            getButton(which)?.apply{
                isAllCaps=false
                setTextColor(Color.WHITE)
                textSize=14f
                minHeight=px(44)
                setPadding(px(12),px(3),px(12),px(3))
                background=dialogControlBackground()
                (layoutParams as? ViewGroup.MarginLayoutParams)?.let{ lp ->
                    lp.marginStart=px(4)
                    lp.marginEnd=px(4)
                    layoutParams=lp
                }
            }
        }
        listView?.apply{
            selector=StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_pressed),glass(10,248,pressed=true))
                addState(intArrayOf(),glass(10,248,focused=true))
            }
            divider=android.graphics.drawable.ColorDrawable(0x24ffffff)
            dividerHeight=px(1)
        }
    }

    private fun pickerRows(items:List<String>,checked:Boolean=false):ArrayAdapter<String> =
        object:ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,items){
            override fun getView(position:Int,reuse:View?,parent:ViewGroup):View{
                val row=if(checked)
                    (reuse as? CheckedTextView)?:CheckedTextView(this@MainActivity).apply{
                        setCheckMarkDrawable(StateListDrawable().apply{
                            addState(intArrayOf(android.R.attr.state_checked),
                                requireNotNull(this@MainActivity.getDrawable(android.R.drawable.checkbox_on_background)))
                            addState(intArrayOf(),android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                        })
                        checkMarkTintList=android.content.res.ColorStateList.valueOf(colors.accent)
                    }
                else (reuse as? TextView)?:text("")
                return row.apply{
                    text=getItem(position).orEmpty()
                    setTextColor(Color.WHITE)
                    textSize=15f
                    minHeight=px(44)
                    setPaddingRelative(px(16),px(4),px(16),px(4))
                    gravity=Gravity.CENTER_VERTICAL
                }.also{ if(it is CheckedTextView)it.isChecked=false }
            }
        }

    private fun spinnerLabels(items:List<String>):ArrayAdapter<String> =
        object:ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,items){
            override fun getView(position:Int,reuse:View?,parent:ViewGroup):View =
                ((reuse as? TextView)?:text("")).apply{
                    text=getItem(position).orEmpty()+"  ▾"
                    textSize=15f
                    minHeight=px(44)
                    setPaddingRelative(px(12),px(4),px(10),px(4))
                    gravity=Gravity.CENTER_VERTICAL
                    maxLines=2
                }
        }

    private fun AlertDialog.Builder.showWithRemote():AlertDialog {
        val outer=phoneRemoteDialog()
        val restore=outer?.currentFocus?:currentFocus
        val dialog=create()
        phoneRemoteAuxDialogs.add(dialog)
        dialog.setOnDismissListener{
            phoneRemoteAuxDialogs.remove(dialog)
            main.post{
                syncPhoneRemote()
                if((phoneRemoteEnabled()||outer!=null&&outer===settingsDialog&&!usesTouch())&&
                    phoneRemoteDialog()===outer&&restore?.isShown==true)
                    restore.requestFocus()
            }
        }
        dialog.show()
        dialog.styleTelevaDialog()
        main.post{syncPhoneRemote()}
        return dialog
    }

    private fun remoteReadySpinner(title:String="Выбор"):Spinner = object:Spinner(this) {
        override fun performClick():Boolean {
            val items=(0 until count).map{adapter.getItem(it).toString()}
            if(items.isEmpty())return false
            val selected=selectedItemPosition.coerceIn(0,items.lastIndex)
            val dialog=AlertDialog.Builder(this@MainActivity).setTitle(title)
                .setSingleChoiceItems(pickerRows(items,checked=true),selected){ popup,index ->
                    setSelection(index)
                    popup.dismiss()
                }.setNegativeButton("Назад",null).showWithRemote()
            if(!usesTouch()||phoneRemoteEnabled())dialog.listView.apply{
                requestFocusFromTouch()
                requestFocus()
                setSelection(selected)
            }
            return true
        }
    }.apply{
        background=dialogControlBackground()
        minimumHeight=px(44)
    }

    private fun removePhoneRemote(){
        phoneRemote?.let{ pad ->
            runCatching{windowManager.removeViewImmediate(pad)}
        }
        phoneRemote=null;phoneRemoteWindow=null;phoneRemoteToken=null
    }

    private fun clampPhoneRemote(params:WindowManager.LayoutParams){
        val dm=resources.displayMetrics
        val dp=if(phoneRemoteExpanded)150 else 46
        val edge=px(6)
        params.x=params.x.coerceIn(edge,(dm.widthPixels-px(dp)-edge).coerceAtLeast(edge))
        params.y=params.y.coerceIn(edge,(dm.heightPixels-px(dp)-edge).coerceAtLeast(edge))
    }

    private fun movePhoneRemote(dx:Int,dy:Int){
        val pad=phoneRemote?:return
        val params=phoneRemoteWindow?:return
        // TOP|RIGHT: x is the inset from the right edge, not the left-origin coordinate.
        params.x-=dx
        params.y+=dy
        clampPhoneRemote(params)
        phoneRemoteInsetX=params.x;phoneRemoteInsetY=params.y
        if(pad.isAttachedToWindow)runCatching{windowManager.updateViewLayout(pad,params)}
    }

    private fun syncPhoneRemote(rebuild:Boolean=false){
        if(isDestroyed||isFinishing||!allowPlay)return
        if(!phoneRemoteEnabled()){
            removePhoneRemote()
            phoneRemoteExpanded=false
            return
        }
        val dialog=phoneRemoteDialog()
        val decor=(dialog?.window?:window).decorView
        val token=decor.windowToken?:return
        watchPhoneRemoteFocus(decor)
        if(!rebuild&&phoneRemoteToken==token&&phoneRemote?.isAttachedToWindow==true)return
        removePhoneRemote()
        val pad=PhoneRemotePad(this,colors,phoneRemoteExpanded,{ open ->
            phoneRemoteExpanded=open
            syncPhoneRemote(true)
        } ,::dispatchPhoneRemoteKey,::dispatchPhoneTimelineHold,::movePhoneRemote)
        pad.elevation=px(12).toFloat()
        // The token only establishes z-order above the active app/dialog window. Neither the
        // coordinates nor the input surface belongs to that menu; keys still target it.
        val params=WindowManager.LayoutParams(
            -2,-2,WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply{
            this.token=token
            if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
            gravity=Gravity.TOP or Gravity.RIGHT
            x=phoneRemoteInsetX?:px(10)
            y=phoneRemoteInsetY?:px(58)
            title="Телева: экранный пульт"
        }
        clampPhoneRemote(params)
        try{
            windowManager.addView(pad,params)
            phoneRemote=pad;phoneRemoteWindow=params;phoneRemoteToken=token
        }catch(_:WindowManager.BadTokenException){
            // A transient dialog may have been dismissed while its window was being attached.
        }catch(_:IllegalStateException){
            // The active window will synchronize the pad on its next focus change.
        }
    }

    private var dispatchingScreenRemote=false
    private fun seekDirection(key:Int):Int{
        val direction=when(key){
            KeyEvent.KEYCODE_DPAD_UP->PlaybackDirection.UP
            KeyEvent.KEYCODE_DPAD_DOWN->PlaybackDirection.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT->PlaybackDirection.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT->PlaybackDirection.RIGHT
            else->return 0
        }
        return HiddenArchiveSeekFeedback.direction(direction,remoteMode())
    }
    private val hiddenSeek=ArchiveSeekHold(30_000L,10_000L)
    private var hiddenSeekOrigin:HiddenArchiveSeekFeedback.Snapshot?=null
    private var hiddenSeekProgramme:TvProgramme?=null
    private var hiddenSeekChannel:TvChannel?=null
    private var hiddenSeekEpoch=-1
    private var hiddenSeekKey=0
    private val hiddenHeldKeys=mutableSetOf<Int>()
    private var hiddenSeekFading:View?=null
    private var hiddenSeekView:LinearLayout?=null
    private var hiddenSeekLabel:TextView?=null
    private var hiddenSeekProgress:HiddenArchiveSeekRail?=null
    private val hideHiddenSeek=Runnable{dismissHiddenSeek(true)}
    private fun hiddenSeekAllowed()=archive&&playerFullscreen&&!customControlsVisible()&&!controllerVisible&&
        nowNextOverlay==null&&phoneRemoteDialog()==null&&remoteDialog?.isShowing!=true&&allowPlay&&
        window.decorView.hasWindowFocus()&&playing!=null&&playingArchiveProgramme!=null
    private fun hiddenSeekValid()=hiddenSeekAllowed()&&hiddenSeekOrigin!=null&&hiddenSeekChannel===playing&&
        hiddenSeekProgramme===playingArchiveProgramme&&hiddenSeekEpoch==playbackEpoch
    private fun dismissHiddenSeek(fade:Boolean=false){
        main.removeCallbacks(hideHiddenSeek)
        hiddenSeekFading?.let{it.animate().cancel();(it.parent as? ViewGroup)?.removeView(it)};hiddenSeekFading=null
        val view=hiddenSeekView?:return
        hiddenSeekView=null;hiddenSeekLabel=null;hiddenSeekProgress=null
        view.animate().cancel()
        if(fade&&(Build.VERSION.SDK_INT<26||android.animation.ValueAnimator.areAnimatorsEnabled())&&view.isAttachedToWindow){
            hiddenSeekFading=view;view.animate().alpha(0f).setDuration(150L).withEndAction{(view.parent as? ViewGroup)?.removeView(view);if(hiddenSeekFading===view)hiddenSeekFading=null}.start()
        }
        else (view.parent as? ViewGroup)?.removeView(view)
    }
    private fun cancelHiddenSeek(){
        hiddenSeek.cancel();hiddenSeekOrigin=null;hiddenSeekProgramme=null;hiddenSeekChannel=null;hiddenSeekKey=0
        main.removeCallbacks(hiddenSeekTick);fullscreenRoot?.removeCallbacks(hiddenSeekTick)
        dismissHiddenSeek()
    }
    private fun showHiddenSeek(value:HiddenArchiveSeekFeedback.Display){
        val root=fullscreenRoot?:return
        if(hiddenSeekView==null){
            val scale=playbackPanelTuning().percent/100f
            val width=minOf((px(235)*scale).toInt(),(root.width-px(24)).takeIf{it>0}?:px(235))
            val plate=vbox().apply{
                gravity=Gravity.CENTER
                isFocusable=false;isClickable=false
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                val (top,bottom,edge)=if(playbackPanelStyle()==TvPlaybackPanel.Style.STANDARD)
                    PlaybackPanelEdge.glassColors(playbackPanelOpacity(),0x9B32342C.toInt(),0xBE1D201B.toInt(),0x42E4E0C7)
                    else PlaybackPanelEdge.glassColors(playbackPanelOpacity(),0xBF151812.toInt(),0xCC10120F.toInt(),0x4BE4E0C7)
                background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(top,bottom)).apply{
                    cornerRadius=px(12).toFloat();setStroke(px(1),edge)
                }
                setPadding((px(12)*scale).toInt(),px(7),(px(12)*scale).toInt(),px(8))
            }
            val label=text("",(15f*scale).coerceIn(12f,30f)).apply{
                gravity=Gravity.CENTER;maxLines=1;isFocusable=false;isClickable=false
                setTextColor(Color.WHITE);setShadowLayer(px(3).toFloat(),0f,px(1).toFloat(),Color.BLACK)
                ellipsize=android.text.TextUtils.TruncateAt.END
                // Keep long deltas readable on narrow displays; only the label may scale down.
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this,10,
                    (15f*scale).toInt().coerceIn(12,30),1,android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            val rail=HiddenArchiveSeekRail(this,colors.accent)
            plate.addView(label,LinearLayout.LayoutParams(-1,-2))
            plate.addView(rail,LinearLayout.LayoutParams(-1,(px(3)*scale).toInt().coerceAtLeast(1)).apply{topMargin=px(5)})
            root.addView(plate,FrameLayout.LayoutParams(width,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply{
                bottomMargin=(px(14)*scale).toInt()
            })
            hiddenSeekView=plate;hiddenSeekLabel=label;hiddenSeekProgress=rail
        }
        hiddenSeekLabel?.let{if(it.text!=value.label)it.text=value.label}
        hiddenSeekProgress?.progress=value.progress
    }
    private fun hiddenSeekDisplay(wanted:Long,allowBoundary:Boolean):HiddenArchiveSeekFeedback.Display?{
        val origin=hiddenSeekOrigin?:return null
        val c=hiddenSeekChannel?:return null
        val current=hiddenSeekProgramme?:return null
        val now=System.currentTimeMillis()
        val preferred=sources.getOrNull(activeSource)?.second
        val move=if(allowBoundary&&preferred!=null)ArchiveBoundaryPolicy.resolve(c,current,wanted,
            archiveManualPrevious,archiveManualNext,now,preferred,archiveByTime)else null
        return if(move!=null)HiddenArchiveSeekFeedback.display(origin,move.programme.startMs,move.offset,
            ArchiveTimelineRules.availableLength(move.programme.startMs,move.programme.stopMs,now))
        else HiddenArchiveSeekFeedback.display(origin,current.startMs,wanted,origin.length)
    }
    private val hiddenSeekTick=object:Runnable{
        override fun run(){
            if(!hiddenSeekValid()){cancelHiddenSeek();return}
            val length=hiddenSeekOrigin?.length?:return
            val tick=hiddenSeek.tick(SystemClock.uptimeMillis(),length)
            if(tick.cancelled){cancelHiddenSeek();return}
            // On first hold frame replace a possible adjacent tap preview with the within-slice target.
            (tick.preview?:hiddenSeek.preview)?.let{hiddenSeekDisplay(it,false)?.let(::showHiddenSeek)}
            if(hiddenSeek.active){
                if(tick.moving)fullscreenRoot?.postOnAnimation(this) else main.postDelayed(this,ArchiveSeekHold.BOUNDARY_POLL_MS)
            }
        }
    }
    private fun beginHiddenSeek(key:Int,repeat:Boolean):Boolean{
        val direction=seekDirection(key)
        if(direction==0||!hiddenSeekAllowed())return false
        if(repeat&&!hiddenHeldKeys.contains(key))return false
        if(!hiddenSeek.active){
            if(repeat||!canSeekArchive())return false
            val current=playingArchiveProgramme?:return false
            val c=playing?:return false
            val length=archiveDisplayLength()
            if(length<=0)return false
            dismissHiddenSeek()
            hiddenSeekOrigin=HiddenArchiveSeekFeedback.Snapshot(current.startMs,ArchiveTimelineRules.target(archivePosition(),length),length)
            hiddenSeekProgramme=current;hiddenSeekChannel=c;hiddenSeekEpoch=playbackEpoch
        }else if(!hiddenSeekValid()){cancelHiddenSeek();return false}
        val origin=hiddenSeekOrigin?:return false
        hiddenHeldKeys.add(key)
        val now=SystemClock.uptimeMillis()
        val initial=hiddenSeek.down(direction,origin.position,origin.length,now,repeat=repeat)
        if(initial!=null){
            hiddenSeekKey=key
            val delay=hiddenSeek.delayUntilMotion(now)
            hiddenSeekDisplay(hiddenSeek.tapTarget()?:initial,delay>0L)?.let(::showHiddenSeek)
            main.removeCallbacks(hiddenSeekTick);fullscreenRoot?.removeCallbacks(hiddenSeekTick)
            main.postDelayed(hiddenSeekTick,delay)
        }
        return true
    }
    private fun finishHiddenSeek(key:Int,cancel:Boolean):Boolean{
        if(!hiddenHeldKeys.remove(key))return false
        if(key!=hiddenSeekKey)return true
        if(cancel||!hiddenSeekValid()){cancelHiddenSeek();return true}
        val origin=hiddenSeekOrigin?:return true
        val direction=seekDirection(key)
        val wanted=hiddenSeek.release(direction,false,SystemClock.uptimeMillis(),origin.length,allowBoundaryTap=true)
        if(wanted==null){cancelHiddenSeek();return true}
        cancelHiddenSeek()
        // Exactly one actual jump. TEST27 resolves the seam and preserves the player's play/pause state.
        if(jumpArchive(wanted,manualBoundary=true)){
            val current=playingArchiveProgramme?:return true
            val length=if(current.startMs==origin.start)origin.length else archiveAvailableLength()
            showHiddenSeek(HiddenArchiveSeekFeedback.display(origin,current.startMs,archiveStartMs,length))
            main.postDelayed(hideHiddenSeek,950L)
        }
        return true
    }
    private fun routeHiddenArchiveKey(event:KeyEvent):Boolean{
        val key=event.keyCode
        if(event.action==KeyEvent.ACTION_UP&&hiddenHeldKeys.contains(key))return finishHiddenSeek(key,event.isCanceled)
        if(event.action!=KeyEvent.ACTION_DOWN)return false
        if(event.repeatCount>0&&hiddenHeldKeys.contains(key)){
            if(hiddenSeek.active&&hiddenSeekValid())beginHiddenSeek(key,true)
            return true
        }
        if(event.repeatCount==0){
            hiddenHeldKeys.remove(key)
            if(seekDirection(key)!=0&&(controlMode()!=1||dispatchingScreenRemote)&&beginHiddenSeek(key,false))return true
            if(hiddenSeek.active||hiddenSeekView!=null||hiddenSeekFading!=null)cancelHiddenSeek()
        }
        return false
    }
    private fun dispatchPhoneTimelineHold(code:Int,action:Int):Boolean{
        if(action==MotionEvent.ACTION_DOWN&&beginHiddenSeek(code,false))return true
        if((action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)&&hiddenHeldKeys.contains(code))
            return finishHiddenSeek(code,action==MotionEvent.ACTION_CANCEL)
        if(code!=KeyEvent.KEYCODE_DPAD_LEFT&&code!=KeyEvent.KEYCODE_DPAD_RIGHT)return false
        val panel=playbackPanel?:return false
        val direction=if(code==KeyEvent.KEYCODE_DPAD_LEFT)-1 else 1
        if(action==MotionEvent.ACTION_DOWN){
            if(!archive||!playerFullscreen||!customControlsVisible()||!panel.timelineFocused()||phoneRemoteDialog()!=null)return false
            renewControlsDeadline()
            return panel.beginRemoteSeek(direction,virtual=true)
        }
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            val cancel=action==MotionEvent.ACTION_CANCEL||!archive||!customControlsVisible()||!panel.timelineFocused()
            panel.finishRemoteSeek(direction,cancel)
            renewControlsDeadline()
            return true
        }
        return false
    }
    private fun dispatchPhoneRemoteKey(code:Int){
        if(code!=KeyEvent.KEYCODE_BACK)lastExitBackAt=0L
        val dlg=phoneRemoteDialog()
        val win=dlg?.window?:window
        val decor=win.decorView
        if(code==KeyEvent.KEYCODE_MENU){
            if(dlg!=null)dlg.dismiss()
            else if(playerFullscreen&&playing!=null){
                if(customControlsVisible())hideCustomControls()
                showPlayerOptions()
            }else if(grid!=null)grid?.openCategories() else focusShelfSettings()
            return
        }
        if(code!=KeyEvent.KEYCODE_BACK&&decor.isInTouchMode){
            val candidates=ArrayList<View>()
            decor.addFocusables(candidates,View.FOCUS_FORWARD,View.FOCUSABLES_ALL)
            val remembered=phoneRemoteRememberedFocus[decor]?.get()?.takeIf{ it.isShown&&it.isFocusable&&isChildOf(it,decor) }
            val current=decor.findFocus()?.takeIf{it.isShown&&it.isFocusable}
            (remembered?:current?:candidates.firstOrNull())?.requestFocusFromTouch()
        }
        val time=android.os.SystemClock.uptimeMillis()
        fun send(action:Int):Boolean {
            val key=KeyEvent(time,time,action,code,0,0,0,0,0,android.view.InputDevice.SOURCE_DPAD)
            dispatchingScreenRemote=true
            return try{if(dlg!=null)dlg.dispatchKeyEvent(key) else dispatchKeyEvent(key)}
                finally{dispatchingScreenRemote=false}
        }
        val handled=send(KeyEvent.ACTION_DOWN)
        // A real D-pad reaches ViewRoot's focus search when a view does not consume the key.
        // These in-app key events bypass ViewRoot, so perform that step only if unhandled.
        if(!handled&&phoneRemoteDialog()===dlg){
            val direction=when(code){
                KeyEvent.KEYCODE_DPAD_UP->View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN->View.FOCUS_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT->View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT->View.FOCUS_RIGHT
                else->null
            }
            if(direction!=null){
                val current=decor.findFocus()
                val target=current?.focusSearch(direction)
                if(target!=null&&target!==current&&target.isShown&&isChildOf(target,decor))
                    target.requestFocus(direction)
            }
        }
        send(KeyEvent.ACTION_UP)
    }
    private val dismissNotice = Runnable { slideNoticeOut() }
    private var playbackPanel: TvPlaybackPanel? = null
    private val hidePlaybackPanel=Runnable {
        if(playbackPanel?.timelineInteracting()==true)renewControlsDeadline() else hideCustomControls()
    }
    private var nowNextOverlay:View?=null
    private var refreshNowNext:(()->Unit)?=null
    private val hideNowNextOverlay=Runnable { dismissNowNext(true) }

    private fun dismissNowNext(animated:Boolean) {
        main.removeCallbacks(hideNowNextOverlay)
        refreshNowNext=null
        val overlay=nowNextOverlay?:return
        overlay.animate().cancel()
        fun remove() {
            (overlay.parent as? ViewGroup)?.removeView(overlay)
            if(nowNextOverlay===overlay){nowNextOverlay=null;syncClock()}
        }
        if(animated&&overlay.isAttachedToWindow)overlay.animate().alpha(0f)
            .translationY(px(6).toFloat()).setDuration(240L).withEndAction{remove()}.start()
        else remove()
    }
    private val playbackUiTick=object:Runnable {
        override fun run() {
            if(playbackPanel?.visibility!=View.VISIBLE)return
            updatePlaybackPanel()
            main.postDelayed(this,450L)
        }
    }
    private var archiveTime: TextView? = null
    private val archiveTick = object : Runnable {
        override fun run() {
            if (!allowPlay || !archive) return
            if(player?.isPlaying==true)advanceArchiveIfReady()
            updateArchiveTime()
            main.postDelayed(this, 250L)
        }
    }
    private var recentRow: LinearLayout? = null
    private var favoriteRow: LinearLayout? = null
    private lateinit var video: TelevaAspectPlayerView
    private var player: ExoPlayer? = null
    private var videoDecoderInfo:String?=null
    private fun describeVideoDecoder(name:String):String{
        val safe=name.take(96).filter{it.isLetterOrDigit()||it in ".-_"}
        val type=if(Build.VERSION.SDK_INT>=29)runCatching{
            val codec=android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS)
                .codecInfos.firstOrNull{it.name==name}
            when{codec?.isSoftwareOnly==true->"SW";codec?.isHardwareAccelerated==true->"HW";else->"?"}
        }.getOrDefault("?")else "?"
        return "$safe · $type"
    }
    private var playingAspectKey:String?=null
    private val channelGain=ChannelGainAudioProcessor()
    private var outputAudioConfig:androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig?=null
    private fun gainDb()=ChannelGainPreferences.get(cfg.getString(ChannelGainPreferences.KEY,"").orEmpty(),playingAspectKey)
    private fun saveChannelGain(key:String,db:Int):Boolean {
        if(key!=playingAspectKey)return false
        val encoded=ChannelGainPreferences.withGain(cfg.getString(ChannelGainPreferences.KEY,"").orEmpty(),key,db)
            ?:run{toast("Достигнут предел сохранённых настроек громкости",NoticeTone.ERROR);return false}
        cfg.edit().putString(ChannelGainPreferences.KEY,encoded).apply();channelGain.setGain(db)
        return true
    }
    private fun channelGainStatus():String{
        val db=gainDb();val label=ChannelGainPreferences.label(db)
        if(db==0)return "Громкость канала: $label · без изменений"
        val out=outputAudioConfig
        val detail=when{
            out!=null&&(out.encoding!=androidx.media3.common.C.ENCODING_PCM_16BIT||out.offload||out.tunneling)->"прямой аудиовыход · коррекция недоступна"
            channelGain.pcmSeen->"PCM · ограничитель пиков"
            else->"ожидание PCM; прямой выход не изменяется"
        }
        return "Громкость канала: $label · $detail"+if(ChannelGainPreferences.strongBoost(db))" · возможны искажения" else ""
    }
    private fun afrEnabled()=cfg.getBoolean(AfrPreference.KEY,AfrPreference.DEFAULT)
    private val afrController by lazy { WindowAfrController(this,main){afrEnabled()&&allowPlay&&playerFullscreen&&playing!=null&&!isDestroyed} }

    private fun currentAspectMode():ChannelAspectMode =
        ChannelAspectPreferences.get(cfg.getString(ChannelAspectPreferences.KEY,"").orEmpty(),playingAspectKey)
    private fun applyChannelAspect(){
        if(::video.isInitialized)video.setChannelAspect(currentAspectMode())
        // The SurfaceView is MATCH_PARENT inside Media3's aspect frame. Scale pixels
        // into that actual surface, never crop in the decoder; FIT/ZOOM remain frame policies.
        player?.setVideoScalingMode(androidx.media3.common.C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
    }
    private fun reapplyChannelAspectAfterLayout(){
        applyChannelAspect()
        val view=video
        view.post{if(!isDestroyed&&video===view)applyChannelAspect()}
    }
    private fun saveChannelAspect(mode:ChannelAspectMode):Boolean{
        val key=playingAspectKey?:return false
        val encoded=ChannelAspectPreferences.withMode(cfg.getString(ChannelAspectPreferences.KEY,"").orEmpty(),key,mode)
            ?:run{toast("Достигнут предел сохранённых пропорций каналов",NoticeTone.ERROR);return false}
        cfg.edit().putString(ChannelAspectPreferences.KEY,encoded).apply()
        applyChannelAspect()
        return true
    }
    private val playbackAudio = androidx.media3.common.AudioAttributes.Builder()
        .setUsage(androidx.media3.common.C.USAGE_MEDIA)
        .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build()
    private var playing: TvChannel? = null
    private var sources = emptyList<Pair<String, Int>>()
    private var activeSource = 0
    @Volatile private var archive = false
    @Volatile private var archiveBlocked = false
    private var playingArchiveProgramme:TvProgramme?=null
    private var archiveByTime=false
    private var archiveBookmarkKey: String? = null
    private var archiveStartMs = 0L
    private var archiveRequestBase = 0L
    private var archiveWindowAtReady: Long? = null
    private var archivePendingLocalSeek = 0L
    private var archivePlayAtReady = true
    private var archiveCanReopen = false
    private var archiveNextProgramme:TvProgramme?=null
    private var archiveManualPrevious:TvProgramme?=null
    private var archiveManualNext:TvProgramme?=null
    private var archiveGuideGeneration=0
    private var archiveGuideCheckedAt=0L
    private var archiveMediaSerial=0L
    private var archiveMediaId:String?=null
    private val archiveWindow = androidx.media3.common.Timeline.Window()
    private val archiveBookmarks by lazy { getSharedPreferences("eva_archive_bookmarks_v1",MODE_PRIVATE) }
    private fun archiveResumeEnabled()=cfg.getBoolean("archive_resume",true)
    private fun subtitlesEnabled()=cfg.getBoolean("subtitles_enabled",SubtitlePreference.DEFAULT_ENABLED)
    private fun applySubtitlePreference(target:ExoPlayer?=player){
        target ?: return
        val disableText=SubtitlePreference.disableTextTracks(subtitlesEnabled())
        val current=target.trackSelectionParameters
        if(current.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT)!=disableText){
            target.trackSelectionParameters=current.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,disableText).build()
        }
    }
    // A manually paused live source must not be reopened by the background
    // failure/rebuffer timers. Resolve catch-up only after an explicit resume.
    private data class LivePause(val channel:TvChannel,val epoch:Int,val mode:String,val sourceIndex:Int)
    private var livePause:LivePause?=null
    private var suppressLivePauseSignal=false
    private var playbackEpoch = 0
    private var pendingArchiveStartEpoch = -1
    private var gotFrame = false
    private var retried = false
    private val liveRecovery=LiveRecovery()
    private var liveRetryTask:Runnable?=null
    private var liveStatus:String?=null
    private var liveBadge:TextView?=null
    private var resumeFreshLive=false
    private fun setLiveStatus(message:String?){
        liveStatus=message
        liveBadge?.let{it.text=message.orEmpty();it.visibility=if(message==null)View.GONE else View.VISIBLE}
    }
    private fun stopLiveRecovery(clear:Boolean=true){
        liveRetryTask?.let(main::removeCallbacks);liveRetryTask=null
        main.removeCallbacks(liveWatch)
        if(clear)setLiveStatus(null)
    }
    private val liveWatch=object:Runnable {
        override fun run(){
            val p=player?:return
            if(!allowPlay||archive||playing==null||livePause!=null||liveRetryTask!=null||!p.playWhenReady)return
            if(liveCandidate(p)){
                if(p.playbackSuppressionReason!=Player.PLAYBACK_SUPPRESSION_REASON_NONE){
                    liveRecovery.begin(SystemClock.elapsedRealtime());main.postDelayed(this,2000L);return
                }
                val ready=p.playbackState==Player.STATE_READY
                val expectsVideo=p.currentTracks.containsType(androidx.media3.common.C.TRACK_TYPE_VIDEO)
                if(ready&&(!expectsVideo||gotFrame))setLiveStatus(null)
                if(liveRecovery.observe(SystemClock.elapsedRealtime(),p.currentPosition.coerceAtLeast(0L),ready,expectsVideo,gotFrame)){
                    failSource(playbackEpoch);return
                }
            }
            main.postDelayed(this,2000L)
        }
    }

    private var allowPlay = false
    private var coldLaunchProfile: String? = null
    private var startupListReady = false
    private var fullscreenOnLiveStart = false
    private var playingProfile: String? = null
    private var loadedMode = ""
    @Volatile private var loadEpoch = 0
    private var list = emptyList<TvChannel>()
    private var guideUrls = emptyList<String>()
    private var portal: LanPanel? = null
    private var portalDialog: AlertDialog? = null
    private var playerFullscreen = false
    private var remoteDialog: android.app.Dialog? = null
    private var fullscreenRoot: FrameLayout? = null
    private var videoClock: TextClock? = null
    private var numberBadge: TextView? = null
    private var numberDigits = ""
    private var numberPreview = false
    private var lastTouch = false
    private val lookupNumber = Runnable { previewChannelNumber() }
    private var pendingNumberSwitch: Runnable? = null
    private fun hiddenKey() = "hidden_" + digest(if(loadedMode=="imported")startupProfile(settingsValue()) else loadedMode)
    private val hiddenIds get() = cfg.getStringSet(hiddenKey(), emptySet()).orEmpty()
    private fun visibleChannels(): List<TvChannel> {
        val hidden = hiddenIds
        // A single snapshot per pass; hiddenKey includes a hash and, for old file imports,
        // migration settings. Never do that work once for every channel on the UI thread.
        return if (hidden.isEmpty()) list else list.filterNot { identity(it) in hidden }
    }
    private fun showFavorites() = cfg.getBoolean("show_favorites",true)
    private fun showRecent() = cfg.getBoolean("show_recent",true)
    private fun numberMode() = cfg.getInt("numbers",1)
    private fun compactNumbers() = cfg.getBoolean("compact_channel_numbers",true)
    private var remoteScopeKey = "all"
    private fun controlMode() = cfg.getInt("control_mode",0)
    private fun usesTouch() = controlMode()==1 || (controlMode()==0 && lastTouch)
    private var remoteChannelIds: List<String> = emptyList()
    private val handledRemoteKeys = HashSet<Int>()
    private fun remoteMode()=cfg.getInt("remote_scheme",if(cfg.getBoolean("remote_channels",true))0 else 2).coerceIn(0,2)
    private fun channelRemote() = remoteMode()!=2
    private enum class RemoteDock { START, TOP, END, BOTTOM }
    private var controllerVisible=false
    private var previousReady = false
    private var initialized = false
    private val rememberedLiveStreams by lazy { getSharedPreferences("eva_last_working_live_v1",MODE_PRIVATE) }
    private var liveFastAttempt=false
    private val liveStartProbes=java.util.concurrent.ThreadPoolExecutor(0,LiveStartProbe.MAX_ALTERNATES,
        15L,java.util.concurrent.TimeUnit.SECONDS,java.util.concurrent.SynchronousQueue<Runnable>())
    private val recents = mutableListOf<String>()
    private val favorites = linkedSetOf<String>()
    private fun paletteChoice(grid: Boolean) = cfg.getString(if(grid) "palette_grid" else "palette_shelves",if(grid) "yellow" else "ice")
        ?.takeIf{it in TvColors.choices} ?: if(grid) "yellow" else "ice"
    private val colors get() = TvColors.forChoice(paletteChoice(gridMode()))
    private val fill get() = colors.background
    private val tile get() = colors.surface
    private val subtle get() = colors.secondary
    private val highlight get() = tint(colors.surface,colors.accent,.24f)
    private fun tint(a:Int,b:Int,amount:Float):Int {
        fun channel(x:Int,y:Int)=(x+(y-x)*amount).toInt()
        return Color.rgb(channel(Color.red(a),Color.red(b)),channel(Color.green(a),Color.green(b)),channel(Color.blue(a),Color.blue(b)))
    }
    private val builtIn = "https://raw.githubusercontent.com/Briaks01/tv-channels-list/main/channels.m3u"
    private val forkPlaylist = "https://raw.githubusercontent.com/jeronimo701/tv-channels-list/main/channels.m3u"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Recover a previous interrupted local restore before reading any settings.
        runCatching{SettingsTransfer.recover(applicationContext)}.onFailure{android.util.Log.w("EvaTv","Restore recovery: "+it.javaClass.simpleName)}
        // Migrate the old transient TEST7 restore locks without modifying actual source preferences.
        if(GuideUiPolicy.legacyRestoreFlags.any(cfg::contains)){
            val migration=cfg.edit()
            GuideUiPolicy.legacyRestoreFlags.forEach{migration.remove(it)}
            migration.apply()
        }
        if(!cfg.getBoolean("guide_source_shape_v2",false)){
            val oldChoice=cfg.getInt("guide_choice",if(cfg.getString("epg","").isNullOrBlank())0 else 4)
            val migrated=GuideSourceOptions.migrateLegacyChoice(oldChoice,cfg.getBoolean("epg_square",false))
            // Keep epg_square for Auto only; explicit sources no longer depend on it.
            cfg.edit().putInt("guide_choice",migrated).putBoolean("guide_source_shape_v2",true).commit()
        }
        ensurePlaybackPanelStyle()
        window.statusBarColor = fill; window.navigationBarColor = fill
        syncOfflineTransferPolicy()
        recents.addAll(cfg.getString("recents", "").orEmpty().split("\n").filter { it.isNotBlank() })
        favorites.addAll(cfg.getStringSet("favorites", emptySet()).orEmpty())
        makeScreen()
        // Settings and categories must exist even before the first network response.
        redraw()
        applyImmersive()
        coldLaunchProfile=if(state==null)startupProfile(settingsValue())else null
        initialized = true
        refreshPlaylist(false,coldLaunch=true)
        main.post{offerIncomingTransfer(intent)}
    }

    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        offerIncomingTransfer(intent)
    }

    override fun onConfigurationChanged(next: Configuration) {
        super.onConfigurationChanged(next)
        if (!initialized) return
        coldLaunchProfile=null
        fullscreenOnLiveStart=false
        remoteDialog?.dismiss()
        val old = video
        old.player = null
        makeScreen()
        video.player = player
        redraw()
        if (playerFullscreen) setFullscreen(true)
    }

    override fun onStart() {
        super.onStart(); allowPlay=true
        GuideJobs.addProgressListener(applicationContext,guideUiListener)
        player?.setAudioAttributes(playbackAudio,true)
        if(previousReady) {
            if(archive)offerForegroundArchiveResume() else if(resumeFreshLive&&livePause==null&&activeSource in sources.indices){liveRecovery.reset();playSource(activeSource)} else player?.play()
        }
        resumeFreshLive=false
        if(archive)archiveTick.run()
        syncPlaybackScreenOn()
        maybeResumeStartup()
    }
    override fun onResume() {
        super.onResume()
        appUpdates.resume()
        afrController.refresh(gotFrame)
        if(portal?.isOpen()==false)stopLan()
    }
    override fun onPause() { afrController.release();cancelHiddenSeek();appUpdates.pause();clearChannelNumber(); super.onPause() }

    @Suppress("DEPRECATION")
    private fun applyImmersive() {
        if(Build.VERSION.SDK_INT>=28) {
            val lp=window.attributes
            if(lp.layoutInDisplayCutoutMode!=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                lp.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes=lp
            }
        }
        if(Build.VERSION.SDK_INT>=30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                it.hide(WindowInsets.Type.systemBars())
            }
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus)cancelHiddenSeek()
        if(hasFocus){applyImmersive();main.post{syncPhoneRemote()}}
    }

    private fun syncPlaybackScreenOn(){
        val p=player
        val awake=allowPlay&&playing!=null&&p!=null&&p.playWhenReady&&
            (p.playbackState==Player.STATE_READY||p.playbackState==Player.STATE_BUFFERING||liveRetryTask!=null)
        val flag=WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val existing=window.attributes.flags and flag!=0
        if(awake!=existing){if(awake)window.addFlags(flag) else window.clearFlags(flag)}
    }

    private fun syncClock() {
        val menu = customControlsVisible() || nowNextOverlay!=null || controllerVisible || remoteDialog?.isShowing==true
        videoClock?.visibility=if(playerFullscreen&&menu)View.VISIBLE else View.GONE
    }
    override fun onStop() {
        afrController.release()
        cancelHiddenSeek();hiddenHeldKeys.clear()
        lastExitBackAt=0L
        removePhoneRemote()
        dismissNowNext(false)
        GuideJobs.removeProgressListener(applicationContext,guideUiListener)
        saveArchivePosition()
        if(customControlsVisible())hideCustomControls()
        allowPlay = false
        syncPlaybackScreenOn()
        clearNotice()
        coldLaunchProfile=null
        fullscreenOnLiveStart=false
        main.removeCallbacks(archiveTick)
        previousReady = player?.playWhenReady == true||liveRetryTask!=null
        resumeFreshLive=!archive&&livePause==null&&playing!=null&&(liveRetryTask!=null||player?.let(::liveCandidate)==true)
        if(!archive&&livePause==null)playbackEpoch++
        stopLiveRecovery()
        player?.let { it.pause(); it.setAudioAttributes(playbackAudio,false) }
        super.onStop()
    }
    override fun onDestroy() {
        afrController.release()
        cancelHiddenSeek();hiddenHeldKeys.clear()
        appUpdates.close()
        liveStartProbes.shutdownNow()
        removePhoneRemote()
        remoteDialog?.dismiss(); stopLan(); main.removeCallbacksAndMessages(null); worker.shutdownNow(); transferWorker.shutdownNow(); playlistWorker.shutdownNow(); playlistNetwork.shutdownNow(); guideProbeWorker.shutdownNow(); guideLookup.shutdownNow(); quickGuideWorker.shutdownNow(); programmeSearchWorker.shutdownNow()
        video.player = null; player?.release(); player = null;videoDecoderInfo=null
        super.onDestroy()
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
    private fun glass(radius:Int,alpha:Int=226,focused:Boolean=false,pressed:Boolean=false) =
        tvGlass(resources.displayMetrics.density,colors,radius,alpha,focused,pressed)
    private fun frame(color:Int, radius:Int=14, stroke:Int?=null) = GradientDrawable().apply {
        setColor(color); cornerRadius = px(radius).toFloat(); if (stroke != null) setStroke(px(2), stroke)
    }
    private fun button(label:String,shelfFocus:Boolean=false,radius:Int=13,action:()->Unit):Button=Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 14f
        minimumHeight = px(48); minHeight = px(48); isFocusable = true
        setPadding(px(12),0,px(12),0)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),glass(radius,244,pressed=true))
            addState(intArrayOf(android.R.attr.state_focused),glass(radius,246,focused=!shelfFocus,pressed=shelfFocus))
            addState(intArrayOf(),glass(radius))
        }
        setOnClickListener { action() }
    }
    private fun text(label:String,size:Float=16f,secondary:Boolean=false) = TextView(this).apply {
        text = label; textSize = size; setTextColor(if(secondary) subtle else Color.WHITE)
    }
    private fun hrow() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun vbox() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun addAction(row:LinearLayout,label:String,action:()->Unit) {
        row.addView(button(label,action=action),LinearLayout.LayoutParams(-2,-2).apply{ marginEnd=px(7) })
    }

    private fun makeScreen() {
        cancelHiddenSeek()
        archiveFullscreenActions=null
        playbackPanel=null
        main.removeCallbacks(hidePlaybackPanel)
        main.removeCallbacks(playbackUiTick)
        controllerVisible=false
        window.statusBarColor=fill; window.navigationBarColor=fill
        screen = vbox().apply { setBackgroundColor(fill); setPadding(px(12),px(9),px(12),0) }
        dismissNowNext(false)
        fullscreenRoot=null;videoClock=null
        clearNotice()
        clearChannelNumber()
        shelfSettingsButton=null
        beforeHeader=null
        headerArrow=0
        catalogueHeader=null
        catalogueSearch=null
        watchLaterBanner=null
        watchLaterHeadline=null
        watchLaterMeta=null
        watchLaterCount=null
        val discovery=if(gridMode())null else object:LinearLayout(this){
            override fun addFocusables(views:ArrayList<View>,direction:Int,mode:Int){
                // Enter a pinned overlay explicitly, never by a geometric jump from a lower row.
                if(hasFocus())super.addFocusables(views,direction,mode)
            }
        }.apply{
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            setPadding(px(5),px(4),px(5),px(4))
            background=glass(14,178)
            elevation=px(7).toFloat()
        }
        if(discovery!=null){
            catalogueHeader=discovery
            val sideSearch=button("Поиск"){showProgrammeSearch()}.apply{
                id=View.generateViewId()
                contentDescription="Поиск по телепрограмме"
                if(Build.VERSION.SDK_INT>=26)defaultFocusHighlightEnabled=false
            }
            catalogueSearch=sideSearch
            discovery.addView(sideSearch,LinearLayout.LayoutParams(px(82),-1))
            attachWatchLaterBanner(discovery)
        }
        note=text("",13f,true).apply{
            maxLines=2
            addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                    visibility=if(s.isNullOrBlank())View.GONE else View.VISIBLE
                }
                override fun afterTextChanged(s:android.text.Editable?)=Unit
            })
            visibility=View.GONE
        }
        screen.addView(note)
        val large=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
        val area=LinearLayout(this).apply{orientation=if(large) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL}
        screen.addView(area,LinearLayout.LayoutParams(-1,0,1f))
        val viewing=vbox().also{
            viewingBox=it
            it.isFocusable=false
            it.descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
            if(playing==null)it.visibility=View.GONE
        }
        video=TelevaAspectPlayerView(this).apply{
            setChannelAspect(currentAspectMode())
            setBackgroundColor(Color.BLACK)
            setKeepContentOnPlayerReset(!archive)
            useController=false;controllerAutoShow=false
            isFocusable=false;isFocusableInTouchMode=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            resizeMode=if(cfg.getBoolean("zoom_video",false))AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                controllerVisible=visibility==View.VISIBLE
                syncFullscreenArchiveActions()
                syncClock()
            })
            setOnClickListener {
                if(playing!=null) {
                    if(playerFullscreen&&playbackPanel!=null) {
                        if(customControlsVisible())hideCustomControls()else showCustomControls()
                    } else setFullscreen(!playerFullscreen)
                }
            }
            // setOnClickListener may make a view focusable automatically; tap-to-expand remains,
            // but the inline picture and Media3 children never enter the D-pad focus graph.
            isFocusable=false
        }
        liveBadge=TextView(this).apply{
            textSize=13f;setTextColor(Color.WHITE);setPadding(px(9),px(5),px(9),px(5))
            background=frame(0x88000000.toInt(),9)
            isFocusable=false;isClickable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }.also{badge->video.addView(badge,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply{
            topMargin=px(16);marginStart=px(16)
        })}
        setLiveStatus(liveStatus)
        viewing.addView(video,LinearLayout.LayoutParams(-1,if(large) px(250) else px(188)))
        now=text(playing?.name ?: "Выберите канал",17f).apply{ maxLines=2; setPadding(0,px(8),0,px(8)) }
        viewing.addView(now)
        viewing.addView(text("OK на канале: весь экран · Назад: закрыть",12f,true).apply{
            setPadding(0,0,0,px(8));isFocusable=false
        })
        continuePreviewButton=button("Продолжить просмотр"){continueRetainedPreview()}.apply{
            // Do not enter the normal catalogue focus graph; a second LEFT explicitly enables it.
            isFocusable=false
            setOnFocusChangeListener{v,focused->
                if(!focused){v.isFocusable=false;viewing.descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS}
            }
        }.also{viewing.addView(it,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=px(8)})}
        archiveActionRow=null
        archiveControls=emptyList()
        archiveTime=null
        syncArchiveControls()
        area.addView(viewing,if(large) LinearLayout.LayoutParams(0,-2,0.82f).apply{marginEnd=px(12)} else LinearLayout.LayoutParams(-1,-2))
        val sc=ScrollView(this).apply{isFillViewport=false;isFocusable=false;isVerticalScrollBarEnabled=false}
        catalogueScroll=sc
        shelves=vbox().apply{setPadding(0,catalogueHeaderHeight,0,0)}
        allChannelsShelf=null
        sc.addView(shelves)
        sc.setOnScrollChangeListener { _, _, y, _, oldY ->
            if(y!=oldY){
                main.removeCallbacks(shelfViewportRefresh)
                main.postDelayed(shelfViewportRefresh,120L)
            }
        }
        val catalogParams=if(large)LinearLayout.LayoutParams(0,-1,1.18f) else LinearLayout.LayoutParams(-1,0,1f)
        grid=if(gridMode())ChannelGrid(this,{ ch ->
            remoteScopeKey=grid?.currentCategoryKey()?:"all"
            remoteChannelIds=grid?.currentItems()?.map(::identity).orEmpty();activateCatalogChannel(ch,resumeArchivePreview=true)
        },::showChannelActions,::cachedProgramme,colors=colors,fallbackLogo=::resolveGuideLogo,
            openSettings=::settings,openSearch={showProgrammeSearch()},openWatchLater={showWatchLaterQueue()},
            focusRetainedPlayback=::focusRetainedPreview,
            numberFor={ c, scope -> channelNumber(c,scope,grid?.currentCategoryKey()?:"all") },
            initialDensity=cardDensity()) else null
        val catalogue=FrameLayout(this)
        catalogue.addView(grid?:sc,FrameLayout.LayoutParams(-1,-1))
        if(grid==null)ShelfFocus(catalogue,sc,colors.accent)
        discovery?.let{catalogue.addView(it,FrameLayout.LayoutParams(-1,catalogueHeaderHeight,Gravity.TOP))}
        area.addView(catalogue,catalogParams)
        setContentView(screen)
        applyImmersive()
        syncPhoneRemote(true)
    }

    private fun focusShelfSettings(){
        val footer=shelfSettingsButton?.takeIf{it.isShown}?:return
        footer.requestFocusFromTouch()
        footer.requestRectangleOnScreen(android.graphics.Rect(0,0,footer.width,footer.height))
    }

    private fun setFullscreen(on:Boolean) {
        if(on==playerFullscreen&&on&&video.parent is FrameLayout&&
            (playbackPanel!=null)==(channelRemote()||archive))return
        cancelHiddenSeek()
        if(on&&playerFullscreen&&playbackPanel!=null)hideCustomControls()
        playerFullscreen=on
        if(!on)afrController.release()
        lastExitBackAt=0L
        if(on){
            (video.parent as? ViewGroup)?.removeView(video)
            video.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            video.isFocusable=true
            video.isFocusableInTouchMode=true
            video.useController=!(channelRemote()||archive)
            val full=FrameLayout(this).apply{clipChildren=false;setBackgroundColor(Color.BLACK);addView(video,FrameLayout.LayoutParams(-1,-1))}
            fullscreenRoot=full
            videoClock=TextClock(this).apply {
                format12Hour="H:mm";format24Hour="HH:mm"; textSize=25f
                setTextColor(Color.WHITE);setTypeface(null,Typeface.BOLD)
                setShadowLayer(px(4).toFloat(),0f,px(1).toFloat(),Color.BLACK)
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility=View.GONE
            }.also { clock ->
                full.addView(clock,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply{
                    topMargin=px(12);marginEnd=px(18)
                })
            }
            val overlay=hrow().apply {
                setPadding(px(8),px(4),px(2),px(4))
                val start=button("С начала"){seekArchive(0)}
                start.tag="archive_start"
                addView(start,LinearLayout.LayoutParams(-2,-2).apply{marginEnd=px(7)})
                addAction(this,"К эфиру"){playing?.let{open(it)}}
                visibility=View.GONE
            }
            if(channelRemote()||archive) {
                archiveFullscreenActions=null
                video.hideController()
                video.useController=false
                video.isFocusableInTouchMode=true
                val panel=TvPlaybackPanel(this,::playbackAction,::seekWithTimeline,colors.accent,::showRecentPlaybackChannels,::showNowNext,
                    style=playbackPanelStyle(),panelOpacity=playbackPanelOpacity(),tuning=playbackPanelTuning())
                panel.visibility=View.GONE
                playbackPanel=panel
                full.addView(panel,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
                setContentView(full)
                reapplyChannelAspectAfterLayout()
                applyImmersive()
                syncPhoneRemote(true)
                if(!usesTouch())video.requestFocus()
                return
            }
            playbackPanel=null
            archiveFullscreenActions=overlay
            full.addView(overlay,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply{
                topMargin=px(12);marginEnd=px(12)
            })
            setContentView(full)
            reapplyChannelAspectAfterLayout()
            applyImmersive()
            syncPhoneRemote(true)
            syncFullscreenArchiveActions()
            if(channelRemote()&&!archive)video.hideController() else video.showController()
            afrController.refresh(gotFrame)
        } else {
            val category=grid?.currentCategoryKey()
            val previous=playing
            saveArchivePosition()
            remoteDialog?.dismiss()
            handledRemoteKeys.clear()
            if(fullscreenByDefault())stopInlinePlayback(restoreFocus=false)
            video.player=null
            makeScreen();video.player=player
            reapplyChannelAspectAfterLayout()
            if(category!=null)grid?.restoreCategory(category)
            redraw()
            if(!usesTouch()&&previous!=null)screen.post{restoreCatalogFocus(previous,remoteScopeKey)}
        }
    }

    private fun activateCatalogChannel(c:TvChannel,repeatToFullscreen:Boolean=true,resumeArchivePreview:Boolean=false){
        lastExitBackAt=0L
        if(resumeArchivePreview&&isInlineArchiveOf(c)){
            offerInlineArchiveChoice(c)
            return
        }
        val sameLive=playing?.let{!archive&&identity(it)==identity(c)}==true
        if(!sameLive)open(c)
        if(!playerFullscreen&&playing?.let{!archive&&identity(it)==identity(c)}==true&&
            (fullscreenByDefault()||sameLive&&repeatToFullscreen))setFullscreen(true)
    }

    private fun isInlineArchiveOf(c:TvChannel)=!playerFullscreen&&archive&&player!=null&&
        playing?.let{identity(it)==identity(c)}==true

    private fun offerInlineArchiveChoice(c:TvChannel){
        val resume=button("Продолжить запись"){
            remoteDialog?.dismiss()
            if(isInlineArchiveOf(c))setFullscreen(true)
        }
        val live=button("Прямой эфир"){
            remoteDialog?.dismiss()
            if(isInlineArchiveOf(c)){
                open(c)
                if(!playerFullscreen&&!archive&&playing?.let{identity(it)==identity(c)}==true)setFullscreen(true)
            }
        }
        resume.id=View.generateViewId()
        live.id=View.generateViewId()
        resume.nextFocusDownId=live.id
        live.nextFocusUpId=resume.id
        val choices=vbox().apply{
            addView(resume,LinearLayout.LayoutParams(-1,-2))
            addView(live,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(7)})
        }
        val dialog=remoteModal(playingArchiveProgramme?.title?.takeIf{it.isNotBlank()}?:c.name,choices)
        if(!usesTouch()||dispatchingScreenRemote&&controlMode()!=1)resume.post{
            if(dialog.isShowing&&remoteDialog===dialog){resume.requestFocusFromTouch();resume.requestFocus()}
        }
    }

    private fun restoreCatalogFocus(channel:TvChannel,scope:String){
        grid?.let{it.focusChannel(channel);return}
        val good=shelfFocusTargets.entries.filter{(view,target)->view.isShown&&view.isAttachedToWindow&&identity(target.second)==identity(channel)}
        val target=(good.firstOrNull{it.value.first==scope}?:good.firstOrNull{it.value.first=="all"}?:good.firstOrNull())?.key
        target?.requestFocus()
    }

    private fun stopInlinePlayback(restoreFocus:Boolean=true){
        afrController.release()
        cancelHiddenSeek()
        val c=playing?:return
        saveArchivePosition()
        clearChannelNumber()
        coldLaunchProfile=null;fullscreenOnLiveStart=false
        playbackEpoch++;pendingArchiveStartEpoch=-1
        stopLiveRecovery();liveRecovery.reset()
        livePause=null
        playing=null;playingProfile=null;playingAspectKey=null;archive=false;playingArchiveProgramme=null;archiveBookmarkKey=null
        channelGain.selectSource(0);outputAudioConfig=null
        archiveStartMs=0;sources=emptyList();activeSource=0;gotFrame=false
        player?.let{it.stop();it.setAudioAttributes(playbackAudio,false)}
        syncPlaybackScreenOn()
        video.hideController()
        viewingBox?.visibility=View.GONE
        note.text=""
        syncArchiveControls()
        grid?.markPlaying(null)
        if(restoreFocus&&!usesTouch()&&currentFocus==null)screen.post{restoreCatalogFocus(c,remoteScopeKey)}
    }

    private fun customControlsVisible()=playbackPanel?.visibility==View.VISIBLE
    private fun renewControlsDeadline() {
        main.removeCallbacks(hidePlaybackPanel)
        if(customControlsVisible())main.postDelayed(hidePlaybackPanel,4000L)
    }
    private fun showCustomControls(){
        cancelHiddenSeek()
        dismissNowNext(false)
        val panel=playbackPanel?:return
        updatePlaybackPanel()
        panel.setDirections(when(remoteMode()){
            0 -> if(archive)"↑ Шкала  ·  ↓ Кнопки  ·  ←→ Перемотка" else "Без панели: ← Каналы  ·  Описание →"
            1 -> if(archive)"↑ Шкала  ·  ↓ Кнопки  ·  ←→ Перемотка" else "Без панели: ↑ Описание  ·  ↓ Каналы"
            else -> ""
        })
        panel.reveal()
        panel.post{if(customControlsVisible()&&!usesTouch())panel.focusPrimary()}
        syncClock()
        main.removeCallbacks(playbackUiTick)
        playbackUiTick.run()
        renewControlsDeadline()
    }
    private fun hideCustomControls(){
        val panel=playbackPanel?:return
        val focused=currentFocus
        val restore=focused!=null&&isChildOf(focused,panel)
        panel.cancelTimelinePreview()
        panel.visibility=View.GONE
        syncClock()
        main.removeCallbacks(hidePlaybackPanel)
        main.removeCallbacks(playbackUiTick)
        if(restore&&playerFullscreen&&remoteDialog?.isShowing!=true)video.requestFocus()
    }
    private fun updatePlaybackPanel(){
        val p=player
        val detail=buildList {
            sources.getOrNull(activeSource)?.let { add("Поток ${it.second+1}/${playing?.urls?.size ?: sources.size}") }
            p?.videoSize?.height?.takeIf{it>0}?.let{add("${it}p")}
            if(p!=null && p.playbackState!=Player.STATE_IDLE) add("буфер ${p.totalBufferedDuration.coerceAtLeast(0L)/1000L} с")
        }.joinToString(" · ")
        playbackPanel?.update(p?.playWhenReady==true,archive,canSeekArchive(),
            if(archive)archivePosition()else 0L,if(archive)archiveDisplayLength()else 0L,video.resizeMode==AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            streamInfo=detail,channelTitle=(if(archive)playingArchiveProgramme?.title else null)?:playing?.name.orEmpty(),touchControls=usesTouch())
    }
    private fun seekWithTimeline(ms:Long){
        if(!jumpArchive(ms,manualBoundary=true))return
        renewControlsDeadline()
    }
    private fun playbackAction(action:TvPlaybackPanel.Action) {
        when(action){
            TvPlaybackPanel.Action.PLAY_PAUSE -> player?.let{
                if(it.playWhenReady){
                    if(archive||!captureLivePause(it)){it.pause();it.setAudioAttributes(playbackAudio,false)}
                }
                else if(!archive&&livePause!=null)resumeLivePause()
                else if(!archive&&liveStatus?.startsWith("Источники недоступны")==true){liveRecovery.reset();playSource(activeSource)}
                else if(archive&&it.playbackState==Player.STATE_ENDED)jumpArchive(0L,true)
                else {it.setAudioAttributes(playbackAudio,true);it.play()}
            }
            TvPlaybackPanel.Action.PREVIOUS -> if(archive)seekArchive(-10_000L) else changeLiveChannel(-1)
            TvPlaybackPanel.Action.NEXT -> if(archive)seekArchive(30_000L) else changeLiveChannel(1)
            TvPlaybackPanel.Action.BACK_10 -> seekArchive(-10_000L)
            TvPlaybackPanel.Action.FORWARD_30 -> seekArchive(30_000L)
            TvPlaybackPanel.Action.FROM_START -> seekArchive(0L)
            TvPlaybackPanel.Action.TOGGLE_FIT -> {
                val zoom=video.resizeMode!=AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                cfg.edit().putBoolean("zoom_video",zoom).apply()
                video.resizeMode=if(zoom)AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            TvPlaybackPanel.Action.SETTINGS -> { hideCustomControls(); showPlayerOptions() }
            TvPlaybackPanel.Action.GUIDE -> { hideCustomControls();showGuide() }
            TvPlaybackPanel.Action.DESCRIPTION -> { hideCustomControls();showRemoteProgramme(RemoteDock.END,descriptionOnly=true) }
            TvPlaybackPanel.Action.CHANNELS -> { hideCustomControls();showRemoteChannels(dock=RemoteDock.START) }
            TvPlaybackPanel.Action.GO_LIVE -> { hideCustomControls(); playing?.let{open(it)} }
        }
        updatePlaybackPanel()
        renewControlsDeadline()
    }
    private fun liveCandidate(p:Player)=LivePauseRules.isLive(p.isCurrentMediaItemLive,
        p.isCurrentMediaItemDynamic,p.isCurrentMediaItemSeekable,p.duration,
        playing?.let{c->c.urls.any{url->
            val m=c.streamMetadata[url]
            LivePauseRules.declaredLive(m?.catchupMode?:c.catchupMode,m?.catchupSource?:c.catchupSource,
                m?.catchupDays?:c.catchupDays)
        }}==true)

    // User-paused live playback does not keep fetching a manifest/buffer, and
    // it never resolves an EPG programme or promotes another stream to archive.
    private fun captureLivePause(p:Player):Boolean {
        val c=playing?:return false
        if(archive||!allowPlay||livePause!=null||(liveRetryTask==null&&!liveCandidate(p)))return false
        val hold=LivePause(c,++playbackEpoch,loadedMode,sources.getOrNull(activeSource)?.second?:0)
        livePause=hold
        stopLiveRecovery();liveRecovery.reset()
        suppressLivePauseSignal=true
        try{p.pause();p.stop();p.setAudioAttributes(playbackAudio,false)}
        finally{suppressLivePauseSignal=false}
        toast("Пауза прямого эфира",NoticeTone.NORMAL)
        return true
    }

    private fun resumeLivePause(){
        val hold=livePause?:return
        if(isDestroyed||archive||!allowPlay||player==null||playing!==hold.channel||
            playbackEpoch!=hold.epoch||loadedMode!=hold.mode)return
        val index=LivePauseRules.resumeIndex(sources.map{it.second},hold.sourceIndex,activeSource)?:return
        livePause=null
        retried=false;liveRecovery.reset()
        toast("Возвращаюсь в прямой эфир",NoticeTone.NORMAL)
        playSource(index)
    }

    private fun remainingLabel(stop:Long,now:Long):String{
        val seconds=((stop-now).coerceAtLeast(0L)+999)/1000
        return if(seconds<60)"ещё < 1 мин" else "ещё "+((seconds+59)/60)+" мин"
    }

    private fun showNowNext(){
        val c=playing?:return
        val root=fullscreenRoot?:return
        val controls=playbackPanel?:return
        dismissNowNext(false)
        val inner=(controls.width-controls.paddingLeft-controls.paddingRight).takeIf{it>0}?:root.width
        val oldHeight=controls.height
        val bottomInset=controls.paddingBottom
        hideCustomControls()
        val fmt=SimpleDateFormat("HH:mm",Locale.getDefault())
        fun line(label:String)=text(label+" · Загрузка…",15f).apply{
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(px(6),px(5),px(6),px(6))
        }
        val nowRow=line("Сейчас")
        val nextRow=line("Далее")
        val progress=android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{
            max=1000;progressTintList=android.content.res.ColorStateList.valueOf(colors.accent)
            visibility=View.GONE;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val content=vbox().apply{
            background=glass(18,220)
            minimumHeight=(oldHeight-bottomInset).coerceAtLeast(0)
            setPadding(px(10),px(5),px(10),px(6))
            addView(text(c.name+" · Сейчас / Далее",16f).apply{
                maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                setTypeface(typeface,Typeface.BOLD)
                setPadding(px(6),px(4),px(6),px(2))
                accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            addView(nowRow)
            addView(progress,LinearLayout.LayoutParams(-1,px(5)).apply{marginStart=px(6);marginEnd=px(6)})
            addView(nextRow)
        }
        val width=if(inner>0)(inner*.9f).toInt() else -1
        root.addView(content,FrameLayout.LayoutParams(width,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply{
            bottomMargin=bottomInset
        })
        nowNextOverlay=content
        content.alpha=.80f
        content.animate().alpha(1f).setDuration(185L).start()
        syncClock()
        main.postDelayed(hideNowNextOverlay,10_000L)
        val mode=loadedMode
        var inFlight=false
        var requestedAgain=false
        fun update(){
            if(isDestroyed||nowNextOverlay!==content||playing!=c||mode!=loadedMode||guideLookup.isShutdown)return
            if(inFlight){requestedAgain=true;return}
            inFlight=true
            try{guideLookup.execute{
                val cached=GuideJobs.readFor(applicationContext,mode,c)
                val previewEnabled=guideProgrammePreviewEnabled()
                val revision=if(previewEnabled)GuideJobs.programmePreviewRevision(mode)else 0L
                val staged=if(previewEnabled)GuideJobs.previewProgrammes(mode,c)else emptyList()
                val quick=if(cached.isEmpty()&&staged.isEmpty()&&allowQuickGuide(mode))StandardGuide.fetch(c)else emptyList()
                main.post{
                    inFlight=false
                    if(isDestroyed||nowNextOverlay!==content||playing!=c||mode!=loadedMode||!content.isAttachedToWindow||refreshNowNext==null)return@post
                    if(previewEnabled!=guideProgrammePreviewEnabled()||(previewEnabled&&revision!=GuideJobs.programmePreviewRevision(mode))){update();return@post}
                    val now=System.currentTimeMillis()
                    fun current(items:List<TvProgramme>)=items.firstOrNull{now>=it.startMs&&now<it.stopMs}
                    fun next(items:List<TvProgramme>)=items.filter{it.startMs>now}.minByOrNull{it.startMs}
                    val current=current(cached)?:current(staged)?:current(quick)
                    val next=next(cached)?:next(staged)?:next(quick)
                    nowRow.text=current?.let{"Сейчас · "+it.title+"\nДо "+fmt.format(Date(it.stopMs))+" · "+remainingLabel(it.stopMs,now)}
                        ?:"Сейчас · Нет программы"
                    if(current==null)progress.visibility=View.GONE else{
                        progress.progress=(((now-current.startMs)*1000L)/(current.stopMs-current.startMs)).toInt().coerceIn(0,1000)
                        progress.visibility=View.VISIBLE
                    }
                    nextRow.text=next?.let{"Далее · "+fmt.format(Date(it.startMs))+"  "+it.title}?:"Далее · Нет программы"
                    if(requestedAgain){requestedAgain=false;update()}
                }
            }}catch(_:java.util.concurrent.RejectedExecutionException){inFlight=false}
        }
        refreshNowNext=::update
        update()

    }

    private fun showRecentPlaybackChannels(){
        if(!playerFullscreen)return
        hideCustomControls()
        val byId=visibleChannels().associateBy(::identity)
        val channels=recents.mapNotNull(byId::get)
        if(channels.isEmpty()){
            remoteModal("Недавние каналы",text("Здесь появятся просмотренные каналы.",15f),dock=RemoteDock.BOTTOM,wideQuickPanel=true)
        }else showRemoteChannels(channels,"Недавние каналы",RemoteDock.BOTTOM,"recent",quickRecent=true)
    }

    private fun showChannelGainPicker(){
        val key=playingAspectKey?:return
        val chosen=gainDb()
        val body=vbox().apply{setPadding(px(8),px(4),px(8),px(8))}
        body.addView(text("Громкость сохраняется для этого канала и всех его потоков. 0 дБ — без изменения. Усиление +15/+20 дБ может заметно изменить динамику и вызвать искажения. Только декодированный PCM; прямой цифровой выход не меняется.",14f))
        val choices=ArrayList<Button>()
        ChannelGainPreferences.options.chunked(4).forEach{ group ->
            val row=hrow()
            group.forEachIndexed{i,db->
                val label=ChannelGainPreferences.label(db)
                val b=button(if(db==chosen)"✓ $label" else label){
                    if(saveChannelGain(key,db)){remoteDialog?.dismiss();showPlayerOptions()}
                }.apply{id=View.generateViewId();minWidth=0;minimumWidth=0;setPadding(px(4),px(4),px(4),px(4));isSelected=db==chosen}
                if(i>0){b.nextFocusLeftId=choices.last().id;choices.last().nextFocusRightId=b.id}
                row.addView(b,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=px(4)});choices.add(b)
            }
            body.addView(row,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(6)})
        }
        choices.forEachIndexed{i,b->if(i>=4)b.nextFocusUpId=choices[i-4].id;if(i+4<choices.size)b.nextFocusDownId=choices[i+4].id else if(i<12&&choices.size>12)b.nextFocusDownId=choices.last().id}
        val available=fullscreenRoot?.height?.takeIf{it>0}?:resources.displayMetrics.heightPixels
        val limit=(available-px(66)).coerceAtLeast(px(104))
        val scroll=object:ScrollView(this){override fun onMeasure(w:Int,h:Int){val max=View.MeasureSpec.getSize(h);super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(if(View.MeasureSpec.getMode(h)==View.MeasureSpec.UNSPECIFIED)limit else minOf(max,limit),View.MeasureSpec.AT_MOST))}}.apply{isFocusable=false;addView(body)}
        val dlg=remoteModal("Громкость канала",scroll,dock=RemoteDock.BOTTOM,onBack=::showPlayerOptions)
        val selected=choices[ChannelGainPreferences.options.indexOf(chosen).coerceAtLeast(0)]
        selected.post{if(dlg.isShowing&&!usesTouch()){selected.requestFocusFromTouch();selected.requestFocus()}}
    }

    private fun showPlayerOptions(){
        if(playing==null)return
        val content=vbox().apply{setPadding(px(10),px(2),px(10),px(10))}
        val sizeHeader=text("Размер изображения",13f,true).apply{
            setPadding(px(3),0,px(3),px(6))
        }
        content.addView(sizeHeader)
        val modes=hrow()
        content.addView(modes,LinearLayout.LayoutParams(-1,-2))
        var syncModes:()->Unit={}
        var streamPicker:Button?=null
        var gainPicker:Button?=null
        fun setScale(zoom:Boolean) {
            cfg.edit().putBoolean("zoom_video",zoom).apply()
            video.resizeMode=if(zoom)AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            syncModes()
        }
        val fit=button("Вписать"){setScale(false)}
        val fill=button("Заполнить экран"){setScale(true)}
        listOf(fit,fill).forEachIndexed{i,action->
            action.id=View.generateViewId()
            action.minWidth=0
            action.minimumWidth=0
            action.setPadding(px(8),px(4),px(8),px(4))
            modes.addView(action,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=px(8)})
        }
        fit.nextFocusRightId=fill.id
        fill.nextFocusLeftId=fit.id
        syncModes={
            val zoom=video.resizeMode==AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            fit.isSelected=!zoom;fill.isSelected=zoom
            fit.text=if(zoom)"Вписать" else "✓  Вписать"
            fill.text=if(zoom)"✓  Заполнить экран" else "Заполнить экран"
            
        }
        syncModes()
        content.addView(text("Пропорции канала",13f,true).apply{setPadding(px(3),px(9),px(3),px(6))})
        val aspectRow=hrow()
        content.addView(aspectRow,LinearLayout.LayoutParams(-1,-2))
        var syncAspect:()->Unit={}
        val aspectButtons=ChannelAspectMode.entries.mapIndexed{i,mode->
            button(mode.label){if(saveChannelAspect(mode))syncAspect()}.apply{
                id=View.generateViewId()
                minWidth=0;minimumWidth=0
                setPadding(px(8),px(4),px(8),px(4))
                nextFocusUpId=if(i==0)fit.id else fill.id
                aspectRow.addView(this,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=px(8)})
            }
        }
        aspectButtons.forEachIndexed{i,b->
            if(i>0)b.nextFocusLeftId=aspectButtons[i-1].id
            if(i+1<aspectButtons.size)b.nextFocusRightId=aspectButtons[i+1].id
        }
        fit.nextFocusDownId=aspectButtons.first().id
        fill.nextFocusDownId=aspectButtons.last().id
        syncAspect={
            val chosen=currentAspectMode()
            for((i,b) in aspectButtons.withIndex()){
                val mode=ChannelAspectMode.entries[i]
                b.isSelected=chosen==mode
                b.text=if(b.isSelected)"✓  "+mode.label else mode.label
            }
            gainPicker?.nextFocusUpId=aspectButtons[chosen.ordinal].id
        }
        syncAspect()
        gainPicker=button("Громкость канала: "+ChannelGainPreferences.label(gainDb())){showChannelGainPicker()}.apply{
            id=View.generateViewId();minWidth=0;minimumWidth=0
            aspectButtons.forEach{it.nextFocusDownId=id}
            content.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(8)})
        }
        syncAspect()
        val currentStream=text("",14f).apply{setLineSpacing(px(3).toFloat(),1f)}
        val info=vbox().apply{
            background=glass(14,150)
            setPadding(px(12),px(8),px(12),px(9))
            addView(text("Информация о потоке",14f).apply{
                setTypeface(typeface,Typeface.BOLD)
                setPadding(0,0,0,px(4))
            })
            addView(currentStream,LinearLayout.LayoutParams(-1,-2))
        }
        content.addView(info,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(9)})
        if(sources.isNotEmpty()){
            val select=button("Выбрать поток"){showRemoteStreams(RemoteDock.BOTTOM,onBack=::showPlayerOptions)}
            select.id=View.generateViewId()
            gainPicker?.nextFocusDownId=select.id
            gainPicker?.let{select.nextFocusUpId=it.id}
            streamPicker=select
            syncModes();syncAspect()
            content.addView(select,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(8)})
        }
        // Keep this dock usable in short landscape windows or with enlarged system fonts.
        val available=fullscreenRoot?.height?.takeIf{it>0}?:resources.displayMetrics.heightPixels
        val maxBody=(available-px(66)).coerceAtLeast(px(104))
        val scroll=object:ScrollView(this){
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                val height=View.MeasureSpec.getSize(heightMeasureSpec)
                val limit=if(View.MeasureSpec.getMode(heightMeasureSpec)==View.MeasureSpec.UNSPECIFIED)maxBody else minOf(height,maxBody)
                super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(limit,View.MeasureSpec.AT_MOST))
            }
        }.apply{
            isFocusable=false
            isVerticalScrollBarEnabled=false
            addView(content)
        }
        val dlg=remoteModal("Настройки просмотра",scroll,dock=RemoteDock.BOTTOM,onHeading={heading->
                heading.gravity=Gravity.CENTER
                heading.setPadding(px(8),0,px(8),0)
            })
        val selected=if(fill.isSelected)fill else fit
        selected.post{if(dlg.isShowing&&!usesTouch()){selected.requestFocusFromTouch();selected.requestFocus()}}
        val tick=object:Runnable{
            override fun run(){
                if(isDestroyed||remoteDialog!==dlg||!dlg.isShowing)return
                val p=player
                val channel=playing
                val source=sources.getOrNull(activeSource)
                val videoSize=p?.videoSize
                val picture=p?.videoFormat
                val audio=p?.audioFormat
                val audioGroups=p?.currentTracks?.groups.orEmpty().filter{it.type==androidx.media3.common.C.TRACK_TYPE_AUDIO}
                val declaredAudio=audioGroups.firstOrNull{it.length>0}?.getTrackFormat(0)?.sampleMimeType
                val audioSupported=audioGroups.any{group->(0 until group.length).any{group.isTrackSupported(it)}}
                val bitrate=picture?.averageBitrate?.takeIf{it>0}?:picture?.peakBitrate
                val details=PlaybackStreamInfo.lines(
                    source=channel?.let{c->source?.let{
                        val label=IptvData.streamLabel(c,it.second)
                        "${activeSource+1}/${sources.size} · $label"
                    }},
                    width=videoSize?.width?:0,height=videoSize?.height?:0,pixelRatio=videoSize?.pixelWidthHeightRatio?:1f,
                    videoMime=picture?.sampleMimeType,frameRate=picture?.frameRate?:0f,bitrate=bitrate?:0,
                    audioMime=audio?.sampleMimeType,audioChannels=audio?.channelCount?:0,sampleRate=audio?.sampleRate?:0,
                    tracksReady=p?.playbackState==Player.STATE_READY||p?.playbackState==Player.STATE_ENDED,
                    bufferMs=p?.takeIf{it.playbackState!=Player.STATE_IDLE}?.totalBufferedDuration,
                    declaredAudio=declaredAudio,audioDeclared=audioGroups.isNotEmpty(),audioSupported=audioSupported
                )
                val updated=(details+listOf("Декодер: "+(videoDecoderInfo?:"не определён"),channelGainStatus())+video.outputDiagnostics(playerFullscreen)+(if(afrEnabled())listOf(afrController.status())else emptyList())).joinToString("\n")
                if(currentStream.text.toString()!=updated)currentStream.text=updated
                main.postDelayed(this,1_150L)
            }
        }
        tick.run()
    }

    private var watchTapCandidate=false
    private var watchTapMoved=false
    private var watchTapX=0f
    private var watchTapY=0f
    override fun dispatchTouchEvent(event:MotionEvent):Boolean{
        if(event.actionMasked==MotionEvent.ACTION_DOWN){
            lastTouch=true
            val panel=playbackPanel
            val bounds=android.graphics.Rect()
            val onControls=panel?.visibility==View.VISIBLE&&panel.getGlobalVisibleRect(bounds)&&
                bounds.contains(event.rawX.toInt(),event.rawY.toInt())
            // Handle the video surface at Activity level: a video SurfaceView/custom
            // controller doesn't have to claim Android's click event.
            watchTapCandidate=playerFullscreen&&playing!=null&&panel!=null&&
                remoteDialog?.isShowing!=true&&!onControls
            watchTapMoved=false
            watchTapX=event.rawX;watchTapY=event.rawY
        }
        if(watchTapCandidate){
            when(event.actionMasked){
                MotionEvent.ACTION_MOVE -> {
                    val slop=android.view.ViewConfiguration.get(this).scaledTouchSlop
                    if(kotlin.math.abs(event.rawX-watchTapX)>slop||kotlin.math.abs(event.rawY-watchTapY)>slop)watchTapMoved=true
                }
                MotionEvent.ACTION_POINTER_DOWN -> watchTapMoved=true
                MotionEvent.ACTION_CANCEL -> watchTapCandidate=false
                MotionEvent.ACTION_UP -> {
                    watchTapCandidate=false
                    if(!watchTapMoved&&playerFullscreen&&playing!=null)
                        if(customControlsVisible())hideCustomControls()else showCustomControls()
                }
            }
            return true
        }
        if(customControlsVisible())renewControlsDeadline()
        return super.dispatchTouchEvent(event)
    }

    private fun findFirstShelf(parent:ViewGroup):RecyclerView?{
        for(i in 0 until parent.childCount){
            val child=parent.getChildAt(i)
            if(child is RecyclerView && (child.adapter?.itemCount?:0)>0)return child
            if(child is ViewGroup) findFirstShelf(child)?.let{return it}
        }
        return null
    }

    private fun routeCatalogueHeader(event:KeyEvent):Boolean{
        if(playerFullscreen||phoneRemoteDialog()?.isShowing==true)return false
        val key=event.keyCode
        if(event.action==KeyEvent.ACTION_UP&&headerArrow==key){headerArrow=0;return true}
        if(event.action!=KeyEvent.ACTION_DOWN||key !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)return false
        if(event.repeatCount>0&&headerArrow==key)return true
        val search=catalogueSearch?:return false
        val bar=catalogueHeader?:return false
        val active=currentFocus?:return false
        val reminder=watchLaterBanner?.takeIf{it.isShown}
        val inHeader=isChildOf(active,bar)
        if(inHeader){
            when(key){
                KeyEvent.KEYCODE_DPAD_UP -> Unit
                KeyEvent.KEYCODE_DPAD_LEFT -> search.requestFocus()
                KeyEvent.KEYCODE_DPAD_RIGHT -> reminder?.requestFocus()
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val old=beforeHeader?.takeIf{it.isShown&&it.isAttachedToWindow}
                    if(old?.requestFocus()!=true){
                        val first=findFirstShelf(shelves)
                        if(grid!=null)grid?.focusFirst()
                        else (first?.getChildAt(0)?:shelfSettingsButton)?.requestFocus()
                    }
                    beforeHeader=null
                }
            }
            headerArrow=key
            return true
        }
        if(key!=KeyEvent.KEYCODE_DPAD_UP)return false
        val first=findFirstShelf(shelves)
        val scroll=catalogueScroll?:return false
        if(first!=null&&!isChildOf(active,first))return false
        if(first==null&&active!==shelfSettingsButton)return false
        if(scroll.canScrollVertically(-1)){
            scroll.smoothScrollTo(0,0)
            headerArrow=key
            return true
        }
        beforeHeader=active
        if(!search.requestFocus())return false
        headerArrow=key
        return true
    }

    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        val key=event.keyCode
        if(event.action==KeyEvent.ACTION_DOWN&&key!=KeyEvent.KEYCODE_BACK)lastExitBackAt=0L
        val digit=when(key){
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> key-KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> key-KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }
        if(event.action==KeyEvent.ACTION_DOWN&&(digit>=0||key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER))lastTouch=false
        if(routeHiddenArchiveKey(event))return true
        if(event.action==KeyEvent.ACTION_UP&&handledRemoteKeys.remove(key))return true
        if(routeRetainedPreview(event))return true
        if(routeCatalogueHeader(event))return true
        if(numberMode()!=0&&digit>=0&&!archive&&currentFocus !is EditText&&
            remoteDialog?.isShowing!=true&&event.action==KeyEvent.ACTION_DOWN){
            if(event.repeatCount==0)collectChannelDigit(digit)
            handledRemoteKeys.add(key)
            return true
        }
        if(event.action==KeyEvent.ACTION_DOWN&&numberBadge!=null&&key==KeyEvent.KEYCODE_BACK){
            clearChannelNumber();handledRemoteKeys.add(key);return true
        }
        if(archive && (key==KeyEvent.KEYCODE_CHANNEL_UP || key==KeyEvent.KEYCODE_CHANNEL_DOWN))return true
        if(event.action!=KeyEvent.ACTION_DOWN || !playerFullscreen ||
            playing==null || remoteDialog?.isShowing==true ||
            window.decorView.hasWindowFocus().not())return super.dispatchKeyEvent(event)
        if(event.repeatCount>0 && key in handledRemoteKeys)return true
        val scheme=remoteMode()
        if(scheme==2&&!archive)return super.dispatchKeyEvent(event)
        val ok=key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_NUMPAD_ENTER
        if(nowNextOverlay!=null && (ok||key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)){
            handledRemoteKeys.add(key)
            if(ok||key==KeyEvent.KEYCODE_DPAD_DOWN)showCustomControls()
            return true
        }
        if(customControlsVisible() && (ok||key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)){
            renewControlsDeadline()
            val panel=playbackPanel
            if(archive&&panel?.timelineFocused()==true&&(key==KeyEvent.KEYCODE_DPAD_DOWN||ok)){
                panel.focusPrimary()
                handledRemoteKeys.add(key)
                return true
            }
            if(key==KeyEvent.KEYCODE_DPAD_DOWN||key==KeyEvent.KEYCODE_DPAD_UP){
                handledRemoteKeys.add(key)
                if(key==KeyEvent.KEYCODE_DPAD_UP&&archive&&panel?.timelineFocused()!=true&&panel?.focusTimeline()==true)return true
                if(key==KeyEvent.KEYCODE_DPAD_DOWN)showRecentPlaybackChannels() else showNowNext()
                return true
            }
            val focus=currentFocus
            if(panel!=null&&(focus==null||!isChildOf(focus,panel))){
                panel.focusPrimary()
                handledRemoteKeys.add(key)
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        val arrow=when(key){
            KeyEvent.KEYCODE_DPAD_UP -> PlaybackDirection.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> PlaybackDirection.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> PlaybackDirection.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> PlaybackDirection.RIGHT
            else -> null
        }
        if(controlMode()==1&&!dispatchingScreenRemote&&!ok&&arrow!=null)return super.dispatchKeyEvent(event)
        if(event.repeatCount>0)return super.dispatchKeyEvent(event)
        if(archive&&controllerVisible)return super.dispatchKeyEvent(event)
        if(!archive){
            val focused=currentFocus
            if(controllerVisible&&focused!=null&&focused!==video&&focused.isShown&&isChildOf(focused,video))
                return super.dispatchKeyEvent(event)
        }
        when {
            ok -> showCustomControls()
            arrow!=null -> performPlaybackArrow(arrow,scheme)
            !archive&&key==KeyEvent.KEYCODE_CHANNEL_UP -> changeLiveChannel(1)
            !archive&&key==KeyEvent.KEYCODE_CHANNEL_DOWN -> changeLiveChannel(-1)
            else -> return super.dispatchKeyEvent(event)
        }
        handledRemoteKeys.add(key)
        return true
    }

    private fun performPlaybackArrow(direction:PlaybackDirection,scheme:Int) {
        when(PlaybackKeys.action(direction,scheme,archive,cfg.getBoolean("reverse_live_vertical",false))){
            PlaybackArrow.NEXT -> changeLiveChannel(1)
            PlaybackArrow.PREVIOUS -> changeLiveChannel(-1)
            PlaybackArrow.SEEK_FORWARD -> seekArchive(30_000L)
            PlaybackArrow.SEEK_BACK -> seekArchive(-10_000L)
            PlaybackArrow.CHANNELS_START -> showRemoteChannels(dock=RemoteDock.START)
            PlaybackArrow.CHANNELS_BOTTOM -> showRemoteChannels(dock=RemoteDock.BOTTOM)
            PlaybackArrow.INFO_END -> showRemoteProgramme(RemoteDock.END)
            PlaybackArrow.INFO_TOP -> showRemoteProgramme(RemoteDock.TOP)
            PlaybackArrow.NONE -> Unit
        }
    }

    private fun isChildOf(view:View,parent:View):Boolean {
        var node=view.parent
        while(node is View) {
            if(node===parent)return true
            node=node.parent
        }
        return false
    }

    private fun currentChannelOrder():List<TvChannel> {
        val channels=visibleChannels()
        val byId=channels.associateBy(::identity)
        val preferred=remoteChannelIds.mapNotNull(byId::get)
        return if(preferred.isNotEmpty()&&playing?.let{c->preferred.any{identity(it)==identity(c)}}==true)preferred else channels
    }

    private fun changeLiveChannel(direction:Int) {
        val current=playing?:return
        val channels=currentChannelOrder()
        val index=channels.indexOfFirst{identity(it)==identity(current)}
        if(index<0)return
        val chosen=channels.getOrNull(index+direction)?:return
        open(chosen)
    }

    private data class DockAction(val icon:String,val label:String,val run:()->Unit)
    private fun dockButton(item:DockAction):TextView = text(item.icon,20f).apply{
        contentDescription=item.label
        gravity=Gravity.CENTER
        isFocusable=true
        isClickable=true
        if(android.os.Build.VERSION.SDK_INT>=26){
            defaultFocusHighlightEnabled=false
        }
        background=StateListDrawable().apply{
            addState(intArrayOf(android.R.attr.state_pressed),glass(13,230,pressed=true))
            addState(intArrayOf(android.R.attr.state_focused),glass(13,238,focused=true))
            addState(intArrayOf(),glass(13,205))
        }
        setOnClickListener{item.run()}
    }

    private fun dockStrip(items:List<DockAction>):LinearLayout = hrow().apply{
        gravity=Gravity.CENTER_VERTICAL
        items.forEachIndexed { i,item ->
            addView(dockButton(item),LinearLayout.LayoutParams(px(44),px(44)).apply{
                if(i!=0)marginStart=px(6)
            })
        }
    }

    private fun dockListHeight(rows:Int,dock:RemoteDock,rowDp:Int=43):Int{
        val fraction=when(dock){RemoteDock.BOTTOM,RemoteDock.TOP->.32f;else->.55f}
        val hardMax=px(if(dock==RemoteDock.BOTTOM||dock==RemoteDock.TOP)194 else 310)
        return minOf(px(rows.coerceAtLeast(1)*rowDp),
            minOf(hardMax,(resources.displayMetrics.heightPixels*fraction).toInt()).coerceAtLeast(px(rowDp)))
    }

    private fun remoteModal(
        title:String,content:View,height:Int?=null,dock:RemoteDock?=null,
        extra:List<DockAction> = emptyList(),onBack:(()->Unit)?=null,
        keyAction:((Int)->Boolean)?=null,dockInsetDp:Int=8,
        swipeAction:((Int,Float,Float)->Boolean)?=null,wideQuickPanel:Boolean=false,
        onHeading:((TextView)->Unit)?=null
    ):android.app.Dialog {
        remoteDialog?.dismiss()
        val playbackMenu=playerFullscreen
        val side=dock==RemoteDock.START||dock==RemoteDock.END
        val expandedSide=playbackMenu&&side
        val shape=vbox().apply{
            setPadding(px(10),px(6),px(10),px(8))
            background=glass(23,if(dock!=null&&playerFullscreen)202 else 233)
            addView(hrow().apply{
                if(extra.isNotEmpty()){
                    val top=dockStrip(extra)
                    addView(top,LinearLayout.LayoutParams(-2,-2).apply{marginEnd=px(6)})
                }
                addView(text(title,17f).apply{
                    gravity=Gravity.CENTER_VERTICAL
                    setTypeface(null,Typeface.BOLD)
                    maxLines=1
                    ellipsize=android.text.TextUtils.TruncateAt.END
                    onHeading?.invoke(this)
                },LinearLayout.LayoutParams(0,px(44),1f))
            })
            // Fill the expanded side card with its existing scrolling content.
            val contentParams=if(expandedSide)LinearLayout.LayoutParams(-1,0,1f)
                else LinearLayout.LayoutParams(-1,height?:-2)
            addView(content,contentParams)
        }
        return object:android.app.Dialog(this){
            private var downX=0f
            private var downY=0f
            private var horizontal=0
            private var track=false
            private fun swipeCancel(event:MotionEvent){
                MotionEvent.obtain(event).let{
                    it.action=MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(it)
                    it.recycle()
                }
            }
            override fun dispatchTouchEvent(event:MotionEvent):Boolean{
                if(swipeAction==null||!event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN))
                    return super.dispatchTouchEvent(event)
                when(event.actionMasked){
                    MotionEvent.ACTION_DOWN -> {
                        downX=event.rawX;downY=event.rawY
                        track=shape.getGlobalVisibleRect(android.graphics.Rect())&&event.x>=0&&event.y>=0
                        horizontal=0
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> track=false
                    MotionEvent.ACTION_MOVE -> if(track&&horizontal==0){
                        val dx=event.rawX-downX
                        val dy=kotlin.math.abs(event.rawY-downY)
                        if(dy>px(10)&&dy>=kotlin.math.abs(dx)*.82f)track=false
                        else if(kotlin.math.abs(dx)>px(46)&&kotlin.math.abs(dx)>dy*1.55f){
                            horizontal=if(dx>0)1 else -1
                            swipeCancel(event)
                            return true
                        }
                    }
                    MotionEvent.ACTION_UP -> if(horizontal!=0){
                        val direction=horizontal
                        horizontal=0;track=false
                        swipeAction.invoke(direction,downX,downY)
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {horizontal=0;track=false}
                }
                return if(horizontal!=0)true else super.dispatchTouchEvent(event)
            }
        }.apply {
            setContentView(shape)
            setCanceledOnTouchOutside(true)
            setOnDismissListener { if(remoteDialog===this){remoteDialog=null;syncClock();main.post{syncPhoneRemote()}} }
            if(onBack!=null)setOnCancelListener{onBack()}
            if(keyAction!=null)setOnKeyListener { _,code,event ->
                if(event.action==KeyEvent.ACTION_DOWN&&event.repeatCount==0)keyAction(code) else false
            }
            remoteDialog=this
            show()
            syncClock()
            val dm=resources.displayMetrics
            val wide=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
            val space=(dm.widthPixels-px(24)).coerceAtLeast(px(120))
            val usableHeight=fullscreenRoot?.height?.takeIf{it>0}
                ?:this@MainActivity.findViewById<View>(android.R.id.content)?.height?.takeIf{it>0}
                ?:dm.heightPixels
            val menuHeight=if(expandedSide)(usableHeight*.8f).toInt() else -2
            val maxWidth=when{
                wideQuickPanel&&playbackMenu->((playbackPanel?.let{it.width-it.paddingLeft-it.paddingRight}
                    ?.takeIf{it>0}?:fullscreenRoot?.width?.takeIf{it>0}?:dm.widthPixels)*.9f).toInt()
                side&&wide->minOf(px(335),(dm.widthPixels*.46f).toInt())
                side->px(312)
                dock==RemoteDock.BOTTOM||dock==RemoteDock.TOP->px(408)
                else->px(460)
            }
            window?.apply{
                setBackgroundDrawableResource(android.R.color.transparent)
                setLayout(minOf(maxWidth,space),menuHeight)
                setDimAmount(if(playerFullscreen)0f else .22f)
                if(dock!=null){
                    val edge=px(dockInsetDp)
                    setGravity(when(dock){
                        RemoteDock.START -> Gravity.START or Gravity.CENTER_VERTICAL
                        RemoteDock.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        RemoteDock.END -> Gravity.END or Gravity.CENTER_VERTICAL
                        RemoteDock.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    })
                    attributes=attributes.apply{ if(side)x=edge else y=edge }
                }
            }
            main.post{syncPhoneRemote()}
            if(dock!=null){
                val drift=px(12).toFloat()
                shape.alpha=.78f
                when(dock){
                    RemoteDock.START -> shape.translationX=-drift
                    RemoteDock.TOP -> shape.translationY=-drift
                    RemoteDock.END -> shape.translationX=drift
                    RemoteDock.BOTTOM -> shape.translationY=drift
                }
                shape.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(185L).start()
            }
        }
    }

    private data class DockCursor(val row:Int,val top:Int?=null)

    private inner class DockCursorList:ListView(this@MainActivity){
        private var row=0
        private var routed=false
        private var longConfirmed=false
        private var fingerRow=INVALID_POSITION
        private var fingerX=0f
        private var fingerY=0f

        // DPAD owns the saved cursor; direct touch must resolve the actual row.
        // Keep native scrolling and long-press handling.
        override fun dispatchTouchEvent(event:MotionEvent):Boolean{
            if(event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)){
                when(event.actionMasked){
                    MotionEvent.ACTION_DOWN -> {
                        fingerX=event.x
                        fingerY=event.y
                        fingerRow=pointToPosition(event.x.toInt(),event.y.toInt())
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val slop=android.view.ViewConfiguration.get(context).scaledTouchSlop
                        if(kotlin.math.abs(event.x-fingerX)>slop||kotlin.math.abs(event.y-fingerY)>slop)
                            fingerRow=INVALID_POSITION
                    }
                    MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN -> fingerRow=INVALID_POSITION
                    MotionEvent.ACTION_UP -> {
                        val current=pointToPosition(event.x.toInt(),event.y.toInt())
                        val target=fingerRow
                        fingerRow=INVALID_POSITION
                        if(target>=0&&target==current&&target<count&&adapter.isEnabled(target)&&
                            event.eventTime-event.downTime<android.view.ViewConfiguration.getLongPressTimeout()){
                            val hit=getChildAt(target-firstVisiblePosition)
                            val cancel=MotionEvent.obtain(event)
                            cancel.action=MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            row=target
                            decorateCursor()
                            return performItemClick(hit,target,adapter.getItemId(target))
                        }
                    }
                }
            }
            return super.dispatchTouchEvent(event)
        }

        private fun isConfirm(code:Int)=code==KeyEvent.KEYCODE_DPAD_CENTER||
            code==KeyEvent.KEYCODE_ENTER||code==KeyEvent.KEYCODE_NUMPAD_ENTER

        private fun decorateCursor(){
            if(!routed)return
            for(i in 0 until childCount){
                val child=getChildAt(i)
                val picked=firstVisiblePosition+i==row
                if(child.isActivated!=picked){
                    child.isActivated=picked
                    child.background=if(picked)frame(highlight,10,colors.accent)else null
                }
                if(child.isSelected!=picked)child.isSelected=picked
            }
        }

        override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
            super.onLayout(changed,l,t,r,b)
            decorateCursor()
        }

        private fun rowTop(index:Int):Int? =
            getChildAt(index-firstVisiblePosition)?.let{it.top-listPaddingTop}

        fun cursor():DockCursor=DockCursor(row,rowTop(row))

        fun restore(cursor:DockCursor){
            if(count==0)return
            routed=true
            selector=android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            row=cursor.row.coerceIn(0,count-1)
            // Enter DPAD navigation even after a touch opened this dialog. The first
            // arrow must move from the highlighted row, not just leave touch mode.
            requestFocusFromTouch()
            requestFocus()
            setSelectionFromTop(row,cursor.top?:0)
            decorateCursor()
        }

        override fun onKeyDown(code:Int,event:KeyEvent):Boolean{
            if(!routed)return super.onKeyDown(code,event)
            if(isConfirm(code)){
                if(event.repeatCount==0)longConfirmed=false
                else if(!longConfirmed&&event.isLongPress&&row in 0 until count){
                    val view=getChildAt(row-firstVisiblePosition)
                    longConfirmed=onItemLongClickListener?.onItemLongClick(this,view,row,adapter.getItemId(row))==true
                }
                return true
            }
            val step=when(code){
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> return super.onKeyDown(code,event)
            }
            if(count==0)return true
            val next=(row+step).coerceIn(0,count-1)
            val child=getChildAt(next-firstVisiblePosition)
            val itemHeight=(child?.height?:getChildAt(0)?.height?:px(42)).coerceAtLeast(1)
            val usable=(height-listPaddingTop-listPaddingBottom).coerceAtLeast(itemHeight)
            val top=(rowTop(next)?:if(step<0)0 else usable-itemHeight)
                .coerceIn(0,usable-itemHeight)
            row=next
            setSelectionFromTop(row,top)
            decorateCursor()
            return true
        }

        override fun onKeyUp(code:Int,event:KeyEvent):Boolean{
            if(!routed)return super.onKeyUp(code,event)
            if(code==KeyEvent.KEYCODE_DPAD_UP||code==KeyEvent.KEYCODE_DPAD_DOWN)return true
            if(isConfirm(code)){
                if(!event.isCanceled&&!longConfirmed&&row in 0 until count)
                    performItemClick(getChildAt(row-firstVisiblePosition),row,adapter.getItemId(row))
                longConfirmed=false
                return true
            }
            return super.onKeyUp(code,event)
        }
    }

    private fun dockList()=DockCursorList().apply{
        isFocusable=true
        isFocusableInTouchMode=true
        divider=android.graphics.drawable.ColorDrawable(0x28ffffff)
        dividerHeight=px(1)
        isVerticalScrollBarEnabled=false
        selector=frame(highlight,10,colors.accent)
        clipToPadding=true
    }
    private fun dockRow(reuse:View?,value:String):TextView =
        ((reuse as? TextView)?:text("",15f).apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(px(10),px(4),px(8),px(4));minHeight=px(42)
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        }).apply{text=value}

    private inner class PlaybackChannelRow : LinearLayout(this@MainActivity) {
        private val logo = ImageView(this@MainActivity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(2),px(1),px(2),px(1))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val initials = text("",11f,true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val title = text("",15f).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            includeFontPadding = false
        }
        private val archiveBadge=ImageView(this@MainActivity).apply{
            setImageResource(R.drawable.archive_film)
            setColorFilter(this@MainActivity.colors.accent)
            scaleType=ImageView.ScaleType.FIT_CENTER
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility=View.GONE
        }
        private val programmeTitle = text("",11f,true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            includeFontPadding = false
            visibility = View.GONE
        }
        private val remaining = text("",10f,true).apply{
            maxLines=1
            visibility=View.GONE
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            includeFontPadding=false
        }
        private val airtimeFill = android.graphics.drawable.ClipDrawable(
            android.graphics.drawable.GradientDrawable().apply{
                cornerRadius=px(2).toFloat()
                setColor(this@MainActivity.colors.accent)
            },Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL,
        )
        private val airtimeBar = View(this@MainActivity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
            val backing=android.graphics.drawable.GradientDrawable().apply{
                cornerRadius=px(2).toFloat()
                setColor((this@MainActivity.colors.secondary and 0xFFFFFF) or 0x38000000)
            }
            background=android.graphics.drawable.LayerDrawable(arrayOf(backing,airtimeFill))
        }
        private var channelDescription = ""
        private var airing:TvProgramme? = null
        private var boundGuideScope = ""
        private var boundGuideChannel:TvChannel? = null
        private var queriedAt = 0L
        private var generation = 0L

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(9),px(3),px(8),px(3))
            minimumHeight = px(42)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(FrameLayout(this@MainActivity).apply {
                background = glass(8,118)
                addView(initials,FrameLayout.LayoutParams(-1,-1))
                addView(logo,FrameLayout.LayoutParams(-1,-1))
            },LinearLayout.LayoutParams(px(40),px(27)).apply{marginEnd=px(8)})
            addView(vbox().apply{
                addView(hrow().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    addView(title,LinearLayout.LayoutParams(0,-2,1f))
                    addView(archiveBadge,LinearLayout.LayoutParams(px(18),px(18)).apply{marginStart=px(5)})
                },LinearLayout.LayoutParams(-1,-2))
                addView(programmeTitle,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(2)})
                addView(hrow().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    addView(airtimeBar,LinearLayout.LayoutParams(0,px(3),1f))
                    addView(remaining,LinearLayout.LayoutParams(-2,-2).apply{marginStart=px(6)})
                },LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(2)})
            },LinearLayout.LayoutParams(0,-2,1f))
        }

        fun bind(channel:TvChannel,number:String,active:Boolean){
            val token = ++generation
            val line = number + channel.name
            title.text = line
            title.setTypeface(null,if(active)Typeface.BOLD else Typeface.NORMAL)
            title.setTextColor(if(active)colors.accent else colors.text)
            val hasArchive=IptvData.advertisesArchive(channel,System.currentTimeMillis())
            archiveBadge.visibility=if(hasArchive)View.VISIBLE else View.GONE
            channelDescription = line+(if(active)", сейчас воспроизводится" else "")+
                (if(hasArchive)", есть архив" else "")
            val guideScope = loadedMode
            val different = boundGuideScope != guideScope || boundGuideChannel != channel
            if(different){
                boundGuideScope=guideScope
                boundGuideChannel=channel
                airing=null
                queriedAt=0L
            }
            fun renderProgramme(now:Long){
                val programme=airing?.takeIf{it.startMs<=now&&it.stopMs>now&&it.title.isNotBlank()}
                contentDescription=if(programme!=null)channelDescription+", сейчас в эфире: "+programme.title else channelDescription
                if(programme==null){
                    programmeTitle.visibility=View.GONE
                    airtimeBar.visibility=View.GONE
                    remaining.visibility=View.GONE
                    return
                }
                remaining.text=remainingLabel(programme.stopMs,now)
                remaining.visibility=View.VISIBLE
                contentDescription=contentDescription.toString()+", "+remaining.text
                programmeTitle.text=programme.title
                programmeTitle.visibility=View.VISIBLE
                val percent=((now-programme.startMs).toDouble()/(programme.stopMs-programme.startMs)*100).toInt().coerceIn(0,100)
                airtimeFill.level=percent*100
                airtimeBar.visibility=View.VISIBLE
            }
            val now=System.currentTimeMillis()
            renderProgramme(now)
            if(airing?.let{now<it.stopMs}!=true && now-queriedAt>=15_000L){
                queriedAt=now
                cachedProgramme(channel){ found ->
                    if(boundGuideChannel==channel && boundGuideScope==guideScope && loadedMode==guideScope){
                        airing=found
                        renderProgramme(System.currentTimeMillis())
                    }
                }
            }
            initials.text = tvLogoInitials(channel.name)
            initials.visibility = View.VISIBLE
            logo.setImageDrawable(null)

            val primary = channel.logo?.takeIf(String::isNotBlank)
            fun showImage(bitmap:android.graphics.Bitmap){
                if(generation!=token)return
                logo.setImageBitmap(bitmap)
                initials.visibility = View.INVISIBLE
            }
            fun epgLogo(){
                resolveGuideLogo(channel){ url ->
                    if(generation==token && !url.isNullOrBlank() && url!=primary){
                        TvLogoLoader.load(url){ bitmap -> bitmap?.let(::showImage) }
                    }
                }
            }
            if(primary==null)epgLogo()
            else TvLogoLoader.load(primary){ bitmap ->
                if(generation==token){
                    if(bitmap==null)epgLogo() else showImage(bitmap)
                }
            }
        }
    }

    private fun playbackChannelRow(reuse:View?,channel:TvChannel,number:String,active:Boolean):View =
        ((reuse as? PlaybackChannelRow) ?: PlaybackChannelRow()).apply{bind(channel,number,active)}

    private fun dockTouchRow(list:ListView,x:Float,y:Float,fallback:Int):Int{
        val at=IntArray(2);list.getLocationOnScreen(at)
        return list.pointToPosition((x-at[0]).toInt(),(y-at[1]).toInt()).takeIf{it>=0}?:fallback
    }

    private fun showRemoteChannels(
        channels:List<TvChannel> = currentChannelOrder(), title:String = "Каналы",
        dock:RemoteDock = RemoteDock.START,scopeKey:String=remoteScopeKey,highlighted:TvChannel?=playing,
        cursor:DockCursor?=null,quickRecent:Boolean=false
    ) {
        if(channels.isEmpty())return
        val selected=channels.indexOfFirst{c->highlighted?.let{identity(c)==identity(it)}==true}.coerceAtLeast(0)
        val options=dockList().apply{
            adapter=object:BaseAdapter(){
                override fun getCount()=channels.size
                override fun getItem(i:Int)=channels[i]
                override fun getItemId(i:Int)=i.toLong()
                override fun getView(i:Int,reuse:View?,parent:ViewGroup):View{
                    val c=channels[i]
                    val number=channelNumber(c,channels,scopeKey)?.let{"$it  "}.orEmpty()
                    return playbackChannelRow(reuse,c,number,playing?.let{identity(it)==identity(c)}==true)
                }
            }
            setOnItemLongClickListener { _,_,index,_ ->
                channels.getOrNull(index)?.let { showChannelActions(it); true } ?: false
            }
            setOnItemClickListener { _,_,index,_ ->
                val c=channels.getOrNull(index)?:return@setOnItemClickListener
                remoteDialog?.dismiss()
                remoteChannelIds=channels.map(::identity)
                remoteScopeKey=scopeKey
                activateCatalogChannel(c)
            }
        }
        fun groups(){
            val saved=options.cursor()
            showRemoteGroups(channels,title,dock,scopeKey,saved)
        }
        fun openGuide(row:Int=options.cursor().row){
            val saved=options.cursor().let{if(it.row==row)it else DockCursor(row)}
            val c=channels.getOrNull(row)?:return
            showGuide(c,dock,onBack={
                showRemoteChannels(channels,title,dock,scopeKey,c,cursor=saved)
            },returnArrow=KeyEvent.KEYCODE_DPAD_LEFT)
        }
        // Only the explicit quick bottom history panel suppresses category/programme navigation.
        // A normal fullscreen channel drawer from the Recent category is still a full drawer.
        val isRecent=quickRecent
        val content=vbox().apply{
            if(!isRecent){
            val hint=hrow().apply{
                setPadding(px(8),px(1),px(8),px(3))
                isFocusable=false
                val left=text(if(usesTouch())"Смахни влево: категории" else "← Категории",12f,true).apply {
                    gravity=Gravity.START
                    maxLines=2
                    isFocusable=false
                }
                val right=text(if(usesTouch())"Смахни вправо: программа" else "Программа →",12f,true).apply {
                    gravity=Gravity.END
                    maxLines=2
                    isFocusable=false
                }
                addView(left,LinearLayout.LayoutParams(0,-2,1f))
                addView(right,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=px(6)})
            }
            addView(hint,LinearLayout.LayoutParams(-1,-2))
            }
            val side=dock==RemoteDock.START||dock==RemoteDock.END
            addView(options,if(playerFullscreen&&side)LinearLayout.LayoutParams(-1,0,1f)
                else LinearLayout.LayoutParams(-1,dockListHeight(channels.size,dock,56)))
        }
        remoteModal(title,content,dock=dock,wideQuickPanel=isRecent,
            swipeAction=if(isRecent)null else {dir,x,y->
                if(dir<0)groups() else openGuide(dockTouchRow(options,x,y,options.cursor().row))
                true
            },
            keyAction=if(isRecent)null else {code -> when(code){
                KeyEvent.KEYCODE_DPAD_LEFT -> {groups();true}
                KeyEvent.KEYCODE_DPAD_RIGHT -> {openGuide();true}
                else->false
            }})
        options.restore(cursor?:DockCursor(selected))
    }

    private fun showRemoteGroups(
        prior:List<TvChannel>,priorTitle:String,dock:RemoteDock,priorKey:String,priorCursor:DockCursor
    ){
        val visible=visibleChannels()
        val groups=visible.groupBy{it.group.ifBlank{"Другие"}}.entries.toList()
        val by=visible.associateBy(::identity)
        val items=buildList {
            add(Triple("all","Все каналы",visible))
            if(showFavorites())add(Triple("fav","Избранное",favorites.mapNotNull(by::get)))
            if(showRecent())add(Triple("recent","Последние",recents.mapNotNull(by::get)))
            groups.forEach{(name,entries)->add(Triple("g:"+name,name,entries))}
        }.filter{it.third.isNotEmpty()}
        if(items.isEmpty())return
        fun enter(index:Int){
            val item=items.getOrNull(index)?:return
            if(item.first==priorKey){
                showRemoteChannels(prior,priorTitle,dock,priorKey,cursor=priorCursor)
            }else{
                showRemoteChannels(item.third,item.second,dock,item.first)
            }
        }
        val options=dockList().apply{
            adapter=object:BaseAdapter(){
                override fun getCount()=items.size
                override fun getItem(i:Int)=items[i].second
                override fun getItemId(i:Int)=i.toLong()
                override fun getView(i:Int,reuse:View?,parent:ViewGroup):View{
                    val row=(reuse as? LinearLayout)?:hrow().apply{
                        gravity=Gravity.CENTER_VERTICAL;minimumHeight=px(43);setPadding(px(9),px(3),px(8),px(3))
                        addView(text("",15f).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
                        addView(text("",12f,true),LinearLayout.LayoutParams(-2,-2).apply{marginStart=px(6)})
                    }
                    val name=getItem(i)
                    val count=items[i].third.size
                    (row.getChildAt(0) as TextView).text=name
                    (row.getChildAt(1) as TextView).text=count.toString()
                    row.contentDescription="$name, каналов: $count"
                    return row
                }
            }
            setOnItemClickListener { _,_,index,_->enter(index) }
        }
        fun back(){showRemoteChannels(prior,priorTitle,dock,priorKey,cursor=priorCursor)}
        remoteModal("Категории",options,dockListHeight(items.size,dock),dock,
            swipeAction={dir,x,y->
                if(dir>0)enter(dockTouchRow(options,x,y,options.cursor().row))else back()
                true
            },onBack=::back,keyAction={code->
                if(code==KeyEvent.KEYCODE_DPAD_RIGHT){enter(options.cursor().row);true}else false
            })
        options.restore(DockCursor(items.indexOfFirst{it.first==priorKey}.coerceAtLeast(0)))
    }

    private fun exitArrow(dock:RemoteDock):Int = when(dock){
        RemoteDock.START -> KeyEvent.KEYCODE_DPAD_RIGHT
        RemoteDock.END -> KeyEvent.KEYCODE_DPAD_LEFT
        RemoteDock.TOP -> KeyEvent.KEYCODE_DPAD_DOWN
        RemoteDock.BOTTOM -> KeyEvent.KEYCODE_DPAD_UP
    }

    private fun showRemoteProgramme(dock:RemoteDock,descriptionOnly:Boolean=false) {
        val channel=playing?:return
        val body=text("Загружаю описание…",15f).apply{
            setPadding(px(6),px(6),px(6),px(8))
            setLineSpacing(px(2).toFloat(),1f)
        }
        val back={showRemoteProgramme(dock)}
        val info=vbox()
        val side=dock==RemoteDock.START||dock==RemoteDock.END
        info.addView(text(if(side)"← К эфиру" else "↓ К эфиру",13f).apply{
            alpha=.72f;setPadding(px(6),0,px(6),px(5))
        })
        val scroll=ScrollView(this).apply{
            isFocusable=true
            addView(body)
        }
        info.addView(scroll,LinearLayout.LayoutParams(-1,if(side)0 else px(90),if(side)1f else 0f))
        fun navigate(dir:Int):Boolean{
            if(dir<0){remoteDialog?.dismiss();return true}
            if(!descriptionOnly){showGuide(channel,dock,onBack=back);return true}
            return false
        }
        val dlg=remoteModal(if(descriptionOnly)"Описание передачи · "+channel.name else channel.name,info,dock=dock,
            swipeAction={dir,_,_->navigate(dir)},keyAction={ code ->
                if(code==exitArrow(dock))navigate(-1)
                else if(code==KeyEvent.KEYCODE_DPAD_RIGHT)navigate(1) else false
            })
        scroll.post{if(dlg.isShowing&&!usesTouch()){scroll.requestFocusFromTouch();scroll.requestFocus()}}
        val recorded=playingArchiveProgramme.takeIf{archive}
        if(archive&&archiveByTime&&recorded!=null){
            body.text=recorded.title+"\nНет телепрограммы и описания передачи."
            return
        }
        val key=loadedMode
        if(guideLookup.isShutdown)return
        guideLookup.execute{
            val timestamp=System.currentTimeMillis()
            val item=recorded?:GuideJobs.readFor(applicationContext,key,channel)
                .ifEmpty{if(allowQuickGuide(key))StandardGuide.fetch(channel)else emptyList()}
                .firstOrNull{timestamp>=it.startMs&&timestamp<it.stopMs}
            main.post{
                if(isDestroyed||remoteDialog!==dlg||playing!=channel)return@post
                body.text=if(item==null)"Нет сведений о текущей передаче." else {
                    val time=SimpleDateFormat("HH:mm",Locale.getDefault())
                    item.title+" · "+time.format(Date(item.startMs))+"–"+time.format(Date(item.stopMs))+
                        (item.description?.takeIf{it.isNotBlank()}?.let{"\n\n"+it}.orEmpty())
                }
            }
        }
    }

    private fun showRemoteStreams(dock:RemoteDock,onBack:(()->Unit)?=null) {
        val channel=playing?:return
        val choices=sources.toList()
        if(choices.isEmpty())return
        val options=dockList().apply{
            adapter=object:BaseAdapter(){
                override fun getCount()=choices.size
                override fun getItem(i:Int)=IptvData.streamLabel(channel,choices[i].second)
                override fun getItemId(i:Int)=i.toLong()
                override fun getView(i:Int,reuse:View?,parent:ViewGroup):View =
                    dockRow(reuse,(if(i==activeSource)"▶  " else "")+getItem(i))
            }
            setOnItemClickListener{_,_,index,_->
                if(index in choices.indices&&playing==channel&&sources==choices){
                    remoteDialog?.dismiss();val target=archivePosition().takeIf{archive};saveArchivePosition()
                retried=false;liveRecovery.reset();playSource(index,target)
                }
            }
        }
        // UP/DOWN are list navigation; Back still returns via the modal onCancel.
        remoteModal("Потоки",options,dockListHeight(choices.size,dock),dock,onBack=onBack)
        options.restore(DockCursor(activeSource.coerceIn(0,choices.lastIndex)))
    }

    private fun identity(c:TvChannel)=c.group + " • " + c.name
    private fun fullNumberScope(key:String):List<TvChannel> = when {
        key=="fav" -> list.associateBy(::identity).let { byId -> favorites.mapNotNull(byId::get) }
        key=="recent" -> list.associateBy(::identity).let { byId -> recents.mapNotNull(byId::get) }
        key.startsWith("g:") -> list.filter { it.group.ifBlank{"Другие"}==key.substring(2) }
        else -> list
    }

    private fun channelNumber(c:TvChannel,scope:List<TvChannel>,scopeKey:String):Int? {
        val key=identity(c)
        val items=when(numberMode()){
            1 -> if(compactNumbers())visibleChannels() else list
            2 -> if(compactNumbers())scope else fullNumberScope(scopeKey)
            else -> return null
        }
        return (items.indexOfFirst{identity(it)==key}+1).takeIf{it>0}
    }

    private fun numberScopeKey():String =
        if(playerFullscreen || grid==null&&playing!=null) remoteScopeKey else grid?.currentCategoryKey()?:"all"

    private fun numberedScope():List<TvChannel> = when(numberMode()){
        1 -> if(compactNumbers())visibleChannels() else list
        2 -> if(!compactNumbers())fullNumberScope(numberScopeKey())
            else if(playerFullscreen || grid==null&&playing!=null)currentChannelOrder() else grid?.currentItems()?:visibleChannels()
        else -> emptyList()
    }

    private fun clearChannelNumber(){
        main.removeCallbacks(lookupNumber);pendingNumberSwitch?.let(main::removeCallbacks);pendingNumberSwitch=null
        numberDigits="";numberPreview=false
        numberBadge?.let{(it.parent as? ViewGroup)?.removeView(it)}
        numberBadge=null
    }

    private fun showChannelNumber(label:String) {
        val root=fullscreenRoot ?: findViewById<FrameLayout>(android.R.id.content) ?: return
        val badge=numberBadge ?: text("",19f).apply {
            setTypeface(null,Typeface.BOLD)
            setPadding(px(16),px(9),px(16),px(9))
            maxLines=2
            background=frame(0xFF151518.toInt(),12,colors.accent)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also{ view ->
            val gravity=if(playerFullscreen)Gravity.TOP or Gravity.START else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            root.addView(view,FrameLayout.LayoutParams(-2,-2,gravity).apply {
                topMargin=px(12);bottomMargin=px(20)
                marginStart=px(14);marginEnd=px(if(playerFullscreen)76 else 14)
            });numberBadge=view
        }
        badge.text=label
    }

    private fun collectChannelDigit(digit:Int) {
        if(numberPreview)clearChannelNumber()
        if(numberDigits.length>=5)return
        clearNotice()
        numberDigits+=digit
        showChannelNumber(numberDigits)
        main.removeCallbacks(lookupNumber)
        main.postDelayed(lookupNumber,850L)
    }

    private fun previewChannelNumber(){
        if(numberDigits.isEmpty())return
        val digits=numberDigits
        val scope=numberedScope()
        val chosen=digits.toIntOrNull()?.let{scope.getOrNull(it-1)}?.takeUnless{identity(it) in hiddenIds}
        numberPreview=true
        showChannelNumber(if(chosen==null)"Канал $digits не найден" else "$digits · "+chosen.name)
        pendingNumberSwitch=Runnable {
            if(!numberPreview||numberDigits!=digits||numberBadge==null)return@Runnable
            clearChannelNumber()
            if(chosen==null||!allowPlay||archive||identity(chosen) in hiddenIds||list.none{identity(it)==identity(chosen)})return@Runnable
                if(numberMode()==2){
                    remoteScopeKey=numberScopeKey()
                    remoteChannelIds=scope.map(::identity)
                }else{
                    remoteScopeKey="all"
                    remoteChannelIds=emptyList()
                }
            hideCustomControls()
            activateCatalogChannel(chosen,repeatToFullscreen=false)
        }.also{main.postDelayed(it,2000L)}
    }

    private fun showChannelActions(c:TvChannel) {
        val menu=vbox()
        val star=if(identity(c) in favorites)"Убрать из избранного" else "В избранное"
        menu.addView(button("Просмотреть телепередачу"){
            showGuide(c,onBack={showChannelActions(c)})
        },LinearLayout.LayoutParams(-1,-2))
        menu.addView(button(star){remoteDialog?.dismiss();toggleFavorite(c)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(6)})
        menu.addView(button("Скрыть канал"){
            remoteDialog?.dismiss()
            AlertDialog.Builder(this).setTitle("Скрыть канал?")
                .setMessage(c.name+"\nКанал не удалится из плейлиста. Его можно вернуть в настройках.")
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Скрыть"){_,_->
                    cfg.edit().putStringSet(hiddenKey(),hiddenIds+identity(c)).apply()
                    if(playing==c){
                        clearChannelNumber()
                        saveArchivePosition()
                        playbackEpoch++
                        stopLiveRecovery();liveRecovery.reset()
                        livePause=null
                        player?.stop();playing=null;archive=false;sources=emptyList()
                        if(playerFullscreen)setFullscreen(false) else {
                            viewingBox?.visibility=View.GONE
                            note.text=""
                        }
                    }
                    redraw()
                }.showWithRemote()
        },LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(6)})
        remoteModal(c.name,menu)
        menu.getChildAt(0)?.requestFocus()
    }

    private fun showHiddenChannels() {
        val hidden=list.filter { identity(it) in hiddenIds }
        if(hidden.isEmpty()){toast("Нет скрытых каналов в этом плейлисте");return}
        AlertDialog.Builder(this).setTitle("Скрытые каналы").setAdapter(pickerRows(hidden.map{it.name})){_,index->
            val c=hidden[index]
            AlertDialog.Builder(this).setTitle("Вернуть канал?").setMessage(c.name)
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Вернуть"){_,_->
                    cfg.edit().putStringSet(hiddenKey(),hiddenIds-identity(c)).apply()
                    redraw()
                }.showWithRemote()
        }.setNegativeButton("Назад",null).showWithRemote()
    }

    private val watchLaterStore by lazy { WatchLaterStore(this) }
    private var watchLaterBanner:LinearLayout?=null
    private var watchLaterHeadline:TextView?=null
    private var watchLaterMeta:TextView?=null
    private var watchLaterCount:TextView?=null

    private fun attachWatchLaterBanner(row:LinearLayout) {
        val headline=text("",13f).apply{
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val meta=text("",12f,true).apply{
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val count=text("",12f,true).apply{
            gravity=Gravity.END
            maxLines=1
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val banner=object:LinearLayout(this){
            private val tick=object:Runnable{
                override fun run(){
                    if(!isAttachedToWindow||isDestroyed)return
                    refreshWatchLaterBanner()
                    postDelayed(this,60_000L)
                }
            }
            override fun onAttachedToWindow(){
                super.onAttachedToWindow()
                post(tick)
            }
            override fun onDetachedFromWindow(){
                removeCallbacks(tick)
                super.onDetachedFromWindow()
            }
        }.apply{
            orientation=LinearLayout.VERTICAL
            minimumHeight=px(47)
            setPadding(px(10),px(5),px(10),px(6))
            addView(hrow().apply{
                addView(meta,LinearLayout.LayoutParams(0,-2,1f))
                addView(count,LinearLayout.LayoutParams(-2,-2).apply{marginStart=px(6)})
            },LinearLayout.LayoutParams(-1,-2))
            addView(headline,LinearLayout.LayoutParams(-1,-2))
            background=StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_pressed),glass(12,232,pressed=true))
                addState(intArrayOf(android.R.attr.state_focused),glass(12,236,focused=true))
                addState(intArrayOf(),glass(12,188))
            }
            if(Build.VERSION.SDK_INT>=26)defaultFocusHighlightEnabled=false
            isFocusable=true
            isClickable=true
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener{showWatchLaterQueue()}
        }
        watchLaterBanner=banner
        watchLaterHeadline=headline
        watchLaterMeta=meta
        watchLaterCount=count
        banner.id=View.generateViewId()
        row.addView(banner,LinearLayout.LayoutParams(0,-1,1f).apply{marginStart=px(5)})
        refreshWatchLaterBanner()
    }

    private fun watchLaterProfile()=startupProfile(settingsValue())

    private fun addWatchLater(c:TvChannel,p:TvProgramme){
        if(p.title.isBlank()||p.startMs<=0||p.stopMs<=p.startMs)return
        val safeGuideId=p.channelId.takeIf{it.length<=120 && it.matches(Regex("[a-zA-Z0-9._:-]+"))}.orEmpty()
        val item=SavedTvProgramme(watchLaterProfile(),liveId(c),c.name.take(160),safeGuideId,
            p.title.take(300),p.startMs,p.stopMs)
        when(watchLaterStore.add(item)){
            WatchLaterStore.AddResult.ADDED->{
                refreshWatchLaterBanner()
                toast("Добавлено в «Посмотреть позже»")
            }
            WatchLaterStore.AddResult.ALREADY->toast("Уже в списке «Посмотреть позже»")
            WatchLaterStore.AddResult.FULL->toast("Список заполнен. Удали ненужную передачу.",NoticeTone.WARNING)
        }
    }

    private fun watchLaterTime(at:Long)=SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(Date(at))

    private fun refreshWatchLaterBanner(){
        val time=System.currentTimeMillis()
        val entries=watchLaterOrdered(watchLaterStore.items(),watchLaterProfile(),time)
        grid?.updateWatchLaterCount(entries.size)
        val banner=watchLaterBanner?:return
        val nearest=entries.firstOrNull()
        val hadFocus=banner.hasFocus()
        banner.visibility=if(nearest!=null)View.VISIBLE else View.GONE
        if(nearest==null&&hadFocus)catalogueSearch?.requestFocus()
        if(nearest==null)return
        val isToday=SimpleDateFormat("yyyyMMdd",Locale.getDefault()).let{it.format(Date(time))==it.format(Date(nearest.start))}
        val start=if(isToday)"Сегодня "+SimpleDateFormat("HH:mm",Locale.getDefault()).format(Date(nearest.start))
                  else watchLaterTime(nearest.start)
        val timing=when(watchLaterTiming(nearest,time)){
            WatchLaterTiming.LIVE -> "Уже в эфире"
            WatchLaterTiming.UPCOMING -> start
            WatchLaterTiming.PAST -> start
        }
        val metaLine="$timing · ${nearest.channelName}"
        val extra=(entries.size-1).takeIf{it>0}?.let{"+$it"}.orEmpty()
        if(watchLaterHeadline?.text?.toString()!=nearest.title)watchLaterHeadline?.text=nearest.title
        if(watchLaterMeta?.text?.toString()!=metaLine)watchLaterMeta?.text=metaLine
        if(watchLaterCount?.text?.toString()!=extra)watchLaterCount?.text=extra
        watchLaterCount?.visibility=if(extra.isEmpty())View.GONE else View.VISIBLE
        banner.contentDescription="Посмотреть позже: $timing, ${nearest.title}, ${nearest.channelName}. В списке: ${entries.size}"
    }

    private fun watchLaterChannel(saved:SavedTvProgramme):TvChannel? =
        if(watchLaterProfile()!=saved.profile)null
        else visibleChannels().firstOrNull{liveId(it)==saved.channelKey}

    private fun showWatchLaterQueue(selected:DockCursor?=null){
        val now=System.currentTimeMillis()
        val profile=watchLaterProfile()
        val saved=watchLaterOrdered(watchLaterStore.items(),profile,now)
        if(saved.isEmpty()){
            remoteModal("Посмотреть позже",text("Пока ничего не сохранено.",15f).apply{
                setPadding(px(8),px(8),px(8),px(13))
            })
            return
        }
        val options=dockList().apply{
            adapter=object:BaseAdapter(){
                override fun getCount()=saved.size
                override fun getItem(position:Int)=saved[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int, reuse:View?, parent:ViewGroup):View{
                    val item=saved[position]
                    val state=if(item.profile!=profile)"Другой плейлист" else when(watchLaterTiming(item,now)){
                        WatchLaterTiming.LIVE->"В эфире"
                        WatchLaterTiming.UPCOMING->"Скоро"
                        WatchLaterTiming.PAST->"Эфир прошёл"
                    }
                    return dockRow(reuse,watchLaterTime(item.start)+" · "+item.channelName+"\n"+item.title).apply{
                        maxLines=3
                        minHeight=px(72)
                        contentDescription="${item.title}, ${item.channelName}, ${watchLaterTime(item.start)}, $state"
                        setTextColor(if(item.profile==profile&&watchLaterTiming(item,now)==WatchLaterTiming.LIVE)
                            colors.accent else colors.text)
                    }
                }
            }
            setOnItemClickListener { _,_,index,_ ->
                saved.getOrNull(index)?.let{showWatchLaterEntry(it,cursor().let{c->if(c.row==index)c else DockCursor(index)})}
            }
        }
        remoteModal("Посмотреть позже · ${saved.size}",options,dockListHeight(saved.size,RemoteDock.END,73))
        options.restore(selected?:DockCursor(0))
    }

    private fun showWatchLaterEntry(item:SavedTvProgramme,cursor:DockCursor){
        val channel=watchLaterChannel(item)
        val snapshot = channel?.let{TvProgramme(item.programmeChannel.ifBlank{it.tvgId?:it.name},
            item.start,item.stop,item.title,listOf(it.name))}
        val body=vbox()
        val info=text("",15f,true).apply{setPadding(px(8),px(8),px(8),px(8))}
        val actions=vbox()
        body.addView(info,LinearLayout.LayoutParams(-1,-2))
        body.addView(actions,LinearLayout.LayoutParams(-1,-2))
        fun back(){showWatchLaterQueue(cursor)}
        fun render(programme:TvProgramme?,loading:Boolean=false){
            val current=System.currentTimeMillis()
            val sameProfile=watchLaterProfile()==item.profile
            val currentChannel=watchLaterChannel(item)
            val timing=watchLaterTiming(item,current)
            val canArchive=programme!=null&&currentChannel!=null&&
                IptvData.archiveSources(currentChannel,programme,current).isNotEmpty()
            val state=when{
                !sameProfile -> "Передача из другого плейлиста."
                currentChannel==null -> "Канал скрыт или больше не найден."
                timing==WatchLaterTiming.UPCOMING -> "Передача ещё не началась."
                timing==WatchLaterTiming.LIVE -> "Сейчас в эфире."
                canArchive -> "Запись доступна."
                loading -> "Проверяю наличие записи…"
                else -> "Запись недоступна."
            }
            info.text=item.channelName+" · "+watchLaterTime(item.start)+"\n"+state+
                programme?.description?.takeIf{it.isNotBlank()}?.take(240)?.let{"\n\n"+it}.orEmpty()
            actions.removeAllViews()
            if(currentChannel!=null&&(timing==WatchLaterTiming.LIVE||canArchive)){
                actions.addView(button(if(canArchive)"Смотреть запись" else "Перейти к эфиру"){
                    val source=watchLaterChannel(item)?:return@button
                    remoteDialog?.dismiss()
                    if(canArchive&&programme!=null){
                        open(source,programme)
                        if(fullscreenByDefault()&&playing==source&&playingArchiveProgramme?.startMs==programme.startMs&&!playerFullscreen)
                            setFullscreen(true)
                    }else activateCatalogChannel(source)
                },LinearLayout.LayoutParams(-1,-2))
            }
            actions.addView(button("Убрать из списка"){
                watchLaterStore.remove(item)
                refreshWatchLaterBanner()
                back()
            },LinearLayout.LayoutParams(-1,-2))
        }
        val checkArchive=channel!=null && watchLaterTiming(item,System.currentTimeMillis())==WatchLaterTiming.PAST &&
            loadedMode.isNotBlank() && !guideLookup.isShutdown
        render(snapshot,checkArchive)
        val dialog=remoteModal(item.title,body,onBack=::back)
        if(checkArchive&&channel!=null){
            val mode=loadedMode
            guideLookup.execute{
                val exact=GuideJobs.readFor(applicationContext,mode,channel).firstOrNull{
                    it.startMs==item.start&&it.title.trim().equals(item.title.trim(),ignoreCase=true)
                }
                main.post{if(!isDestroyed&&dialog===remoteDialog&&loadedMode==mode)render(exact?:snapshot)}
            }
        }
    }

    private fun redraw() {
        if(isDestroyed || playerFullscreen) return
        refreshWatchLaterBanner()
        val channelsInView=visibleChannels()
        val g=grid
        if(g!=null){
            val by=channelsInView.associateBy(::identity)
            g.show(channelsInView,recents.mapNotNull(by::get),favorites.mapNotNull(by::get),showFavorites(),showRecent())
            g.markPlaying(playing)
            return
        }
        shelves.removeAllViews()
        allChannelsShelf=null
        recentRow=null; favoriteRow=null
        if(channelsInView.isEmpty()){
            shelf("Все каналы",channelsInView)
        }else{
            if(showFavorites())favoriteRow=vbox().also{shelves.addView(it)}
            if(showRecent())recentRow=vbox().also{shelves.addView(it)}
            updatePersonalShelves()
            shelf("Все каналы",channelsInView)
            for((group,channels) in channelsInView.groupBy { it.group.ifBlank { "Другие" } })
                shelf(group,channels,scopeKey="g:"+group)
        }
        shelfSettingsButton=button("Настройки",shelfFocus=true){
            settings(null,returnToShelfFooter=true)
        }.apply{
            tag=ShelfFocus.MARK
        }.also{shelves.addView(it,LinearLayout.LayoutParams(-1,-2).apply{
            topMargin=px(12)
            bottomMargin=px(14)
        })}
    }
    private fun updatePersonalShelves() {
        if(playerFullscreen)return
        val visible=visibleChannels()
        val byKey=visible.associateBy(::identity)
        grid?.let{it.show(visible,recents.mapNotNull(byKey::get),favorites.mapNotNull(byKey::get),showFavorites(),showRecent());return}
        val priorView=currentFocus
        val prior=priorView?.let(shelfFocusTargets::get)
        recentRow?.let { it.removeAllViews(); shelf("Последние",recents.mapNotNull(byKey::get),it,"recent") }
        favoriteRow?.let { it.removeAllViews(); shelf("Избранное",favorites.mapNotNull(byKey::get),it,"fav") }
        if(prior!=null&&priorView?.isAttachedToWindow!=true&&!usesTouch())
            shelves.post{restoreCatalogFocus(prior.second,prior.first)}
    }
    private fun shelf(title:String,channels:List<TvChannel>,target:LinearLayout=shelves,scopeKey:String="all") {
        target.addView(text(title,18f).apply{setTypeface(null,Typeface.BOLD);setPadding(0,px(10),0,px(4))})
        if(channels.isEmpty()) {
            target.addView(text("Пока пусто",13f,true).apply{setPadding(0,0,0,px(8))})
            return
        }
        val row=RecyclerView(this).apply {
            layoutManager=LinearLayoutManager(this@MainActivity,RecyclerView.HORIZONTAL,false)
            itemAnimator=null; overScrollMode=View.OVER_SCROLL_NEVER; isFocusable=false
            adapter=object:RecyclerView.Adapter<Card>() {
                override fun getItemCount()=channels.size
                override fun onCreateViewHolder(parent:ViewGroup,type:Int)=Card(ShelfTile(parent.context,colors).apply{tag=ShelfFocus.MARK})
                override fun onBindViewHolder(holder:Card,position:Int){
                    val c=channels[position]; val b=holder.tile
                    val hasArchive=c.urls.any { source ->
                        val meta=c.streamMetadata[source]
                        val mode=(meta?.catchupMode ?: c.catchupMode).orEmpty().lowercase(Locale.ROOT)
                        val days=meta?.catchupDays ?: c.catchupDays
                        val template=meta?.catchupSource ?: c.catchupSource
                        days != 0 && mode in listOf("", "default", "append", "shift", "siptv") &&
                            (mode in listOf("shift", "siptv") || !template.isNullOrBlank())
                    }
                    b.bind(c,identity(c) in favorites,hasArchive,fallbackLogo=::resolveGuideLogo,number=channelNumber(c,channels,scopeKey),schedule=::cachedProgramme)
                    shelfFocusTargets[b]=scopeKey to c
                    b.setOnClickListener{ remoteScopeKey=scopeKey;remoteChannelIds=channels.map(::identity);activateCatalogChannel(c,resumeArchivePreview=true) }
                    b.setOnLongClickListener{ showChannelActions(c);true }
                }
                override fun onViewRecycled(holder:Card){holder.tile.clear()}
            }
        }
        target.addView(row,LinearLayout.LayoutParams(-1,px(shelfTileHeight()+9)))
        if(scopeKey=="all")allChannelsShelf=row
    }

    private fun shelfTileHeight()=when(cardDensity()){
        1 -> 106
        2 -> 144
        else -> 118
    }

    private inner class Card(val tile:ShelfTile):RecyclerView.ViewHolder(tile) {
        init {
            val wide=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
            val automatic=if(wide)(resources.configuration.screenWidthDp*.21f).toInt().coerceIn(156,246) else 152
            val width=when(cardDensity()){
                1 -> (automatic*.79f).toInt().coerceAtLeast(120)
                2 -> (automatic*1.3f).toInt()
                else -> automatic
            }
            tile.layoutParams=RecyclerView.LayoutParams(px(width),px(shelfTileHeight())).apply{marginEnd=px(9)}
        }
    }

    private fun toggleFavorite(c:TvChannel?=playing) {
        val ch=c ?: return
        val id=identity(ch)
        if(!favorites.add(id)) favorites.remove(id)
        cfg.edit().putStringSet("favorites",favorites.toSet()).apply()
        toast(if(id in favorites) "Добавлено в избранное" else "Убрано из избранного")
        updatePersonalShelves()
        if(!playerFullscreen&&grid==null)refreshVisibleShelfLogos(shelves)
    }

    private fun settingsValue():LocalTvSettings{
        val isCustom=cfg.getBoolean("custom",false)
        // Prior builds called the fork "standard". Keep both the actual source and
        // its older playlist/EPG/bookmark/start-up namespace for upgraded installs.
        val savedFork=if(cfg.contains("playlist_fork"))cfg.getBoolean("playlist_fork",false)else null
        val isFork=!isCustom&&BuiltInPlaylists.defaultFork(savedFork,cfg.contains("custom"),
            File(filesDir,"playlist-standard.m3u").isFile,File(filesDir,"playlist-upstream.m3u").isFile)
        val legacyUrl=cfg.getString("playlist","").orEmpty()
        val catalog=cfg.getString("named_playlists",null)
        val named=if(catalog==null)buildList{
            if(legacyUrl.isNotBlank())add(NamedTvPlaylist(NamedTvPlaylist.LEGACY_URL,"Свой плейлист",legacyUrl))
            if(File(filesDir,"imported.m3u").isFile)add(NamedTvPlaylist(NamedTvPlaylist.LEGACY_FILE,"Импортированный M3U",""))
        }else runCatching{
            val json=org.json.JSONArray(catalog)
            (0 until minOf(json.length(),NamedTvPlaylist.LIMIT)).mapNotNull{ index ->
                val item=json.optJSONObject(index)?:return@mapNotNull null
                val id=item.optString("id")
                val name=item.optString("name").take(NamedTvPlaylist.NAME_LIMIT)
                val url=item.optString("url")
                if(NamedTvPlaylist.validId(id)&&name.isNotBlank()&&(url.isBlank()||web(url)))
                    NamedTvPlaylist(id,name,url) else null
            }.distinctBy{it.id}
        }.getOrDefault(emptyList())
        val chosen=if(isCustom)cfg.getString("named_playlist_id",null)?:
            (if(legacyUrl.isNotBlank())NamedTvPlaylist.LEGACY_URL else NamedTvPlaylist.LEGACY_FILE)
        else null
        val selected=named.firstOrNull{it.id==chosen}
        return LocalTvSettings(isCustom,selected?.url.orEmpty(),cfg.getString("epg","").orEmpty(),
            gridMode(),cfg.getInt("guide_days",3),cfg.getBoolean("guide_fallback",true),
            fork=isFork,namedPlaylists=named,selectedPlaylistId=selected?.id,
            guideSource=cfg.getInt("guide_choice",if(cfg.getString("epg","").isNullOrBlank())0 else 4)
                .coerceIn(0,GuideSourceOptions.options.lastIndex),
            extraGuideUrls=cfg.getString("epg_extra_urls","").orEmpty().lineSequence().filter{GuideHttpPolicy.checkedUri(it)!=null}
                .distinct().take(LanGuideInputs.EXTRA_COUNT).toList())
    }
    private fun playlistRefreshOption() =
        cfg.getInt("playlist_refresh_hours",PlaylistRefreshPolicy.DEFAULT)
            .takeIf{it in PlaylistRefreshPolicy.options}?:PlaylistRefreshPolicy.DEFAULT

    private fun tunePlaylistJob(s:LocalTvSettings=settingsValue()){
        runCatching{PlaylistBackgroundUpdate.configure(this,modeKey(s),playlistSourceUrl(s),s.custom,playlistRefreshOption())}
            .onFailure{android.util.Log.w("EvaTv","Playlist scheduling: "+it.javaClass.simpleName)}
    }

    private fun playlistSourceUrl(s:LocalTvSettings)=when{
        s.custom->s.playlistUrl.takeIf{it.isNotBlank()}
        s.fork->forkPlaylist
        else->builtIn
    }

    private fun persist(s:LocalTvSettings) {
        val catalog=org.json.JSONArray()
        s.namedPlaylists.forEach{
            catalog.put(org.json.JSONObject().put("id",it.id).put("name",it.name).put("url",it.url))
        }
        val edit=cfg.edit().putBoolean("custom",s.custom).putBoolean("playlist_fork",s.fork&&!s.custom)
            .putString("playlist",s.playlistUrl).putString("epg",s.epgUrl)
            .putString("named_playlists",catalog.toString()).putString("named_playlist_id",s.selectedPlaylistId)
        s.layoutGrid?.let { edit.putBoolean("grid_layout",it) }
        s.guideDays?.let { edit.putInt("guide_days",it) }
        s.guideFallback?.let { edit.putBoolean("guide_fallback",it) }
        s.guideSource?.let { edit.putInt("guide_choice",it) }
        edit.putString("epg_extra_urls",s.extraGuideUrls.joinToString("\n")).apply()
        tunePlaylistJob(s)
    }
    private fun launcherAppearance(){
        val oldIcon=cfg.getInt("launcher_icon",0).coerceIn(0,LauncherBrand.icons.lastIndex)
        val oldName=cfg.getInt("launcher_name",0).coerceIn(0,LauncherBrand.names.lastIndex)
        val content=vbox().apply{setPadding(px(18),px(6),px(18),px(8))}
        fun pick(label:String,choices:List<String>,initial:Int):Spinner {
            content.addView(text(label,14f,true))
            return remoteReadySpinner(label).apply {
                adapter=spinnerLabels(choices)
                setSelection(initial)
                content.addView(this,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=px(8)})
            }
        }
        val icon=pick("Значок",listOf("1 · Янтарный ТВ","6 · Архив","7 · Пиксельный ТВ","9 · Орбита"),oldIcon)
        val name=pick("Название в лаунчере",LauncherBrand.names,oldName)
        val previews=hrow()
        val square=ImageView(this).apply{scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Значок Android"}
        val banner=ImageView(this).apply{scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Плашка Android TV"}
        previews.addView(square,LinearLayout.LayoutParams(px(62),px(72)).apply{marginEnd=px(10)})
        previews.addView(banner,LinearLayout.LayoutParams(0,px(98),1f))
        content.addView(previews,LinearLayout.LayoutParams(-1,-2))
        fun showBrand(){
            val i=icon.selectedItemPosition.coerceAtLeast(0);val n=name.selectedItemPosition.coerceAtLeast(0)
            square.setImageResource(LauncherBrand.icons[i]);banner.setImageResource(LauncherBrand.banners[i][n])
        }
        val change=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long)=showBrand()
        }
        icon.onItemSelectedListener=change;name.onItemSelectedListener=change;showBrand()
        AlertDialog.Builder(this).setTitle("Значок и название").setView(content)
            .setNegativeButton("Назад",null)
            .setPositiveButton("Применить"){_,_->
                val i=icon.selectedItemPosition.coerceAtLeast(0);val n=name.selectedItemPosition.coerceAtLeast(0)
                if(i==oldIcon&&n==oldName)return@setPositiveButton
                if(LauncherBrand.switch(this,i,n)){
                    cfg.edit().putInt("launcher_icon",i).putInt("launcher_name",n).apply()
                    toast("Лаунчер обновит значок и название")
                }else toast("Не удалось изменить оформление в лаунчере",NoticeTone.ERROR)
            }.showWithRemote()
    }

    private data class SettingsViewport(val scrollY:Int,val focusTrail:List<Int>?,val footerFocus:Boolean,
        val expanded:SettingsSection?)

    private fun settings()=settings(null,returnToShelfFooter=false)

    private fun settings(restored:SettingsViewport?,returnToShelfFooter:Boolean) {
        val openedWithRemote=!usesTouch()||dispatchingScreenRemote&&controlMode()!=1
        coldLaunchProfile=null
        fullscreenOnLiveStart=false
        var old=settingsValue()
        val settings=vbox().apply { setPadding(px(14),px(8),px(14),px(12)) }
        var expandedSection=restored?.expanded
        data class SectionView(val header:Button,val body:LinearLayout)
        val sections=LinkedHashMap<SettingsSection,SectionView>()
        fun updateSections(){
            for((id,section) in sections){
                val open=expandedSection==id
                section.body.visibility=if(open)View.VISIBLE else View.GONE
                section.header.text=SettingsSections.header(id,open)
                section.header.contentDescription=id.label+if(open)", раскрыто" else ", свёрнуто"
            }
        }
        fun settingsCard(id:SettingsSection):LinearLayout {
            val outer=vbox().apply {
                background=glass(18,224)
                setPadding(px(7),px(6),px(7),px(6))
            }
            val body=vbox().apply { setPadding(px(5),px(5),px(5),px(3));visibility=View.GONE }
            val header=button(id.label){
                expandedSection=SettingsSections.toggle(expandedSection,id)
                updateSections()
                sections[id]?.header?.let{target->
                    // Closing the previous card can move the next header. Keep it on screen.
                    target.post {
                        target.requestRectangleOnScreen(android.graphics.Rect(0,0,target.width,target.height),true)
                    }
                }
            }.apply{
                gravity=Gravity.CENTER_VERTICAL or Gravity.START
                textSize=17f
                setTypeface(typeface,Typeface.BOLD)
                if(android.os.Build.VERSION.SDK_INT>=28)isAccessibilityHeading=true
            }
            outer.addView(header,LinearLayout.LayoutParams(-1,-2))
            outer.addView(body,LinearLayout.LayoutParams(-1,-2))
            sections[id]=SectionView(header,body)
            settings.addView(outer,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=px(7)})
            return body
        }
        fun focusRing(view:View) {
            view.foreground=StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_focused),frame(Color.TRANSPARENT,9,colors.accent))
                addState(intArrayOf(),android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            }
        }
        fun styleToggle(toggle:CompoundButton){
            toggle.minHeight=px(44)
            toggle.buttonTintList=android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),
                intArrayOf(colors.accent,subtle))
            focusRing(toggle)
        }
        data class SettingsRow(val order:Int,val divider:Boolean,val view:View)
        val cardRows=LinkedHashMap<LinearLayout,MutableList<SettingsRow>>()
        fun settingsRow(card:LinearLayout,order:Int,divider:Boolean=true,build:LinearLayout.()->Unit) {
            val row=vbox().apply{setPadding(0,px(4),0,px(4));build()}
            cardRows.getOrPut(card){ArrayList()}.add(SettingsRow(order,divider,row))
        }
        fun mountSettingsRows(){
            for((card,rows) in cardRows)rows.sortedBy{it.order}.forEachIndexed{i,row->
                if(i>0&&row.divider)card.addView(View(this).apply{setBackgroundColor(0x24ffffff)},
                    LinearLayout.LayoutParams(-1,px(1)).apply{marginStart=px(3);marginEnd=px(3)})
                card.addView(row.view,LinearLayout.LayoutParams(-1,-2))
            }
        }
        fun settingLabel(label:String)=text(label,14f,true).apply{
            setPadding(px(4),px(3),px(4),px(2))
        }
        fun settingSpinner(view:Spinner) {
            view.minimumHeight=px(44)
        }
        val playlistCard=settingsCard(SettingsSection.PLAYLISTS)
        val guideCard=settingsCard(SettingsSection.EPG)
        val playbackCard=settingsCard(SettingsSection.PLAYBACK)
        val appearanceCard=settingsCard(SettingsSection.INTERFACE)
        val controlCard=settingsCard(SettingsSection.CONTROL)
        val networkCard=settingsCard(SettingsSection.LAN)
        val backupCard=settingsCard(SettingsSection.BACKUP)
        val aboutCard=settingsCard(SettingsSection.ABOUT)
        val firstSetting=sections.getValue(SettingsSection.PLAYLISTS).header
        updateSections()
        settingsRow(appearanceCard,40){addView(button("Значок и название"){launcherAppearance()},LinearLayout.LayoutParams(-1,-2))}
        settingsRow(appearanceCard,45){addView(button("Панель плеера"){playbackPanelAppearance()},LinearLayout.LayoutParams(-1,-2))}
        val draftPlaylists=old.namedPlaylists.toMutableList()
        var persistSelectedPlaylist:(String)->Unit={}
        var syncPlaylistActions:()->Unit={}
        var persistGuideFields:(Boolean)->Unit={}
        val sourcePick=remoteReadySpinner("Источник каналов")
        fun sourceValue()=BuiltInPlaylists.sourceAt(sourcePick.selectedItemPosition)
            ?: draftPlaylists.getOrNull(sourcePick.selectedItemPosition-2)?.id ?: BuiltInPlaylists.MAIN
        fun updateSourceChoices(picked:String){
            sourcePick.adapter=spinnerLabels(BuiltInPlaylists.labels+draftPlaylists.map{it.name})
            sourcePick.setSelection(BuiltInPlaylists.position(picked).takeIf{it>=0}
                ?:draftPlaylists.indexOfFirst{it.id==picked}.let{if(it>=0)it+2 else 0})
        }
        updateSourceChoices(old.sourceId())
        settingSpinner(sourcePick)
        settingsRow(playlistCard,10){addView(settingLabel("Источник каналов"));addView(sourcePick)}
        val layoutToggle=remoteReadySpinner("Вид главного экрана").apply{
            adapter=spinnerLabels(listOf("Полки","Витрина"))
            setSelection(if(gridMode())1 else 0)
        }
        settingSpinner(layoutToggle)
        settingsRow(appearanceCard,10){
            addView(settingLabel("Вид главного экрана"))
            addView(layoutToggle)
        }
        val colourToggle=remoteReadySpinner("Цвет выделения").apply{
            adapter=spinnerLabels(TvColors.labels)
            setSelection(TvColors.choices.indexOf(paletteChoice(gridMode())).coerceAtLeast(0))
        }
        settingSpinner(colourToggle)
        settingsRow(appearanceCard,20){
            addView(settingLabel("Цвет выделения для этого вида"))
            addView(colourToggle)
        }
        fun selector(card:LinearLayout,order:Int,label:String,options:List<String>,selected:Int,divider:Boolean=true):Spinner {
            val control=remoteReadySpinner(label).apply {
                adapter=spinnerLabels(options)
                setSelection(selected.coerceIn(0,options.lastIndex))
            }
            settingSpinner(control)
            settingsRow(card,order,divider){
                addView(settingLabel(label))
                addView(control)
            }
            return control
        }
        val refreshOptions=PlaylistRefreshPolicy.options
        val refreshPick=selector(playlistCard,41,"Автообновление плейлиста",refreshOptions.map{when(it){
            PlaylistRefreshPolicy.EVERY_LAUNCH -> "При каждом запуске"
            PlaylistRefreshPolicy.OFF -> "Отключено"
            6,12 -> "Каждые $it ч"
            24 -> "Раз в день"
            else -> "Каждые ${it/24} дн."
        }},refreshOptions.indexOf(playlistRefreshOption()))
        val densityPick=selector(appearanceCard,30,"Размер карточек",listOf("Авто","Компактные","Крупные"),cardDensity())
        val favPref=CheckBox(this).apply{text="Показывать «Избранное»";isChecked=showFavorites()}
        val recentPref=CheckBox(this).apply{text="Показывать «Последние»";isChecked=showRecent()}
        styleToggle(favPref);styleToggle(recentPref)
        settingsRow(playlistCard,50){addView(favPref)}
        settingsRow(playlistCard,51,false){addView(recentPref)}
        val numbering=selector(playlistCard,60,"Номера каналов",listOf("Не показывать","Сквозные по плейлисту","С 1 в каждой категории"),numberMode())
        val compactNumberPref=CheckBox(this).apply{
            text="Пересчитывать номера при скрытии каналов"
            isChecked=compactNumbers()
        }
        styleToggle(compactNumberPref)
        settingsRow(playlistCard,61,false){addView(compactNumberPref)}
        val inputMode=selector(controlCard,50,"Управление",listOf("Авто","Тач","Пульт"),controlMode())
        val showScreenRemote=CheckBox(this).apply{
            text="Показывать экранный пульт"
            isChecked=cfg.getBoolean("show_screen_remote",controlMode()==2)
        }
        styleToggle(showScreenRemote)
        settingsRow(controlCard,51,false){addView(showScreenRemote)}
        val openFullscreen=CheckBox(this).apply{
            text="Открывать каналы сразу на весь экран"
            isChecked=fullscreenByDefault()
        }
        styleToggle(openFullscreen)
        settingsRow(playbackCard,20){addView(openFullscreen)}
        val minimizeInsteadOfExit=CheckBox(this).apply{
            text="Сворачивать вместо выхода"
            isChecked=cfg.getBoolean("minimize_instead_of_exit",false)
        }
        styleToggle(minimizeInsteadOfExit)
        settingsRow(controlCard,60){
            addView(minimizeInsteadOfExit)
            addView(text("По двойному «Назад» ставит эфир на паузу и оставляет «Телеву» в недавних.",13f,true))
        }
        fun styleField(view:EditText)=view.apply{
            background=dialogControlBackground()
            setTextColor(Color.WHITE)
            setHintTextColor(subtle)
            minHeight=px(44)
            setPaddingRelative(px(12),0,px(12),0)
        }
        val epg=styleField(EditText(this).apply{
            hint="URL телепрограммы XMLTV (необязательно)";setSingleLine(true);inputType=17;setText(old.epgUrl)
        })
        fun selectedPlaylist()=old.copy(namedPlaylists=draftPlaylists.toList()).withSource(sourceValue())
        fun selectedProfile()=startupProfile(selectedPlaylist())

        fun editNamed(current:NamedTvPlaylist?){
            if(current==null&&draftPlaylists.size>=NamedTvPlaylist.LIMIT){
                toast("Достигнут предел количества плейлистов",NoticeTone.WARNING)
                return
            }
            val content=vbox().apply{setPadding(px(15),px(4),px(15),px(8))}
            val name=styleField(EditText(this).apply{
                setSingleLine(true);hint="Название";filters=arrayOf(android.text.InputFilter.LengthFilter(NamedTvPlaylist.NAME_LIMIT))
                setText(current?.name.orEmpty())
            })
            val url=styleField(EditText(this).apply{
                setSingleLine(true);inputType=17;hint="Ссылка M3U или M3U8"
                filters=arrayOf(android.text.InputFilter.LengthFilter(4096))
                // Never echo a saved URL (which can contain a stream token).
            })
            content.addView(name,LinearLayout.LayoutParams(-1,-2))
            if(current?.imported!=true){
                if(current!=null)url.hint="Новая ссылка (пусто: оставить прежнюю)"
                content.addView(url,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(8)})
            }
            val problem=text("",13f).apply{
                setTextColor(0xFFFFAFB7.toInt())
                visibility=View.GONE
                setPadding(0,px(5),0,0)
            }
            content.addView(problem,LinearLayout.LayoutParams(-1,-2))
            fun invalid(input:EditText,message:String){
                problem.text=message
                problem.visibility=View.VISIBLE
                input.requestFocus()
            }
            val dlg=AlertDialog.Builder(this).setTitle(if(current==null)"Добавить плейлист" else "Изменить плейлист")
                .setView(content).setNegativeButton("Назад",null)
                .setPositiveButton("Готово",null).showWithRemote()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val label=name.text.toString().trim()
                val link=url.text.toString().trim().ifBlank{current?.url.orEmpty()}
                if(label.isBlank()){
                    invalid(name,"Введите название");return@setOnClickListener
                }
                if(current?.imported!=true&&!web(link)){
                    invalid(url,"Нужна ссылка HTTP или HTTPS");return@setOnClickListener
                }
                if(!link.isBlank()&&draftPlaylists.any{it.id!=current?.id&&it.url==link}){
                    invalid(url,"Этот плейлист уже добавлен");return@setOnClickListener
                }
                val value=NamedTvPlaylist(current?.id?:NamedTvPlaylist.newId(),label,link)
                val index=draftPlaylists.indexOfFirst{it.id==value.id}
                if(index<0)draftPlaylists.add(value)else draftPlaylists[index]=value
                updateSourceChoices(value.id)
                persistSelectedPlaylist(value.id)
                dlg.dismiss()
            }
        }
        val startupToggle=remoteReadySpinner("При запуске").apply{
            adapter=spinnerLabels(
                listOf("Открывать меню","Продолжать последний канал в эфире"))
        }
        fun readStartupChoice(){
            startupToggle.setSelection(if(cfg.getBoolean(startupOptionKey(selectedProfile()),true))1 else 0)
        }
        readStartupChoice()
        sourcePick.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                readStartupChoice()
                persistSelectedPlaylist(sourceValue())
                syncPlaylistActions()
            }
        }
        settingSpinner(startupToggle)
        settingsRow(playlistCard,40){
            addView(settingLabel("При запуске этого списка"))
            addView(startupToggle)
        }
        val rememberArchive=CheckBox(this).apply{
            text="Запоминать место в архиве"
            isChecked=archiveResumeEnabled()
        }
        styleToggle(rememberArchive)
        settingsRow(playbackCard,30){addView(rememberArchive)}
        val subtitles=CheckBox(this).apply{
            text="Субтитры"
            isChecked=subtitlesEnabled()
        }
        styleToggle(subtitles)
        settingsRow(playbackCard,40){addView(subtitles)}
        val afrToggle=CheckBox(this).apply{text="Авточастота кадров (AFR)";isChecked=afrEnabled()}
        styleToggle(afrToggle)
        settingsRow(playbackCard,50){
            addView(afrToggle)
            addView(settingLabel("Только полноэкранный просмотр. Подбирает совместимую частоту дисплея по устойчивой частоте кадров; при переключении возможен краткий чёрный экран. Если режим не поддерживается, ничего не меняется."))
        }
        val days=listOf(0,3,7)
        val spinner=remoteReadySpinner("Обновление телепрограммы").apply{
            adapter=spinnerLabels(listOf("Только вручную","Каждые 3 дня","Раз в неделю"))
            setSelection(days.indexOf(cfg.getInt("guide_days",3)).coerceAtLeast(0))
        }
        settingSpinner(spinner)
        settingsRow(guideCard,20){
            addView(settingLabel("Обновление большой телепрограммы"))
            addView(spinner)
        }
        val initialGuide=guideChoice(old)
        val guideModePick=selector(guideCard,10,"Источник телепрограммы",GuideSourceOptions.modeLabels,
            GuideSourceOptions.mode(initialGuide))
        val guidePick=remoteReadySpinner("Вариант источника")
        val guideVariantLabel=settingLabel("Вариант источника")
        settingSpinner(guidePick)
        val guideHelp=text("",13f,true).apply{maxLines=4;setPadding(0,px(4),0,px(4))}
        val useDownloadedGuide=CheckBox(this).apply{
            text="Дополнять из других загруженных телепрограмм"
            isChecked=old.guideFallback!=false
        }
        styleToggle(useDownloadedGuide)
        settingsRow(guideCard,30){addView(useDownloadedGuide)}
        val programmePreviewToggle=CheckBox(this).apply{
            text="Показывать передачи во время обработки"
            isChecked=guideProgrammePreviewEnabled()
        }
        styleToggle(programmePreviewToggle)
        settingsRow(guideCard,31){
            addView(programmePreviewToggle)
            addView(settingLabel("Срабатывает со следующего обновления телепрограммы. Выключение уменьшает нагрузку."))
        }
        val pasteGuide=button("Вставить ссылку"){
            val clip=getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            val value=clip?.takeIf{it.itemCount>0}?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if(value.isBlank())toast("Буфер обмена пуст")else{epg.setText(value);epg.requestFocus()}
        }
        val saveGuide=button("Сохранить источник"){persistGuideFields(true)}
        val guideActions=hrow().apply{
            addView(pasteGuide,LinearLayout.LayoutParams(0,-2,1f))
            addView(saveGuide,LinearLayout.LayoutParams(0,-2,1f))
        }
        val guideUrlLabel=settingLabel("Адрес XMLTV")
        settingsRow(guideCard,11,false){
            addView(guideVariantLabel)
            addView(guidePick)
            addView(guideHelp)
            addView(guideUrlLabel)
            addView(epg)
            addView(guideActions)
        }
        var shownGuide=-1
        var shownGuideMode=-1
        var configuringGuideControls=false
        var lastManual=if(initialGuide in GuideSourceOptions.manualIds)initialGuide
            else cfg.getInt("guide_last_manual",1).takeIf{it in GuideSourceOptions.manualIds}?:1
        var lastTeleva=if(initialGuide in GuideSourceOptions.televaIds)initialGuide
            else cfg.getInt("guide_last_televa",17).takeIf{it in GuideSourceOptions.televaIds}?:17
        fun showGuideChoice(choice:Int){
            if(shownGuide==choice)return
            shownGuide=choice
            val manual=GuideSourceOptions.mode(choice)==GuideSourceOptions.MANUAL_MODE
            guideHelp.text=GuideSourceOptions.options.getOrNull(choice)?.help.orEmpty()
            epg.visibility=if(manual)View.VISIBLE else View.GONE
            guideUrlLabel.visibility=epg.visibility
            guideActions.visibility=if(manual)View.VISIBLE else View.GONE
            epg.hint=if(choice==3)"Ссылка из плейлиста (или своя)" else "URL телепрограммы XMLTV"
            epg.setText(if(manual)GuideSourceOptions.editableUrl(choice,settingsValue().epgUrl)else "")
            epg.error=null
        }
        fun showGuideMode(mode:Int,preferred:Int){
            shownGuideMode=mode
            val ids=GuideSourceOptions.choices(mode)
            val selected=preferred.takeIf{it in ids}?:ids.first()
            configuringGuideControls=true
            try{
                guidePick.adapter=spinnerLabels(ids.map{GuideSourceOptions.labels[it]})
                guidePick.visibility=if(mode==GuideSourceOptions.AUTO_MODE)View.GONE else View.VISIBLE
                guideVariantLabel.visibility=guidePick.visibility
                guidePick.setSelection(ids.indexOf(selected))
                showGuideChoice(selected)
            }finally{configuringGuideControls=false}
        }
        showGuideMode(GuideSourceOptions.mode(initialGuide),initialGuide)
        guideModePick.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                if(configuringGuideControls||position!=guideModePick.selectedItemPosition||position==shownGuideMode)return
                showGuideMode(position,when(position){
                    GuideSourceOptions.AUTO_MODE->0
                    GuideSourceOptions.TELEVA_MODE->lastTeleva
                    else->lastManual
                })
                persistGuideFields(false)
            }
        }
        guidePick.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                if(configuringGuideControls||position!=guidePick.selectedItemPosition)return
                val choice=GuideSourceOptions.choices(shownGuideMode).getOrNull(position)?:return
                if(choice==shownGuide)return
                showGuideChoice(choice)
                persistGuideFields(false)
            }
        }

        val remoteScheme=remoteReadySpinner("Кнопки при просмотре").apply{
            adapter=spinnerLabels(
                listOf("A • каналы ↑↓, группы ←, программа →","B • каналы ←→, программа ↑, группы ↓","C • Стрелки выбирают кнопки, OK открывает панель"))
            setSelection(remoteMode())
        }
        settingsRow(controlCard,52){addView(text("Пульт в полноэкранном эфире",14f,true))
            settingSpinner(remoteScheme)
            addView(remoteScheme)
        }
        val reverseLiveVertical=CheckBox(this).apply{
            text="Поменять ↑ и ↓ местами при переключении каналов"
            isChecked=cfg.getBoolean("reverse_live_vertical",false)
            visibility=if(remoteMode()==0)View.VISIBLE else View.GONE
        }
        styleToggle(reverseLiveVertical)
        settingsRow(controlCard,53,false){addView(reverseLiveVertical)}
        remoteScheme.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                reverseLiveVertical.visibility=if(position==0)View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
        }
        val guideRestriction=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            visibility=View.GONE
            addView(text("Фоновая работа запрещена. Чтобы загрузка и сопоставление продолжались после «Домой», разрешите фоновую работу в настройках «Телевы».",13f,true).apply{
                setTextColor(0xFFFFC078.toInt())
            })
            addView(button("Настройки фоновой работы"){
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package",packageName,null)))
                }.onFailure { toast("Откройте настройки Android → Приложения → Телева → Батарея",NoticeTone.WARNING) }
            },LinearLayout.LayoutParams(-1,-2))
        }
        settingsRow(guideCard,25,false){addView(guideRestriction)}
        val progressLabel=text("Телепрограмма: ожидание",14f,true)
        val guideProgress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=100
            visibility=View.GONE
        }
        val guideDetails=text("Пока нет результатов по отдельным источникам.",13f,true).apply{
            setPadding(px(4),px(6),px(4),px(2));visibility=View.GONE
        }
        val guideDetailsAction=button("Подробности по источникам"){
            guideDetails.visibility=if(guideDetails.visibility==View.VISIBLE)View.GONE else View.VISIBLE
        }
        settingsRow(guideCard,26,false){
            addView(progressLabel)
            addView(guideProgress,LinearLayout.LayoutParams(-1,px(16)))
            addView(guideDetailsAction,LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(6)})
            addView(guideDetails)
        }
        fun mib(n:Long)=String.format(Locale.getDefault(),"%.1f МБ",n / (1024.0*1024))
        fun eta(n:Long)=if(n<60)"~${n} с" else "~${n/60} мин ${n%60} с"
        var updateGuideHeader:(GuideJobs.Progress?)->Unit={}
        fun renderGuideProgress(status:GuideJobs.Progress?) {
            updateGuideHeader(status)
            if(status==null) {
                guideProgress.visibility=View.GONE
                progressLabel.text="Телепрограмма: обновление не запущено"
                guideDetails.text="Пока нет результатов по отдельным источникам."
                return
            }
            val phase=status.phase
            val active=GuideUiPolicy.active(phase)
            val percentage=status.takeIf{it.total>0 && (phase==GuideJobs.Phase.DOWNLOAD||phase==GuideJobs.Phase.MATCH)}
                ?.let{(it.bytes*100L/it.total).toInt().coerceIn(0,99)}
            guideProgress.visibility=if(active)View.VISIBLE else View.GONE
            if(active) {
                val indeterminate=percentage==null
                if(guideProgress.isIndeterminate!=indeterminate)guideProgress.isIndeterminate=indeterminate
                if(percentage!=null)guideProgress.progress=percentage
            }
            val source=if(status.sources>1&&status.source>0)
                " • источник ${status.source} из ${status.sources}" else ""
            val percent=percentage?.let{" • $it%"}?:""
            val finished=status.finishedAt.takeIf{it>0}?.let {
                SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(Date(it))
            }.orEmpty()
            val ownLite=status.kinds.indexOf(GuideJobs.FeedKind.TELEVA_PRELOAD)
            val ownMain=status.kinds.indexOf(GuideJobs.FeedKind.TELEVA_SELECTED)
            val quickReady=ownLite>=0&&status.feeds.getOrNull(ownLite)==GuideJobs.FeedResult.UPDATED
            val mainReady=ownMain>=0&&status.feeds.getOrNull(ownMain)==GuideJobs.FeedResult.UPDATED
            val stage=if(active&&status.kinds.getOrNull(status.source-1)==GuideJobs.FeedKind.TELEVA_PRELOAD)
                " · быстрая программа Lite" else if(active&&quickReady) " · Lite уже доступна, выбранная загружается" else ""
            val headline=when(phase) {
                GuideJobs.Phase.PREPARING -> "Подготовка к обновлению"
                GuideJobs.Phase.QUEUED -> "Телепрограмма в очереди Android"
                GuideJobs.Phase.CONNECTING -> "Подключение к источнику"+source
                GuideJobs.Phase.NO_SOURCE -> if(guideChoice()==0&&isBuiltInMode(loadedMode))
                    "Авто: в плейлисте нет ссылки на общий XMLTV. Программа по отдельным каналам доступна при наличии источника."
                    else "Нет ссылки на телепрограмму · выберите источник или укажите URL"
                GuideJobs.Phase.DOWNLOAD -> "Скачивание"+source+"\n"+mib(status.bytes)+
                    (if(status.total>0)" из "+mib(status.total)else" (общий размер неизвестен)")+
                    percent+(status.etaSeconds?.let{" • "+eta(it)}?:"")
                GuideJobs.Phase.MATCH -> "Разбор и сопоставление каналов"+source+percent+
                    "\nНайдено передач: "+status.records
                GuideJobs.Phase.SAVING -> "Сохранение телепрограммы"+source
                GuideJobs.Phase.DONE -> (if(mainReady)"Выбранная программа Televa-EPG обновлена" else if(status.partial)"Телепрограмма обновлена частично" else "Телепрограмма обновлена")+(if(finished.isNotEmpty())": $finished" else "")
                GuideJobs.Phase.FAILED -> (if(quickReady&&!mainReady)"Lite доступна · выбранная программа не обновилась" else if(status.storageLimited)"Обновление отложено: место или лимит телепрограммы" else "Не удалось обновить телепрограмму")+
                    (if(finished.isNotEmpty())" ($finished)" else "")+
                    "\nПоследние загруженные данные сохранены, если они были."
            }
            val outcomes=status.feeds.mapIndexedNotNull{ index, state ->
                if(active&&state==GuideJobs.FeedResult.NOT_CHECKED)return@mapIndexedNotNull null
                val label="Источник "+(index+1)+(status.kinds.getOrNull(index)?.publicName?.let{" · $it"}.orEmpty())
                val detail=when(state){
                    GuideJobs.FeedResult.UPDATED -> "обновлён"
                    GuideJobs.FeedResult.KEPT_CACHE -> "не обновился, оставлена сохранённая программа"
                    GuideJobs.FeedResult.NO_MATCH -> "передачи для этих каналов не найдены"
                    GuideJobs.FeedResult.TIMEOUT -> "истёк сетевой тайм-аут"
                    GuideJobs.FeedResult.DEADLINE -> "истёк срок обновления; совместимый этап сохраняется, если он есть"
                    GuideJobs.FeedResult.DISK -> "недостаточно места для индекса"
                    GuideJobs.FeedResult.RECORD_LIMIT -> "превышен лимит передач"
                    GuideJobs.FeedResult.INCOMPLETE -> "скачивание прервалось, получен не весь файл"
                    GuideJobs.FeedResult.FAILED -> "не загрузился"
                    GuideJobs.FeedResult.RESPONSE -> "сервер отклонил загрузку или вернул неожиданный ответ"
                    GuideJobs.FeedResult.FORMAT -> "файл получен, но не удалось разобрать XMLTV"
                    GuideJobs.FeedResult.NETWORK -> "соединение оборвалось при загрузке"
                    GuideJobs.FeedResult.NOT_CHECKED -> "не проверен"
                }
                "$label: $detail"
            }
            progressLabel.text=headline+stage
            guideDetails.text=if(phase==GuideJobs.Phase.NO_SOURCE)"Общая загрузка не запускалась. Сохранённые данные не удалены." else if(outcomes.isEmpty())"Пока нет результатов по отдельным источникам." else outcomes.joinToString("\n")
        }
        fun addSettingsAction(card:LinearLayout,order:Int,label:String,divider:Boolean=true,action:()->Unit):Button{
            val control=button(label,action=action)
            settingsRow(card,order,divider){addView(control,LinearLayout.LayoutParams(-1,-2))}
            return control
        }
        val shell=ScrollView(this).apply{
            isFocusable=false
            overScrollMode=View.OVER_SCROLL_NEVER
            addView(settings)
        }
        val dlg=AlertDialog.Builder(this).setTitle("Настройки").setView(shell).setNegativeButton("Готово",null).create()
        settingsRow(playlistCard,65) {
            addView(settingLabel("Суффиксы для объединения каналов"))
            addView(text("Например: HD, orig. Укажите суффиксы через запятую. Они игнорируются только в конце названия; сдвиги по времени не объединяются.",13f,true))
            val field=EditText(this@MainActivity).apply {
                setText(channelMergeSuffixes().joinToString(", "))
                hint="HD, orig"
                contentDescription="Суффиксы для объединения каналов"
                setSingleLine(true)
                setTextColor(colors.text)
                setHintTextColor(subtle)
                filters=arrayOf(android.text.InputFilter.LengthFilter(160))
                minHeight=px(44)
                setPadding(px(8),0,px(8),0)
                background=glass(9,220)
                focusRing(this)
            }
            addView(field,LinearLayout.LayoutParams(-1,-2))
            addView(button("Применить суффиксы"){
                val raw=field.text.toString()
                val choice=IptvData.parseMergeSuffixes(raw)
                if(raw.isNotBlank()&&choice.isEmpty()){
                    toast("Введите суффиксы через запятую или очистите поле",NoticeTone.WARNING)
                }else if(choice!=channelMergeSuffixes()){
                    cfg.edit().putString("channel_merge_suffixes",choice.joinToString(",")).apply()
                    field.setText(choice.joinToString(", "))
                    refreshPlaylist(false,reparseCached=true)
                    toast("Правила объединения сохранены")
                }
            },LinearLayout.LayoutParams(-1,-2))
        }
        addSettingsAction(playlistCard,70,"Скрытые каналы"){showHiddenChannels()}
        val installedVersion=runCatching{packageManager.getPackageInfo(packageName,0).versionName}.getOrNull()
        settingsRow(aboutCard,10){addView(settingLabel("Телева · установленная версия "+(installedVersion?:"не определена")))}
        addSettingsAction(aboutCard,20,"Проверить обновления"){appUpdates.check()}
        addSettingsAction(playlistCard,20,"Добавить плейлист"){editNamed(null)}
        val editPlaylistAction=addSettingsAction(playlistCard,21,"Изменить выбранный плейлист",divider=false){
            val current=draftPlaylists.firstOrNull{it.id==sourceValue()}
            if(current!=null)editNamed(current)
            else toast("Сначала выберите свой плейлист",NoticeTone.WARNING)
        }
        val deletePlaylistAction=addSettingsAction(playlistCard,22,"Удалить свой плейлист",divider=false){
            val removable=draftPlaylists.toList()
            if(removable.isEmpty()){
                toast("Нет пользовательских плейлистов",NoticeTone.WARNING)
            }else AlertDialog.Builder(this).setTitle("Какой плейлист удалить?")
                .setAdapter(pickerRows(removable.map{it.name})){_,index->
                    val entry=removable[index]
                    val active=sourceValue()==entry.id
                    val message=if(active)
                        "«"+entry.name+"» будет удалён из приложения. Откроется стандартный список. Исходный файл не удаляется."
                    else "«"+entry.name+"» будет удалён из приложения. Исходный файл не удаляется."
                    AlertDialog.Builder(this).setTitle("Удалить плейлист?")
                        .setMessage(message).setNegativeButton("Отмена",null)
                        .setPositiveButton("Удалить"){_,_->
                            val next=selectedPlaylist().withoutPlaylist(entry.id)?:return@setPositiveButton
                            draftPlaylists.removeAll{it.id==entry.id}
                            updateSourceChoices(next.sourceId())
                            persistSelectedPlaylist(next.sourceId())
                            readStartupChoice()
                        }.showWithRemote()
                }.setNegativeButton("Отмена",null).showWithRemote()
        }
        syncPlaylistActions={
            val ownPlaylist=draftPlaylists.any{it.id==sourceValue()}
            for(action in listOf(editPlaylistAction,deletePlaylistAction)){
                action.isEnabled=ownPlaylist
                (action.parent as? View)?.visibility=if(ownPlaylist)View.VISIBLE else View.GONE
            }
        }
        syncPlaylistActions()
        addSettingsAction(playlistCard,23,"Импортировать M3U с устройства"){
            dlg.dismiss()
            val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
            startActivityForResult(intent,401)
        }
        var enterLan:()->Unit={}
        settingsRow(networkCard,10){addView(settingLabel("Откройте QR-код или адрес с PIN на устройстве в той же доверенной сети."))}
        addSettingsAction(networkCard,20,"Открыть настройки по локальной сети"){enterLan()}
        addSettingsAction(playlistCard,24,"Обновить список сейчас"){
            if(vpnActive()){
                AlertDialog.Builder(this).setTitle("Подключён VPN")
                    .setMessage("Отключите VPN и снова нажмите «Обновить список сейчас».")
                    .setPositiveButton("Понятно",null).showWithRemote()
            }else{dlg.dismiss();refreshPlaylist(true)}
        }
        if(GuideJobs.isLocalGuide(applicationContext,modeKey(settingsValue())))
            settingsRow(guideCard,39){addView(settingLabel("Локальная телепрограмма сохранена. Если настроен онлайн-источник, программа обновится как обычно; при ошибке локальные данные останутся."))}
        addSettingsAction(backupCard,10,"Сохранить настройки и плейлисты"){dlg.dismiss();transferPicker(402,true,"Televa-settings.tbackup")}
        addSettingsAction(backupCard,20,"Восстановить настройки и плейлисты"){dlg.dismiss();transferPicker(403,false,"")}
        settingsRow(backupCard,5){addView(settingLabel("Зашифрованный архив: настройки, избранное, свои M3U и сохранённые ссылки. Пароль вводится только здесь."))}
        addSettingsAction(guideCard,42,"Экспорт EPG"){dlg.dismiss();transferPicker(404,true,"Televa-guide.tepg")}
        addSettingsAction(guideCard,43,"Импорт EPG"){dlg.dismiss();transferPicker(405,false,"")}
        settingsRow(guideCard,41){addView(settingLabel("Поддерживаются снимок Televa (.tepg), XMLTV (.xml и .xml.gz). Формат определяется по содержимому файла. Перед импортом выберите нужный плейлист."))}
        addSettingsAction(guideCard,24,"Обновить телепрограмму сейчас"){
            persistGuideFields(false)
            if(!configureGuide(true)){
                val ready=loadedMode.isNotBlank()&&loadedMode==modeKey(settingsValue())
                val message=if(!ready)"Сначала дождитесь загрузки списка каналов"
                    else if(guideChoice()==0&&isBuiltInMode(loadedMode))"Авто: нет общего XMLTV в плейлисте; программа по каналам доступна отдельно"
                    else "Нет сохранённых источников телепрограммы"
                toast(message,NoticeTone.WARNING)
            }
            // Publish the actual preparation (or existing queue/download/no-source state) immediately.
            renderGuideProgress(GuideJobs.progress(applicationContext,loadedMode.ifBlank{modeKey(settingsValue())}))
        }
        lateinit var availabilityButton:Button
        availabilityButton=button("Проверить доступность EPG"){
            if(guideProbeWorker.isShutdown)return@button
            val current=settingsValue()
            val address=epg.text.toString().trim()
            val liveMetadata=if(loadedMode==modeKey(current))guideUrls.toList() else emptyList()
            val localSnapshots=current.namedPlaylists.map { source ->
                val localMode=modeKey(current.withSource(source.id))
                val name=if(localMode=="imported"||localMode.startsWith("imported-"))"$localMode.m3u"
                    else "playlist-$localMode.m3u"
                File(filesDir,name) to source.url.takeIf(String::isNotBlank)
            }
            availabilityButton.isEnabled=false
            guideProbeWorker.execute{
                val local=localSnapshots.map{(file,base)->
                    runCatching{
                        synchronized(playlistStorageLock){
                            val backup=File(file.path+".bak")
                            val readable=if(backup.isFile)backup else file
                            if(!readable.isFile)emptyList()
                            else readable.inputStream().buffered().use{GuideProbePlan.localHeader(it,base)}
                        }
                    }.getOrDefault(emptyList())
                }
                val targets=GuideProbePlan.targets(address,liveMetadata,local,current.extraGuideUrls,GuideSourceOptions.mode(guideChoice(current))==GuideSourceOptions.TELEVA_MODE)
                main.post{
                    if(!dlg.isShowing||isDestroyed)return@post
                    availabilityButton.isEnabled=true
                    showGuideAvailability(targets)
                }
            }
        }
        settingsRow(guideCard,27,false){
            addView(availabilityButton)
            addView(text("Проверяет до 1 МБ с каждого встроенного и сохранённого источника, ничего не сохраняя. Для полной загрузки нажмите «Обновить телепрограмму сейчас».",13f,true))
        }
        fun viewport():SettingsViewport{
            val focused=dlg.currentFocus
            var node=focused
            val trail=ArrayList<Int>()
            while(node!=null&&node!==settings){
                val parent=node.parent as? ViewGroup?:break
                trail.add(parent.indexOfChild(node))
                node=parent
            }
            return SettingsViewport(shell.scrollY,trail.asReversed().takeIf{node===settings},
                focused===dlg.getButton(AlertDialog.BUTTON_NEGATIVE),expandedSection)
        }
        enterLan={
            val saved=viewport()
            dlg.dismiss()
            startLan{settings(saved,returnToShelfFooter)}
        }
        mountSettingsRows()
        dlg.show()
        dlg.styleTelevaDialog()
        val footer=dlg.getButton(AlertDialog.BUTTON_NEGATIVE)
        // Existing Done button remains the sole focusable control in its panel.
        // Use the flexible blank space beside it; on narrow/stacked layouts the
        // same nonfocusable label can use two lines instead of pushing Done away.
        val footerBar=footer?.parent as? LinearLayout
        if(footerBar!=null){
            val spacer=(0 until footerBar.childCount).map(footerBar::getChildAt).firstOrNull{
                it !is Button&&(it.layoutParams as? LinearLayout.LayoutParams)?.weight?.let{w->w>0f}==true
            }
            val spacerVisibility=spacer?.visibility
            val badge=text("",12f,true).apply{
                isFocusable=false;isClickable=false;isFocusableInTouchMode=false
                gravity=Gravity.END or Gravity.CENTER_VERTICAL
                maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                minimumWidth=0;visibility=View.GONE
                setPadding(px(4),px(2),px(8),px(2))
            }
            footerBar.addView(badge,LinearLayout.LayoutParams(0,-2,1f))
            var stacked=false
            updateGuideHeader={status->
                val vertical=footerBar.orientation==LinearLayout.VERTICAL
                if(vertical!=stacked){
                    stacked=vertical
                    badge.layoutParams=if(vertical)LinearLayout.LayoutParams(-1,-2)else LinearLayout.LayoutParams(0,-2,1f)
                }
                val compact=footerBar.width>0&&footerBar.width<px(370)
                val label=GuideHeaderStatus.label(status,compact)
                val active=label!=null
                val desired=if(active)View.VISIBLE else View.GONE
                if(badge.visibility!=desired)badge.visibility=desired
                if(spacer!=null&&spacerVisibility!=null){
                    val wanted=if(active&&!vertical)View.GONE else spacerVisibility
                    if(spacer.visibility!=wanted)spacer.visibility=wanted
                }
                if(active&&badge.text.toString()!=label){
                    badge.text=label
                    badge.contentDescription=GuideHeaderStatus.label(status,false)
                }
            }
        }
        // AlertDialog may give its default button focus before the custom body is laid out.
        // Set the starting row explicitly rather than trusting that currentFocus is null.
        fun focusSetting(target:View){
            if(target.requestFocusFromTouch()||target.requestFocus()){
                if(target!==footer)target.requestRectangleOnScreen(android.graphics.Rect(0,0,target.width,target.height),true)
            }
        }
        fun orderedSettings():List<View> = buildList {
            fun visit(view:View){
                if(!view.isShown||!view.isEnabled)return
                if(view.isFocusable&&(view is Button||view is Spinner||view is EditText||view is SeekBar)) add(view)
                else if(view is ViewGroup)for(i in 0 until view.childCount)visit(view.getChildAt(i))
            }
            visit(settings)
            footer?.takeIf{it.isShown&&it.isEnabled}?.let(::add)
        }
        dlg.setOnKeyListener{_,code,event->
            if(event.action!=KeyEvent.ACTION_DOWN||controlMode()==1||
                code!=KeyEvent.KEYCODE_DPAD_DOWN&&code!=KeyEvent.KEYCODE_DPAD_UP)return@setOnKeyListener false
            val focused=dlg.currentFocus
            if(focused is EditText&&Build.VERSION.SDK_INT>=30&&
                focused.rootWindowInsets?.isVisible(WindowInsets.Type.ime())==true)return@setOnKeyListener false
            lastTouch=false
            val ordered=orderedSettings()
            val index=ordered.indexOf(focused)
            if(index<0){
                val first=ordered.firstOrNull()?:return@setOnKeyListener false
                focusSetting(first)
                return@setOnKeyListener true
            }
            // Holding Down ends on the last setting; a separate Down reaches Done.
            val next=SettingsSections.nextFocus(index,ordered.size,code==KeyEvent.KEYCODE_DPAD_DOWN,
                event.repeatCount,ordered.lastOrNull()===footer)
            ordered.getOrNull(next)?.let(::focusSetting)
            true
        }
        settingsDialog=dlg
        shell.post{
            if(!dlg.isShowing)return@post
            if(restored!=null){
                if(openedWithRemote){
                    val saved=if(restored.footerFocus)footer
                    else restored.focusTrail?.fold(settings as View?){ parent,index ->
                        (parent as? ViewGroup)?.getChildAt(index)
                    }
                    focusSetting(saved?.takeIf{it.isShown&&it.isEnabled&&it.isFocusable}
                        ?:expandedSection?.let{sections[it]?.header}?:firstSetting)
                }
                shell.scrollTo(0,restored.scrollY)
            }else if(openedWithRemote){
                shell.scrollTo(0,0)
                focusSetting(firstSetting)
            }
            syncPhoneRemote()
        }
        val progressTick=object:Runnable {
            private var nextRestrictionCheck=0L
            override fun run() {
                if(!dlg.isShowing||isDestroyed)return
                val elapsed=android.os.SystemClock.elapsedRealtime()
                if(dlg.window?.decorView?.hasWindowFocus()==true&&elapsed>=nextRestrictionCheck){
                    nextRestrictionCheck=elapsed+1_500L
                    val restricted=android.os.Build.VERSION.SDK_INT>=28&&runCatching {
                        getSystemService(android.app.ActivityManager::class.java)?.isBackgroundRestricted==true
                    }.getOrDefault(false)
                    val visibility=if(restricted)View.VISIBLE else View.GONE
                    if(guideRestriction.visibility!=visibility)guideRestriction.visibility=visibility
                }
                val key=loadedMode.ifBlank{modeKey(old)}
                renderGuideProgress(GuideJobs.progress(applicationContext,key))
                main.postDelayed(this,450L)
            }
        }
        var rebuilding=false
        dlg.setOnDismissListener {
            if(!rebuilding)persistGuideFields(false)
            if(settingsDialog===dlg)settingsDialog=null
            main.post{syncPhoneRemote()}
            main.removeCallbacks(progressTick)
            if(!usesTouch())screen.post{
                if(settingsDialog?.isShowing!=true){
                    if(returnToShelfFooter&&grid==null)focusShelfSettings()
                    else if(currentFocus==null)grid?.focusFirst()
                }
            }
        }
        progressTick.run()
        fun redrawSetting() {
            clearChannelNumber()
            redraw()
        }
        fun watchPicker(view:Spinner, action:(Int)->Unit){
            view.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onNothingSelected(parent:AdapterView<*>?)=Unit
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long)=action(position)
            }
        }
        fun watchBool(view:CheckBox, key:String, fallback:Boolean,onChanged:()->Unit={}){
            view.setOnCheckedChangeListener{ _,checked ->
                if(cfg.getBoolean(key,fallback)!=checked){
                    cfg.edit().putBoolean(key,checked).apply()
                    onChanged()
                }
            }
        }
        fun watchInt(view:Spinner,key:String,current:()->Int,onChanged:(Int)->Unit={}){
            watchPicker(view){value->
                if(value>=0&&current()!=value){
                    cfg.edit().putInt(key,value).apply()
                    onChanged(value)
                }
            }
        }
        fun refreshAppearance(){
            val saved=viewport()
            val category=grid?.currentCategoryKey()
            rebuilding=true
            dlg.dismiss()
            video.player=null;makeScreen();video.player=player
            if(category!=null)grid?.restoreCategory(category)
            redraw()
            settings(saved,returnToShelfFooter)
        }
        watchPicker(refreshPick){ pos ->
            val choice=refreshOptions.getOrNull(pos)?:return@watchPicker
            if(playlistRefreshOption()!=choice){
                cfg.edit().putInt("playlist_refresh_hours",choice).apply()
                tunePlaylistJob()
            }
        }
        watchPicker(layoutToggle){ pos ->
            if(!rebuilding&&gridMode()!=(pos==1)){
                cfg.edit().putBoolean("grid_layout",pos==1).apply()
                refreshAppearance()
            }
        }
        watchPicker(colourToggle){ pos ->
            val choice=TvColors.choices.getOrNull(pos)
            if(!rebuilding&&choice!=null&&choice!=paletteChoice(gridMode())){
                cfg.edit().putString(if(gridMode())"palette_grid" else "palette_shelves",choice).apply()
                refreshAppearance()
            }
        }
        watchInt(densityPick,"card_density",::cardDensity){density ->
            grid?.setCardDensity(density)
            redrawSetting()
        }
        watchBool(favPref,"show_favorites",true,::redrawSetting)
        watchBool(recentPref,"show_recent",true,::redrawSetting)
        watchInt(numbering,"numbers",::numberMode){redrawSetting()}
        watchBool(compactNumberPref,"compact_channel_numbers",true,::redrawSetting)
        watchInt(inputMode,"control_mode",::controlMode){syncPhoneRemote()}
        watchBool(showScreenRemote,"show_screen_remote",controlMode()==2){syncPhoneRemote()}
        watchBool(openFullscreen,"channel_fullscreen",false)
        watchBool(minimizeInsteadOfExit,"minimize_instead_of_exit",false)
        watchBool(rememberArchive,"archive_resume",archiveResumeEnabled())
        watchBool(subtitles,"subtitles_enabled",SubtitlePreference.DEFAULT_ENABLED){applySubtitlePreference()}
        watchBool(afrToggle,AfrPreference.KEY,AfrPreference.DEFAULT){afrController.refresh(gotFrame)}
        watchBool(programmePreviewToggle,GuideProgrammePreviewPreference.KEY,GuideProgrammePreviewPreference.DEFAULT_ENABLED){
            lastGuideProgrammePreview=0L
            refreshNowNext?.invoke()
            if(!playerFullscreen){grid?.refreshVisibleGuideMetadata()?:refreshVisibleShelfLogos(shelves)}
        }
        watchBool(reverseLiveVertical,"reverse_live_vertical",false)
        watchPicker(remoteScheme){ position->
            reverseLiveVertical.visibility=if(position==0)View.VISIBLE else View.GONE
            if(position!=remoteMode())cfg.edit().putInt("remote_scheme",position).apply()
        }
        persistSelectedPlaylist={ source ->
            val current=settingsValue()
            val selected=current.copy(namedPlaylists=draftPlaylists.toList()).withSource(source)
            if(selected!=current){
                persist(selected)
                old=settingsValue()
                if(modeKey(current)!=modeKey(selected))refreshPlaylist(false)
            }
        }
        watchPicker(startupToggle){ position ->
            val selected=selectedProfile()
            val resume=position==1
            if(position>=0&&cfg.getBoolean(startupOptionKey(selected),true)!=resume)
                cfg.edit().putBoolean(startupOptionKey(selected),resume).apply()
        }
        persistGuideFields={ warn ->
            val current=settingsValue()
            val selected=GuideSourceOptions.selection(shownGuide,epg.text.toString(),current.epgUrl)
            if(selected!=null){
                epg.error=null
                val mode=GuideSourceOptions.mode(selected.choice)
                val option=guideChoice(current)
                val editor=cfg.edit()
                if(mode==GuideSourceOptions.MANUAL_MODE){lastManual=selected.choice;editor.putInt("guide_last_manual",lastManual)}
                if(mode==GuideSourceOptions.TELEVA_MODE){lastTeleva=selected.choice;editor.putInt("guide_last_televa",lastTeleva)}
                if(option!=selected.choice||current.epgUrl!=selected.customUrl){
                    editor.putInt("guide_choice",selected.choice).putString("epg",selected.customUrl).apply()
                    // Cancel the former feed's in-flight epoch immediately on own-source changes.
                    if(mode==GuideSourceOptions.TELEVA_MODE||GuideSourceOptions.mode(option)==GuideSourceOptions.TELEVA_MODE)
                        GuideJobs.suspendForPlaceholder(applicationContext)
                    configureGuide(false,queueInitial=mode==GuideSourceOptions.TELEVA_MODE)
                }else editor.apply()
                if(selected.choice!=shownGuide)showGuideMode(mode,selected.choice)
                if(warn)toast("Источник сохранён")
            }else if(warn)epg.error="Нужна ссылка HTTP или HTTPS"
        }
        epg.onFocusChangeListener=View.OnFocusChangeListener{ _,hasFocus->
            if(!hasFocus&&dlg.isShowing&&!rebuilding)persistGuideFields(false)
        }
        epg.setOnEditorActionListener{ _,action,event ->
            val done=action==android.view.inputmethod.EditorInfo.IME_ACTION_DONE || action==android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                event?.let{it.action==KeyEvent.ACTION_UP&&it.keyCode==KeyEvent.KEYCODE_ENTER}==true
            if(done)persistGuideFields(true)
            done
        }
        epg.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        watchBool(useDownloadedGuide,"guide_fallback",true,::redrawSetting)
        watchPicker(spinner){ position ->
            val value=days.getOrNull(position)
            if(value!=null&&value!=cfg.getInt("guide_days",3)){
                cfg.edit().putInt("guide_days",value).apply()
                configureGuide(false,queueInitial=false)
            }
        }
    }
    private fun vpnActive():Boolean {
        val cm=getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
    }

    private val expireLan=Runnable { stopLan() }
    private fun startLan(onReturn:(()->Unit)?=null){
        if(portal!=null)stopLan()
        val manager=getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val ip=manager.allNetworks.asSequence().filter { n ->
            manager.getNetworkCapabilities(n)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            }==true
        }.flatMap { n -> manager.getLinkProperties(n)?.linkAddresses.orEmpty().asSequence() }
          .map { it.address }.filterIsInstance<Inet4Address>().firstOrNull{it.isSiteLocalAddress}
        if(ip==null){toast("Подключите устройство к Wi‑Fi или Ethernet",NoticeTone.WARNING);onReturn?.invoke();return}
        val server=LanPanel(::settingsValue){ updated ->
            // Persist before replying so the next web GET/POST sees this saved revision.
            val before=settingsValue()
            val layoutChanged=updated.layoutGrid!=before.layoutGrid
            val epgChanged=updated.epgUrl!=before.epgUrl||updated.guideSource!=before.guideSource||
                updated.extraGuideUrls!=before.extraGuideUrls
            val playlistChanged=modeKey(updated)!=modeKey(before)
            persist(updated)
            main.post {
                if(!isDestroyed) {
                    if(layoutChanged&&!playerFullscreen) { video.player=null; makeScreen(); video.player=player; redraw() }
                    if(playlistChanged)refreshPlaylist(true) else if(epgChanged||updated.guideDays!=before.guideDays)configureGuide(epgChanged)
                    if (updated.guideFallback!=before.guideFallback && !playerFullscreen && !layoutChanged) redraw()
                }
            }
        }.apply { timeSource=android.os.SystemClock::elapsedRealtimeNanos }
        val session=runCatching{server.start(ip)}.getOrElse{server.close();toast("Не удалось открыть настройки в локальной сети",NoticeTone.ERROR);onReturn?.invoke();return}
        portal=server
        main.postDelayed(expireLan,600_000L)
        val wide=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
        val qrDp=if(wide)164 else 176
        val qrSize=px(qrDp)
        // The QR transports only the LAN URL; the PIN remains a separately visible credential.
        val qrBitmap=runCatching{
            val bits=LanQr.encode(session.url,qrSize)
            val pixels=IntArray(bits.width*bits.height){at->
                if(bits[at%bits.width,at/bits.width])Color.BLACK else Color.WHITE
            }
            android.graphics.Bitmap.createBitmap(pixels,bits.width,bits.height,android.graphics.Bitmap.Config.ARGB_8888)
        }.getOrNull()
        val access=vbox().apply{
            addView(text(if(qrBitmap!=null)"Наведите камеру или откройте адрес вручную." else
                "Откройте адрес в браузере другого устройства.",15f))
            addView(text(session.url,16f).apply{
                setTypeface(Typeface.MONOSPACE)
                setPadding(0,px(5),0,px(6))
            })
            addView(text("PIN: "+session.pin,21f).apply{setTypeface(typeface,Typeface.BOLD)})
            addView(text("Оба устройства должны быть в одной доверенной сети. Доступ до 10 минут. Закройте окно, чтобы отключить.",13f,true).apply{
                setPadding(0,px(8),0,0)
            })
        }
        val qrColumn=LinearLayout(this).apply{
            orientation=if(wide)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity=if(wide)Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            setPadding(px(18),px(6),px(18),px(10))
            qrBitmap?.let{bitmap->
                val image=ImageView(this@MainActivity).apply{
                    contentDescription="QR-код адреса настроек"
                    scaleType=ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bitmap)
                    (drawable as? android.graphics.drawable.BitmapDrawable)?.setFilterBitmap(false)
                    isFocusable=false
                }
                addView(image,LinearLayout.LayoutParams(qrSize,qrSize).apply{
                    if(wide)marginEnd=px(14) else bottomMargin=px(10)
                })
            }
            addView(access,if(wide&&qrBitmap!=null)LinearLayout.LayoutParams(0,-2,1f)
                else LinearLayout.LayoutParams(-1,-2))
        }
        val content=ScrollView(this).apply{addView(qrColumn)}
        portalDialog=AlertDialog.Builder(this).setTitle("Настройки из локальной сети")
            .setView(content)
            .setPositiveButton("Отключить",null).create().also { dialog ->
                dialog.setOnDismissListener {
                    if(portal===server){portal=null;server.close();main.removeCallbacks(expireLan)}
                    if(portalDialog===dialog)portalDialog=null
                    main.post{
                        if(!isDestroyed&&!isFinishing)onReturn?.invoke()
                        syncPhoneRemote()
                    }
                }
                dialog.show();dialog.styleTelevaDialog();main.post{syncPhoneRemote()}
            }
    }
    private fun stopLan(){
        main.removeCallbacks(expireLan)
        val srv=portal;portal=null;srv?.close();val d=portalDialog;portalDialog=null;d?.dismiss()
    }

    @Deprecated("Needed for document picker on this platform")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==TelevaUpdater.REQUEST_UNKNOWN_SOURCE){appUpdates.permissionReturned();return}
        if(resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        if(requestCode in 402..405){
            if(uri.scheme!="content"){toast("Файл должен быть передан через безопасный выбор или «Поделиться»",NoticeTone.ERROR);return}
            handleTransferResult(requestCode,uri);return
        }
        if(requestCode!=401)return
        note.text="Читаю плейлист…"
        worker.execute{
            val ok=runCatching{
                val body=contentResolver.openInputStream(uri)?.use{readText(it)}?:error("file")
                require(IptvData.parsePlaylist(body).channels.isNotEmpty())
                val fallback="Импортированный M3U"
                val title=runCatching{
                    contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)
                        ?.use{if(it.moveToFirst())it.getString(0) else null}
                }.getOrNull()?.trim()?.take(NamedTvPlaylist.NAME_LIMIT)?.takeIf{it.isNotBlank()}?:fallback
                val entry=NamedTvPlaylist(NamedTvPlaylist.newId(),title,"")
                if(settingsValue().namedPlaylists.size>=NamedTvPlaylist.LIMIT)error("catalog full")
                writePrivate(File(filesDir,"imported-"+entry.id+".m3u"),body)
                entry
            }.getOrNull()
            main.post{
                if(isDestroyed)return@post
                val old=settingsValue()
                if(ok!=null&&old.namedPlaylists.size<NamedTvPlaylist.LIMIT){
                    persist(old.copy(namedPlaylists=old.namedPlaylists+ok).withSource(ok.id))
                    refreshPlaylist(false)
                }else toast(if(old.namedPlaylists.size>=NamedTvPlaylist.LIMIT)"Достигнут предел количества плейлистов"
                    else "Файл не распознан как список каналов",NoticeTone.ERROR)
            }
        }
    }

    private fun transferPicker(code:Int,create:Boolean,name:String){
        if(transferBusy){toast("Дождитесь завершения переноса",NoticeTone.WARNING);return}
        val folder=LocalTransferStore.destination(applicationContext)
        val choices=if(create)arrayOf("Системный выбор файла","Сохранить в $folder")
            else arrayOf("Системный выбор файла","Другой файловый менеджер","Сохранённые Телевой файлы")
        fun localExport(){
            val warning=if(Build.VERSION.SDK_INT<29)"\nНа старом Android это папка приложения; при его удалении файлы могут исчезнуть." else ""
            AlertDialog.Builder(this).setTitle("Сохранить в папку Телевы")
                .setMessage("Папка: $folder$warning")
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Продолжить"){_,_->handleTransfer(code,null){write->LocalTransferStore.save(applicationContext,code,write)}}
                .showWithRemote()
        }
        fun fileManager(){
            val intent=Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try{startActivityForResult(intent,code)}
            catch(_:Exception){showOwnTransferFiles(code)}
        }
        fun system(){
            val intent=Intent(if(create)Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
                .setType(if(create)"application/octet-stream" else "*/*").addCategory(Intent.CATEGORY_OPENABLE)
            if(create)intent.putExtra(Intent.EXTRA_TITLE,name)
            try{startActivityForResult(intent,code)}
            catch(_:android.content.ActivityNotFoundException){if(create)localExport()else fileManager()}
            catch(_:SecurityException){if(create)localExport()else fileManager()}
        }
        AlertDialog.Builder(this).setTitle(if(create)"Куда сохранить файл?" else "Откуда открыть файл?")
            .setItems(choices){_,index->
                if(index==0)system()
                else if(create)localExport()
                else if(index==1)fileManager()
                else showOwnTransferFiles(code)
            }.setNegativeButton("Отмена",null).showWithRemote()
    }

    private fun showOwnTransferFiles(code:Int){
        transferWork("Ищу сохранённые файлы",{LocalTransferStore.list(applicationContext,code)}){result->
            val files=result.getOrDefault(emptyList())
            if(files.isEmpty()){
                AlertDialog.Builder(this).setTitle("Сохранённых файлов пока нет")
                    .setMessage("Выберите файл через системный или другой файловый менеджер. Если выбора файлов нет, в файловом менеджере нажмите «Открыть с помощью» или «Поделиться» → Импорт в Телеву.")
                    .setPositiveButton("Понятно",null).showWithRemote()
            }else AlertDialog.Builder(this).setTitle("Сохранённые Телевой файлы")
                .setItems(files.map{it.name}.toTypedArray()){_,index->
                    val saved=files.getOrNull(index)?:return@setItems
                    handleTransfer(code,{LocalTransferStore.open(applicationContext,saved,code)},null)
                }.setNegativeButton("Отмена",null).showWithRemote()
        }
    }

    private fun offerIncomingTransfer(incoming:Intent?){
        if(incoming?.action!=TransferImportActivity.ACTION_IMPORT)return
        val uri=incoming.data
        val granted=incoming.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION!=0
        incoming.action=null;incoming.data=null
        if(uri?.scheme!="content"||!granted||transferBusy){
            toast("Файл не открыт. Повторите через «Поделиться» после завершения переноса.",NoticeTone.WARNING);return
        }
        AlertDialog.Builder(this).setTitle("Открыть файл в Телеве?")
            .setMessage("Файл передан выбранным вами приложением. Сначала проверю формат. Настройки не заменяются без подтверждения, зашифрованный архив потребует пароль.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Проверить"){_,_->
                val source={contentResolver.openInputStream(uri)?:error("Cannot open input")}
                transferWork("Проверяю тип файла",{source().buffered().use{IncomingTransferKind.detect(it)}}){result->
                    val code=result.getOrNull()
                    if(code==null)toast("Неизвестный или повреждённый формат файла",NoticeTone.ERROR)
                    else if(code==405&&(loadedMode.isBlank()||loadedMode!=modeKey(settingsValue())))
                        toast("Сначала выберите и загрузите нужный плейлист, затем откройте файл ещё раз",NoticeTone.WARNING)
                    else handleTransfer(code,source,null)
                }
            }.showWithRemote()
    }

    /** Password entered locally. A short nonempty password is permitted after explicit warning. */
    private fun transferPassword(create:Boolean,action:(CharArray)->Unit){
        val shell=vbox()
        fun field(hint:String)=EditText(this).apply{
            this.hint=hint;inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters=arrayOf(android.text.InputFilter.LengthFilter(1024));isSingleLine=true
            shell.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        val password=field("Пароль")
        val repeat=if(create)field("Повторите пароль")else null
        shell.addView(text("Лучше длинный пароль. Без него зашифрованный архив невозможно восстановить.",13f,true))
        val dlg=AlertDialog.Builder(this).setTitle(if(create)"Защита архива" else "Пароль архива").setView(shell)
            .setNegativeButton("Отмена",null).setPositiveButton("Продолжить",null).create()
        dlg.show();dlg.styleTelevaDialog()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val chars=CharArray(password.text.length){password.text[it]}
            if(chars.isEmpty()){password.error="Введите пароль";return@setOnClickListener}
            if(repeat!=null&&(repeat.text.length!=chars.size||chars.indices.any{repeat.text[it]!=chars[it]})){
                chars.fill('\u0000');repeat.error="Пароли не совпадают";return@setOnClickListener
            }
            password.text.clear();repeat?.text?.clear();dlg.dismiss()
            if(create&&chars.size<8)AlertDialog.Builder(this).setTitle("Короткий пароль")
                .setMessage("Такой пароль легко подобрать. Продолжить с ним?")
                .setNegativeButton("Отмена"){_,_->chars.fill('\u0000')}
                .setPositiveButton("Продолжить"){_,_->action(chars)}
                .setOnCancelListener{chars.fill('\u0000')}.showWithRemote()
            else action(chars)
        }
    }

    private fun <T> transferWork(label:String,work:()->T,done:(Result<T>)->Unit){
        if(transferBusy)return
        transferBusy=true
        val dialog=AlertDialog.Builder(this).setTitle(label).setMessage("Подождите, данные обрабатываются локально.")
            .setCancelable(false).create()
        dialog.show();dialog.styleTelevaDialog()
        transferWorker.execute{
            val result=runCatching(work)
            main.post{
                transferBusy=false
                if(isDestroyed){(result.getOrNull() as? java.io.Closeable)?.close();return@post}
                dialog.dismiss();done(result)
            }
        }
    }

    private fun handleTransferResult(code:Int,uri:android.net.Uri){
        if(code==402||code==404)handleTransfer(code,null){write->
            val records=(contentResolver.openOutputStream(uri,"wt")?:error("Cannot open output")).use(write)
            LocalTransferStore.Receipt(records,null)
        }else handleTransfer(code,{contentResolver.openInputStream(uri)?:error("Cannot open input")},null)
    }

    private fun handleTransfer(code:Int,read:(()->java.io.InputStream)?,
        export:(((java.io.OutputStream)->Int)->LocalTransferStore.Receipt)?){
        val context=applicationContext
        fun failed(){toast("Файл не удалось обработать: проверьте формат, пароль, свободное место и выбранный плейлист.",NoticeTone.ERROR)}
        fun input()=read?.invoke()?:error("Cannot open input")
        fun output(write:(java.io.OutputStream)->Int)=export?.invoke(write)?:error("Cannot open output")
        fun saved(receipt:LocalTransferStore.Receipt,label:String){
            if(receipt.path==null)toast(label)
            else AlertDialog.Builder(this).setTitle(label).setMessage("Файл: "+receipt.path)
                .setPositiveButton("Готово",null).showWithRemote()
        }
        when(code){
            402 -> transferPassword(true){password->
                val snapshot=settingsValue()
                transferWork("Сохраняю резервную копию",{
                    try{output{SettingsTransfer.export(context,snapshot,it,password)}}finally{password.fill('\u0000')}
                }){r->r.onSuccess{saved(it,"Резервная копия сохранена")}.onFailure{failed()}}
            }
            403 -> transferPassword(false){password->
                transferWork("Проверяю резервную копию",{
                    try{input().use{SettingsTransfer.prepare(context,it,password)}}finally{password.fill('\u0000')}
                }){result->
                    val prepared=result.getOrNull()?:run{failed();return@transferWork}
                    AlertDialog.Builder(this).setTitle("Восстановить настройки?")
                        .setMessage("Архив проверен. Своих плейлистов: ${prepared.playlists}. Текущие настройки и список своих плейлистов будут заменены. После восстановления обновление будет работать согласно вашим настройкам.")
                        .setNegativeButton("Отмена"){_,_->prepared.close()}
                        .setOnCancelListener{prepared.close()}
                        .setPositiveButton("Восстановить"){_,_->
                            // Cancel old scheduled/in-flight work before the local journaled commit.
                            loadEpoch++;coldLaunchProfile=null;fullscreenOnLiveStart=false
                            if(playing!=null)stopInlinePlayback(false)
                            restoreCommitInProgress=true
                            TvLogoLoader.setNetworkAllowed(false)
                            GuideJobs.suspendForPlaceholder(context)
                            PlaylistBackgroundUpdate.configure(context,modeKey(settingsValue()),null,false,0)
                            transferWork("Восстанавливаю настройки",{
                                prepared.use{SettingsTransfer.commit(context,it)}
                            }){r->
                                restoreCommitInProgress=false
                                if(r.isSuccess){
                                    list=emptyList();guideUrls=emptyList();loadedMode=""
                                    recents.clear();recents.addAll(cfg.getString("recents","").orEmpty().lineSequence().filter(String::isNotBlank).toList())
                                    favorites.clear();favorites.addAll(cfg.getStringSet("favorites",emptySet()).orEmpty())
                                    syncOfflineTransferPolicy(refreshVisible=false)
                                    makeScreen();redraw();refreshPlaylist(false,coldLaunch=true)
                                    toast("Настройки восстановлены")
                                }else{syncOfflineTransferPolicy();tunePlaylistJob();configureGuide(false,queueInitial=false);failed()}
                            }
                        }.showWithRemote()
                }
            }
            404 -> {
                val key=loadedMode.takeIf{it.isNotBlank()&&it==modeKey(settingsValue())}?:run{failed();return}
                fun export(password:CharArray?){
                    transferWork("Экспортирую телепрограмму",{
                        try{output{GuideJobs.exportSnapshot(context,key,it,password)}}finally{password?.fill('\u0000')}
                    }){r->r.onSuccess{saved(it,"Программа сохранена: ${it.records} записей")}.onFailure{failed()}}
                }
                AlertDialog.Builder(this).setTitle("Перенести скачанную телепрограмму")
                    .setMessage("В файл попадут названия каналов, время, передачи и описания. Без ссылок, токенов, логотипов и кодов архива.")
                    .setNegativeButton("Отмена",null)
                    .setNeutralButton("С паролем"){_,_->transferPassword(true){export(it)}}
                    .setPositiveButton("Без пароля"){_,_->export(null)}.showWithRemote()
            }
            405 -> {
                val key=loadedMode.takeIf{it.isNotBlank()&&it==modeKey(settingsValue())}?:run{failed();return}
                val channels=list.toList()
                val ids=channels.flatMap{listOfNotNull(it.tvgId,it.weekId)}.toSet()
                val names=channels.flatMap{listOfNotNull(it.tvgName,it.name)}.toSet()
                fun import(kind:GuideImportFormat.Kind,password:CharArray?){
                    transferWork("Импортирую телепрограмму",{
                        try{input().buffered().use{stream->
                            // Recheck the opened stream itself before admitting data;
                            // a changed document after the password prompt cannot switch routes.
                            require(GuideImportFormat.detect(stream)==kind)
                            GuideJobs.importLocalGuide(context,key,stream,kind.xml,password,ids,names){
                                !isDestroyed&&loadedMode==key&&modeKey(settingsValue())==key
                            }
                        }}finally{password?.fill('\u0000')}
                    }){r->r.onSuccess{
                        syncOfflineTransferPolicy();redraw()
                        // Keep the imported guide immediately; only restore normal configured periodic
                        // jobs, with no forced first download as a side effect of import.
                        configureGuide(false,queueInitial=false)
                        toast("Локальная телепрограмма: $it записей")
                    }.onFailure{failed()}}
                }
                transferWork("Проверяю тип файла",{input().buffered().use{GuideImportFormat.detect(it)}}){r->
                    val kind=r.getOrNull()
                    if(kind==null)failed()
                    else if(kind.needsPassword)transferPassword(false){import(kind,it)}else import(kind,null)
                }
            }
        }
    }

    private fun isBuiltInMode(key:String)=key=="standard"||key=="upstream"
    private fun modeKey(s:LocalTvSettings)=when {
        !s.custom -> if(s.fork)"standard" else "upstream"
        s.playlistUrl.isBlank() -> s.selectedPlaylistId
            ?.takeUnless{it==NamedTvPlaylist.LEGACY_FILE}?.let{"imported-"+it}?:"imported"
        else -> "custom-"+digest(s.playlistUrl)
    }
    private fun startupProfile(s:LocalTvSettings):String = when {
        !s.custom||s.playlistUrl.isNotBlank() -> modeKey(s)
        s.selectedPlaylistId!=null&&s.selectedPlaylistId!=NamedTvPlaylist.LEGACY_FILE -> modeKey(s)
        else -> "imported-"+cfg.getString("imported_content_id","legacy")
    }
    private fun startupOptionKey(profile:String)="startup_resume_"+profile
    private fun lastLiveKey(profile:String)="last_live_"+profile
    private fun liveId(c:TvChannel)=digest(identity(c)+"|"+(c.tvgId?:c.weekId.orEmpty()))

    private fun maybeResumeStartup(){
        val profile=coldLaunchProfile?:return
        if(!startupListReady||!allowPlay)return
        val s=settingsValue()
        if(playing!=null||isDestroyed||loadedMode!=modeKey(s)||startupProfile(s)!=profile||
            !cfg.getBoolean(startupOptionKey(profile),true)){coldLaunchProfile=null;return}
        val id=cfg.getString(lastLiveKey(profile),null)?:run{coldLaunchProfile=null;return}
        val channel=visibleChannels().singleOrNull{liveId(it)==id}?:return
        coldLaunchProfile=null
        open(channel,startup=true)
        if(playing===channel&&!fullscreenByDefault())revealStartupChannel(channel)
    }

    private fun revealStartupChannel(channel:TvChannel){
        val catalog=screen
        val epoch=loadEpoch
        fun stillCurrent()=!isDestroyed&&screen===catalog&&loadEpoch==epoch&&
            !playerFullscreen&&playing===channel&&!archive&&remoteDialog==null&&settingsDialog==null
        catalog.post {
            if(!stillCurrent())return@post
            val focus=!usesTouch()
            grid?.let{it.revealRestoredPlayback(channel,focus);return@post}
            val row=allChannelsShelf?:return@post
            val key=identity(channel)
            val index=visibleChannels().indexOfFirst{identity(it)==key}
            if(index<0)return@post
            if(!focus){
                row.scrollToPosition(index)
                row.requestRectangleOnScreen(android.graphics.Rect(0,0,row.width,row.height),true)
                return@post
            }
            fun focusBound(tile:View):Boolean{
                if(!stillCurrent()||allChannelsShelf!==row||
                    shelfFocusTargets[tile]?.let{it.first=="all"&&identity(it.second)==key}!=true)return false
                return tile.requestFocusFromTouch()
            }
            val visible=row.findViewHolderForAdapterPosition(index)?.itemView
            if(visible!=null&&focusBound(visible))return@post
            val listener=object:RecyclerView.OnChildAttachStateChangeListener{
                override fun onChildViewAttachedToWindow(view:View){
                    row.post{if(focusBound(view))row.removeOnChildAttachStateChangeListener(this)}
                }
                override fun onChildViewDetachedFromWindow(view:View)=Unit
            }
            row.addOnChildAttachStateChangeListener(listener)
            row.scrollToPosition(index)
            row.postDelayed({row.removeOnChildAttachStateChangeListener(listener)},800L)
        }
    }

    private fun rememberLivePlayback(){
        val c=playing?:return
        val profile=playingProfile?:return
        if(archive||!allowPlay||player?.isPlaying!=true)return
        val key=lastLiveKey(profile)
        val id=liveId(c)
        if(cfg.getString(key,null)!=id)cfg.edit().putString(key,id).apply()
        if(fullscreenOnLiveStart){
            fullscreenOnLiveStart=false
            if(startupProfile(settingsValue())==profile&&!playerFullscreen&&fullscreenByDefault())setFullscreen(true)
        }
    }

    private fun digest(text:String):String {
        val value=MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val alphabet="0123456789abcdef"
        return buildString(32){
            for(i in 0 until 16){
                val n=value[i].toInt() and 255
                append(alphabet[n ushr 4])
                append(alphabet[n and 15])
            }
        }
    }
    private val playlistPicons by lazy {
        runCatching {
            assets.open("catalog/iptvx-loganet-icons.tsv").bufferedReader(Charsets.UTF_8)
                .useLines{lines->PlaylistPicons(lines)}
        }.getOrNull()
    }

    private fun channelMergeSuffixes():Set<String> =
        cfg.getString("channel_merge_suffixes",null)?.let(IptvData::parseMergeSuffixes)
            ?: IptvData.DEFAULT_EXTRA_MERGE_SUFFIXES

    private fun refreshPlaylist(force:Boolean,coldLaunch:Boolean=false,reparseCached:Boolean=false){
        if(loadEpoch!=0){
            coldLaunchProfile=null
            fullscreenOnLiveStart=false
        }
        val s=settingsValue();val key=modeKey(s);val ticket=++loadEpoch
        val refreshOption=playlistRefreshOption()
        tunePlaylistJob(s)
        val previous=if(loadedMode==key&&list.isNotEmpty())TvPlaylist(list,guideUrls) else null
        val existing=previous.takeUnless{reparseCached}
        val mergeSuffixes=channelMergeSuffixes()
        if(list.isEmpty())note.text="Загрузка списка каналов…"
        playlistWorker.execute{
            val stored=File(filesDir,if(key=="imported"||key.startsWith("imported-"))key+".m3u" else "playlist-"+key+".m3u")
            val url=playlistSourceUrl(s)
            fun parse(t:String):TvPlaylist {
                val parsed=IptvData.parsePlaylist(t,url)
                val raw=if(PlaylistPicons.applicable(parsed))playlistPicons?.bind(parsed)?:parsed else parsed
                val channels=IptvData.mergeChannels(raw.channels,mergeSuffixes)
                require(channels.isNotEmpty())
                return raw.copy(channels=channels)
            }
            // AtomicFile also restores last-good content if Android killed us during a previous replacement.
            val cache=existing?:runCatching{
                if(stored.isFile||File(stored.path+".bak").isFile)
                    parse(synchronized(playlistStorageLock){android.util.AtomicFile(stored).openRead().use{readText(it)}})
                else null
            }.onFailure{android.util.Log.w("EvaTv","Local playlist parse: "+it.javaClass.simpleName)}.getOrNull()
            // The public, sanitized starter belongs only to the main built-in source.
            // Existing disk cache or a user-selected alternative always takes priority.
            val starterAsset=StarterCatalogue.asset(key,s.custom,cache!=null)
            val bundled=starterAsset?.let{asset->runCatching{
                assets.open(asset).use{parse(readText(it))}
            }.onFailure{android.util.Log.w("EvaTv","Bundled playlist: "+it.javaClass.simpleName)}.getOrNull()}
            val usable=cache?:bundled?:previous
            val cacheAge=if(stored.isFile)System.currentTimeMillis()-stored.lastModified() else -1L
            main.post catalogue@{
                if(ticket!=loadEpoch||isDestroyed)return@catalogue
                if(usable!=null){
                    install(usable,key,forceGuideCheck=true)
                    android.util.Log.d("EvaTv","Catalogue ready: "+if(cache!=null)"local" else "bundled")
                }else if(url==null){
                    if(list.isEmpty())note.text="Укажи ссылку на M3U в настройках"
                    return@catalogue
                }else if(list.isEmpty())note.text="Загрузка списка каналов…"
                if(reparseCached&&(cache!=null||bundled!=null))return@catalogue
                if(url==null||!PlaylistRefreshPolicy.shouldRefresh(force,cache!=null,cacheAge,refreshOption,coldLaunch,usable!=null))return@catalogue
                val update = Runnable update@{
                    if(ticket!=loadEpoch||isDestroyed||playlistNetwork.isShutdown)return@update
                    playlistNetwork.execute network@{
                        if(ticket!=loadEpoch||
                            (!force&&playlistRefreshOption()==PlaylistRefreshPolicy.OFF&&usable!=null))return@network
                        val fresh=runCatching{
                            val body=download(url)
                            val value=parse(body)
                            require(PlaylistRefreshPolicy.acceptReplacement(s.custom,usable?.channels?.size,value.channels.size))
                            if(ticket!=loadEpoch)return@network
                            synchronized(playlistStorageLock){if(ticket!=loadEpoch)return@network;writePrivate(stored,body)}
                            value
                        }.onFailure{android.util.Log.w("EvaTv","Playlist refresh: "+it.javaClass.simpleName)}.getOrNull()
                        main.post result@{
                            if(ticket!=loadEpoch||isDestroyed)return@result
                            when{
                                fresh!=null&&(force||usable==null)->install(fresh,key)
                                fresh!=null->android.util.Log.d("EvaTv","Catalogue refreshed for next launch")
                                usable!=null->{
                                    note.text=""
                                    if(force)toast("Не удалось обновить список. Остался сохранённый.",NoticeTone.WARNING)
                                }
                                list.isNotEmpty()->{
                                    note.text=""
                                    toast("Новый список не загрузился. Предыдущий остался.",NoticeTone.ERROR)
                                }
                                else->{
                                    note.text="Не удалось загрузить список каналов"
                                    toast(note.text.toString(),NoticeTone.ERROR)
                                }
                            }
                        }
                    }
                }
                // Publish a usable catalog first and keep current D-pad position while refreshing its disk copy.
                if(usable!=null&&!force)main.postDelayed(update,PlaylistRefreshPolicy.BACKGROUND_DELAY_MS)
                else main.post(update)
            }
        }
    }
    private fun install(p:TvPlaylist,key:String,forceGuideCheck:Boolean=false){
        val needsList=loadedMode!=key||list!=p.channels
        val needsGuide=needsList||guideUrls!=p.guideUrls||forceGuideCheck
        loadedMode=key
        list=p.channels
        guideUrls=p.guideUrls
        // A changed catalogue will bind its own rows after policy sync; do not
        // retry the previously visible playlist's logo requests in the meantime.
        val logosUnlocked=syncOfflineTransferPolicy(refreshVisible=false)
        note.text=""
        if(needsList)redraw()
        if(logosUnlocked)invalidateVisibleLogos()
        startupListReady=true
        maybeResumeStartup()
        if(needsGuide)configureGuide(false)
    }
    private fun guideChoice(settings:LocalTvSettings = settingsValue()) =
        cfg.getInt("guide_choice",if(settings.epgUrl.isNotBlank())4 else 0).coerceIn(0,GuideSourceOptions.options.lastIndex)

    private fun showGuideAvailability(targets:List<GuideProbePlan.Target>){
        if(targets.isEmpty()||guideProbeWorker.isShutdown)return
        val alive=java.util.concurrent.atomic.AtomicBoolean(true)
        val next=java.util.concurrent.atomic.AtomicInteger()
        val results=MutableList<GuideProbe.Result?>(targets.size){null}
        var complete=0
        fun label(index:Int):CharSequence{
            val row=GuideProbePresentation.describe(results[index])
            return android.text.SpannableStringBuilder(targets[index].label).apply{
                append("\n")
                val start=length
                append(row.text)
                row.color?.let{color->
                    setSpan(android.text.style.ForegroundColorSpan(color),start,length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        val summary=text("",13f,true).apply{setPadding(px(10),px(6),px(10),px(6))}
        fun updateSummary(){
            summary.text="Проверено: "+complete+" из "+targets.size+". До 1 МБ на источник; ничего не сохранено."
        }
        updateSummary()
        val rows=dockList().apply{
            isVerticalScrollBarEnabled=true
            adapter=object:android.widget.BaseAdapter(){
                override fun getCount()=targets.size
                override fun getItem(position:Int)=position
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=
                    dockRow(convertView,"").apply{text=label(position);maxLines=3;minHeight=px(56)}
            }
            addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(v:View)=Unit
                override fun onViewDetachedFromWindow(v:View){alive.set(false)}
            })
        }
        val content=vbox().apply{
            addView(summary)
            val cap=(resources.displayMetrics.heightPixels*.54f).toInt().coerceAtLeast(px(132))
            addView(rows,LinearLayout.LayoutParams(-1,minOf(px(58*targets.size),cap)))
        }
        AlertDialog.Builder(this).setTitle("Доступность EPG").setView(content).setNegativeButton("Назад",null).showWithRemote()
            .window?.setBackgroundDrawable(android.graphics.drawable.InsetDrawable(glass(22,255),px(8)))
        repeat(2){
            guideProbeWorker.execute{
                while(alive.get()&&!Thread.currentThread().isInterrupted){
                    val index=next.getAndIncrement()
                    if(index>=targets.size)break
                    val result=GuideProbe.check(targets[index].address)
                    main.post{
                        if(!alive.get()||isDestroyed)return@post
                        results[index]=result
                        complete++
                        updateSummary()
                        val view=rows.getChildAt(index-rows.firstVisiblePosition) as? TextView
                        view?.text=label(index)
                    }
                }
            }
        }
    }

    private fun selectedGuideSources(
        s:LocalTvSettings, selected:Int=guideChoice(s), square:Boolean=cfg.getBoolean("epg_square",false),
        customUrl:String=s.epgUrl,
    ):List<String>{
        val fromPlaylist=if(loadedMode==modeKey(s))guideUrls else emptyList()
        val candidates=GuideSourceOptions.sources(selected,s.custom,square,fromPlaylist,customUrl,s.extraGuideUrls)
        return GuideJobs.uniqueFeeds(candidates.filter{GuideHttpPolicy.checkedUri(it)!=null}).take(4)
    }

    private fun configureGuide(force:Boolean,queueInitial:Boolean=true):Boolean{
        val s=settingsValue()
        val selected=guideChoice(s)
        if(loadedMode.isBlank()||loadedMode!=modeKey(s))return false
        val urls=selectedGuideSources(s)
        val channels=list
        val key=loadedMode; val days=cfg.getInt("guide_days",3)
        val preparation=if(force&&urls.isNotEmpty())GuideJobs.beginExplicitPreparation(key)else null
        if(force&&urls.isEmpty())GuideJobs.noFullSource(key)
        try{
            worker.execute {
                if(guideChoice(settingsValue())!=selected || modeKey(settingsValue())!=key){
                    GuideJobs.endExplicitPreparation(key,preparation);return@execute
                }
                try{
                    val ids=channels.flatMap{listOfNotNull(it.tvgId,it.weekId)}.toSet()
                    val names=channels.flatMap{listOfNotNull(it.tvgName,it.name)}.toSet()
                    GuideJobs.configure(applicationContext,key,urls,ids,days,force,channelNames=names,queueInitial=queueInitial,
                        televa=GuideSourceOptions.mode(selected)==GuideSourceOptions.TELEVA_MODE)
                    val latest=guideChoice(settingsValue())
                    if((latest!=selected||modeKey(settingsValue())!=key)&&
                        (GuideSourceOptions.mode(selected)==GuideSourceOptions.TELEVA_MODE||GuideSourceOptions.mode(latest)==GuideSourceOptions.TELEVA_MODE))
                        GuideJobs.suspendForPlaceholder(applicationContext)
                }catch(e:Exception){GuideJobs.reportFailure(e)}
                finally{
                    // Any marker left by an unavailable scheduler or failed config is a real failure,
                    // but a newer queue/connect/download request is never overwritten.
                    GuideJobs.endExplicitPreparation(key,preparation,failed=true)
                }
            }
        }catch(_:java.util.concurrent.RejectedExecutionException){
            GuideJobs.endExplicitPreparation(key,preparation,failed=true);return false
        }
        return urls.isNotEmpty()
    }

    private fun web(u:String)=runCatching{
        val x=URI(u); (x.scheme.equals("https",true)||x.scheme.equals("http",true))&&x.host!=null&&u.length<=4096
    }.getOrDefault(false)
    private fun download(url:String):String {
        val conn=URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout=8500;conn.readTimeout=16000
        conn.setRequestProperty("Accept","application/vnd.apple.mpegurl, application/x-mpegURL, text/plain, */*")
        conn.setRequestProperty("Accept-Encoding","identity")
        try{require(conn.responseCode in 200..299);return conn.inputStream.use{readText(it)}}finally{conn.disconnect()}
    }
    private fun readText(input:InputStream):String {
        val out=ByteArrayOutputStream(); val b=ByteArray(16384)
        while(true){val n=input.read(b);if(n<0)break;if(n==0)continue;require(out.size()+n<=6_000_000);out.write(b,0,n)}
        return out.toString(StandardCharsets.UTF_8.name()).removePrefix("\uFEFF")
    }
    private fun writePrivate(file:File,data:String){
        val atomic=android.util.AtomicFile(file);val stream=atomic.startWrite()
        try{stream.write(data.toByteArray(StandardCharsets.UTF_8));atomic.finishWrite(stream)}
        catch(e:Exception){atomic.failWrite(stream);throw e}
    }

    private fun bookmarkKey(c:TvChannel,p:TvProgramme,timeArchive:Boolean=false):String? {
        val settings=settingsValue()
        if(loadedMode!=modeKey(settings))return null
        return ArchiveBookmarkRules.keyFor(startupProfile(settings),liveId(c)+(if(timeArchive)"\u0000hour" else ""),p.startMs,p.stopMs)
    }

    private fun clearArchivePosition() {
        archiveStartMs=0
        archiveBookmarkKey?.let{archiveBookmarks.edit().remove(it).apply()}
    }

    private fun saveArchivePosition() {
        val key=archiveBookmarkKey?:return
        val p=player?:return
        if(!archive||!archiveResumeEnabled()||!gotFrame||!p.isCurrentMediaItemSeekable||
            p.currentMediaItem?.mediaId!=archiveMediaId)return
        val position=archivePosition()
        val duration=archiveDisplayLength()
        if(!ArchiveBookmarkRules.canSave(position,duration)){clearArchivePosition();return}
        archiveStartMs=position
        val now=System.currentTimeMillis()
        val editor=archiveBookmarks.edit().putString(key,ArchiveBookmarkRules.encode(position,now))
        val keep=archiveBookmarks.all.entries.asSequence().filter{it.key!=key}
            .mapNotNull{entry->ArchiveBookmarkRules.decode(entry.value as? String,now)?.let{entry.key to it.savedAt}}
            .sortedByDescending{it.second}.take(127).map{it.first}.toSet()
        archiveBookmarks.all.keys.filter{it!=key&&it !in keep}.forEach(editor::remove)
        editor.apply()
    }

    private fun archiveResumePrompt(title:String,position:Long,restart:()->Unit,resume:()->Unit){
        val choices=vbox().apply{
            addView(button("Продолжить с "+ArchiveBookmarkRules.label(position)){
                remoteDialog?.dismiss();resume()
            },LinearLayout.LayoutParams(-1,-2))
            addView(button("С начала"){
                remoteDialog?.dismiss();restart()
            },LinearLayout.LayoutParams(-1,-2).apply{topMargin=px(7)})
        }
        remoteModal(title,choices)
    }

    private fun offerForegroundArchiveResume() {
        val p=player?:return
        val key=archiveBookmarkKey
        val stored=if(key!=null&&archiveResumeEnabled()&&canSeekArchive()&&
            p.currentMediaItem?.mediaId==archiveMediaId)
            ArchiveBookmarkRules.decode(archiveBookmarks.getString(key,null),System.currentTimeMillis()) else null
        if(stored==null){
            video.showController()
            return
        }
        fun stillCurrent()=archive&&archiveBookmarkKey==key&&player===p
        archiveResumePrompt(now.text.toString(),stored.position,
            restart={if(stillCurrent()){clearArchivePosition();jumpArchive(0L,true)}},
            resume={if(stillCurrent()){jumpArchive(stored.position,true)}})
    }

    private fun open(c:TvChannel,programme:TvProgramme?=null,startup:Boolean=false,explicitArchiveStart:Long?=null,allowInProgressArchive:Boolean=false,timeArchive:Boolean=false,
                     boundaryMove:ArchiveBoundaryPolicy.Move?=null,archivePlayAfter:Boolean=true){
        if(identity(c) in hiddenIds)return
        clearChannelNumber()
        coldLaunchProfile=null
        fullscreenOnLiveStart=false
        val isArchive=programme!=null
        val archiveNow=System.currentTimeMillis()
        val viable=if(boundaryMove!=null)boundaryMove.sources else if(programme!=null) { if(timeArchive) TimeArchivePolicy.sources(c,programme,archiveNow) else IptvData.archiveSources(c,programme,archiveNow,allowInProgress=allowInProgressArchive) }
            else c.urls.mapIndexedNotNull { i,u -> u.takeIf(::web)?.let{it to i} }.distinctBy{it.first}
        if(viable.isEmpty()){toast(if(isArchive)"Для передачи нет поддерживаемой ссылки архива" else "В списке нет прямого потока для этого канала",NoticeTone.WARNING);return}
        val bookmark=programme?.let{bookmarkKey(c,it,timeArchive)}
        if(explicitArchiveStart==null||archiveBookmarkKey!=bookmark)saveArchivePosition()
        if(bookmark!=null&&explicitArchiveStart==null&&archiveResumeEnabled()) {
            val position=ArchiveBookmarkRules.decode(archiveBookmarks.getString(bookmark,null),
                System.currentTimeMillis())?.position
            if(position!=null) {
                archiveResumePrompt(programme.title,position,
                    restart={
                        archiveBookmarks.edit().remove(bookmark).apply()
                        open(c,programme,explicitArchiveStart=0L,allowInProgressArchive=allowInProgressArchive,timeArchive=timeArchive)
                    },
                    resume={open(c,programme,explicitArchiveStart=position,allowInProgressArchive=allowInProgressArchive,timeArchive=timeArchive)})
                return
            }
        }
        livePause=null
        archiveBookmarkKey=bookmark
        archiveStartMs=if(isArchive)explicitArchiveStart?:0L else 0L
        stopLiveRecovery();liveRecovery.reset()
        playing=c;archive=isArchive;archiveByTime=isArchive&&timeArchive;playingArchiveProgramme=programme;retried=false
        archiveNextProgramme=null;archiveManualPrevious=null;archiveManualNext=null;archiveGuideGeneration++
        if(programme!=null)lookupNextArchive(c,programme)
        if(playerFullscreen&&!channelRemote())setFullscreen(true)
        grid?.markPlaying(c)
        val activeSettings=settingsValue()
        val aspectProfile=startupProfile(activeSettings).takeIf{loadedMode==modeKey(activeSettings)}?:loadedMode
        playingAspectKey=ChannelAspectPreferences.channelKey(aspectProfile,liveId(c))
        applyChannelAspect()
        playingProfile=startupProfile(activeSettings).takeIf{!isArchive&&loadedMode==modeKey(activeSettings)}
        fullscreenOnLiveStart=startup&&playingProfile!=null
        viewingBox?.visibility=View.VISIBLE
        syncArchiveControls()
        val profile=playingProfile
        val lastStream=if(archive||profile==null)null else rememberedLiveStreams
            .getString(workingStreamKey(c,profile),null)?.substringBefore(':')
        val preferred=viable.firstOrNull{lastStream!=null&&digest(it.first)==lastStream}?.first
        sources=viable.sortedBy { if(it.first==preferred) 0 else 1 }
        if(!archive){
            val id=identity(c);recents.remove(id);recents.add(0,id)
            while(recents.size>25)recents.removeAt(recents.lastIndex)
            cfg.edit().putString("recents",recents.joinToString("\n")).apply()
            updatePersonalShelves()
        }
        now.text=if(archive)c.name+" · "+programme?.title else c.name
        val fast=!archive&&sources.size>1
        val public=fast&&(isBuiltInMode(loadedMode)||LiveStartProbe.isPublicLoganet(activeSettings.playlistUrl))
        playSource(0,playArchive=archivePlayAfter,fastLiveStartup=fast,raceAlternate=public,probeDelay=if(preferred==null)0L else 900L)
    }

    private fun warmLiveAlternates(token:Int,start:Long,p:ExoPlayer,first:Int){
        for(i in sources.indices.filter{it!=first}.take(LiveStartProbe.MAX_ALTERNATES)){
            val url=sources[i].first
            try{
                liveStartProbes.execute {
                    if(!LiveStartProbe.available(url))return@execute
                    main.postDelayed({
                        if(token==playbackEpoch&&!archive&&allowPlay&&!isDestroyed&&player===p&&p.playWhenReady&&
                            !gotFrame&&p.playbackState==Player.STATE_BUFFERING){
                            playSource(i,fastLiveStartup=true)
                        }
                    },(start+LiveStartProbe.HEAD_START_MS-SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
            }catch(_:java.util.concurrent.RejectedExecutionException){}
        }
    }

    private fun workingStreamKey(channel:TvChannel,profile:String)=digest(profile+"|"+liveId(channel))

    private fun rememberWorkingLiveSource(){
        if(archive||sources.size<2)return
        val c=playing?:return
        val profile=playingProfile?:return
        val url=sources.getOrNull(activeSource)?.first?:return
        val store=rememberedLiveStreams
        val key=workingStreamKey(c,profile)
        val hash=digest(url)
        val saved=store.getString(key,null)
        val nowMs=System.currentTimeMillis()
        if(saved!=null&&saved.substringBefore(':')==hash&&
            nowMs-(saved.substringAfter(':').toLongOrNull()?:0L)<86_400_000L)return
        val edit=store.edit().putString(key,hash+":"+nowMs)
        val obsolete=store.all.entries.filter{it.key!=key}
            .sortedByDescending{(it.value as? String)?.substringAfter(':')?.toLongOrNull()?:0L}
            .drop(159)
        for(item in obsolete)edit.remove(item.key)
        edit.apply()
    }

    private fun playSource(i:Int, archiveTarget:Long?=null, playArchive:Boolean=true,
                           fastLiveStartup:Boolean=false,raceAlternate:Boolean=false,probeDelay:Long=0L){
        if(i !in sources.indices)return
        cancelHiddenSeek()
        stopLiveRecovery(clear=archive)
        livePause=null
        playbackPanel?.cancelTimelinePreview()
        activeSource=i; archiveBlocked=false; val token=++playbackEpoch;gotFrame=false
        afrController.sourceChanged();channelGain.selectSource(gainDb());outputAudioConfig=null
        liveFastAttempt=fastLiveStartup&&!archive&&sources.size>1
        val beganAt=SystemClock.elapsedRealtime()
        if(!archive){liveRecovery.begin(beganAt);setLiveStatus("Загрузка…")}
        val p=player?:ExoPlayer.Builder(
            this,
            TelevaGainRenderers(this,channelGain).setExtensionRendererMode(
                androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
        ).setMediaSourceFactory(
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                androidx.media3.datasource.ResolvingDataSource.Factory(
                    androidx.media3.datasource.DefaultDataSource.Factory(this),
                    { spec ->
                        if(archive&&ArchivePlaybackRules.isArchivePlaceholder(spec.uri.host)){
                            archiveBlocked=true
                            throw java.io.IOException("Archive provider returned a placeholder")
                        }
                        spec
                    }
                )
            )
        ).setSeekBackIncrementMs(10_000L).setSeekForwardIncrementMs(30_000L).build().also{ ex ->
            ex.setHandleAudioBecomingNoisy(true)
            ex.addAnalyticsListener(object:androidx.media3.exoplayer.analytics.AnalyticsListener{
                override fun onVideoDecoderInitialized(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,decoderName:String,initializedTimestampMs:Long,initializationDurationMs:Long){
                    if(player===ex)videoDecoderInfo=describeVideoDecoder(decoderName)
                }
                override fun onAudioTrackInitialized(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,audioTrackConfig:androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig){
                    if(player===ex)outputAudioConfig=audioTrackConfig
                }
                override fun onAudioTrackReleased(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,audioTrackConfig:androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig){
                    if(player===ex&&outputAudioConfig===audioTrackConfig)outputAudioConfig=null
                }
                override fun onVideoDecoderReleased(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,decoderName:String){
                    if(player===ex)videoDecoderInfo=null
                }
            })
            ex.setVideoFrameMetadataListener { presentationTimeUs,_,_,_->afrController.frame(presentationTimeUs) }
            applySubtitlePreference(ex)
            player=ex;applyChannelAspect();video.player=ex
            ex.addListener(object:Player.Listener {
                override fun onPlayerError(error:PlaybackException){
                    if(player===ex)afrController.release()
                    if(player===ex&&error.errorCode in listOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        PlaybackException.ERROR_CODE_DECODING_FAILED,PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
                        video.fallbackAfterDecoderError(ex)
                    val captured=playbackEpoch
                    val code=generateSequence<Throwable>(error){it.cause?.takeUnless{c->c===it}}
                        .take(8).filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                    val permanent=code in listOf(401,403)||error.errorCode in 6000..6999||
                        error.errorCode==PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                    main.post{if(player===ex&&ex.playerError===error)failSource(captured,permanent)}
                }
                override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int){
                    if(ex!==player||archive||!allowPlay||suppressLivePauseSignal||reason!=Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)return
                    if(!playWhenReady&&(liveRetryTask!=null||ex.playerError==null&&ex.playbackState!=Player.STATE_IDLE&&
                        ex.playbackState!=Player.STATE_ENDED))captureLivePause(ex)
                    if(playWhenReady&&livePause!=null){
                        ex.pause()
                        resumeLivePause()
                    }
                }
                override fun onRenderedFirstFrame(){
                    if(player!==ex)return
                    gotFrame=true
                    afrController.refresh(true)
                    if(!archive)setLiveStatus(null)
                    val c=playing ?: return
                    rememberWorkingLiveSource()
                    rememberLivePlayback()
                    note.text=if(archive)"Архив эфира" else if(sources.size>1)"Эфир · поток "+(sources[activeSource].second+1)+" из "+c.urls.size else "Прямой эфир"
                }
                override fun onIsPlayingChanged(isPlaying:Boolean){
                    if(isPlaying&&(gotFrame||(ex.currentTracks.groups.isNotEmpty()&&
                        !ex.currentTracks.containsType(androidx.media3.common.C.TRACK_TYPE_VIDEO)))){
                        rememberWorkingLiveSource()
                        rememberLivePlayback()
                    }
                }
                override fun onEvents(player:Player,events:Player.Events){syncArchiveControls();syncPlaybackScreenOn()}
                override fun onPlaybackStateChanged(state:Int){
                    if(player!==ex)return
                    if(!archive&&state==Player.STATE_ENDED&&liveCandidate(ex)&&ex.playWhenReady){
                        val e=playbackEpoch;main.post{if(player===ex&&ex.playbackState==Player.STATE_ENDED)failSource(e)}
                    }
                    if(!archive&&state==Player.STATE_BUFFERING&&livePause==null&&ex.playWhenReady&&liveCandidate(ex))setLiveStatus("Загрузка…")
                    if(archive&&state==Player.STATE_ENDED&&archiveWindowAtReady!=null) {
                        advanceArchiveIfReady(ended=true)
                    }
                    if(archive&&state==Player.STATE_READY&&pendingArchiveStartEpoch==playbackEpoch){
                        val sourceEpoch=playbackEpoch
                        pendingArchiveStartEpoch=-1
                        main.post {
                            if(!archive||sourceEpoch!=playbackEpoch||player!==ex)return@post
                            archiveWindowAtReady=archiveWindowOffset(ex)
                            val programme=playingArchiveProgramme
                            val index=ex.currentMediaItemIndex
                            if(archiveCanReopen&&programme!=null&&index in 0 until ex.currentTimeline.windowCount){
                                val at=ex.currentTimeline.getWindow(index,archiveWindow).windowStartTimeMs
                                if(at!=androidx.media3.common.C.TIME_UNSET){
                                    val aligned=at-programme.startMs
                                    if(kotlin.math.abs(aligned-archiveRequestBase)<=15_000L){
                                        archiveRequestBase=aligned
                                        archivePendingLocalSeek=(archiveStartMs-aligned).coerceAtLeast(0L)
                                    }
                                }
                            }
                            val duration=ex.duration
                            val start=archivePendingLocalSeek.let{if(duration>0)it.coerceAtMost((duration-1).coerceAtLeast(0))else it}
                            if(ex.isCurrentMediaItemSeekable&&(start==0L||kotlin.math.abs(ex.currentPosition-start)>600L))
                                ex.seekTo(start)
                            if(allowPlay&&archivePlayAtReady)ex.play()
                        }
                    }
                    if(state==Player.STATE_BUFFERING&&(archive||!liveCandidate(ex))){
                        val e=playbackEpoch
                        main.postDelayed({if(allowPlay&&e==playbackEpoch&&player?.playbackState==Player.STATE_BUFFERING)failSource(e)},18000)
                    }
                }
            })
        }
        p.setAudioAttributes(playbackAudio,true)
        video.setKeepContentOnPlayerReset(!archive)
        val source=sources[i]
        var uri=source.first
        archiveWindowAtReady=null
        archiveRequestBase=0L
        archiveCanReopen=false
        archivePendingLocalSeek=0L
        if (archive) {
            val channel=playing
            val programme=playingArchiveProgramme
            val nowMs=System.currentTimeMillis()
            val available=archiveAvailableLength(nowMs)
            val target=ArchiveTimelineRules.target(archiveTarget?:archiveStartMs,available)
            if(channel!=null&&programme!=null){
                val fresh=IptvData.archiveUrl(channel,programme,nowMs,source.second,allowScheduleAlias=true,allowInProgress=true)
                val probe=(available-1_000L).coerceIn(0L,30_000L)
                val moved=IptvData.archiveUrl(channel,programme,nowMs,source.second,allowScheduleAlias=true,positionMs=probe,allowInProgress=true)
                archiveCanReopen=fresh!=null&&moved!=null&&fresh!=moved
                if(fresh!=null)uri=fresh
                if(archiveCanReopen&&target>=1000L){
                    val base=target/1000L*1000L
                    val shifted=IptvData.archiveUrl(channel,programme,nowMs,source.second,allowScheduleAlias=true,positionMs=base,allowInProgress=true)
                    if(shifted!=null&&shifted!=fresh){uri=shifted;archiveRequestBase=base}
                }
            }
            archivePendingLocalSeek=(target-archiveRequestBase).coerceAtLeast(0L)
            archiveStartMs=target
            archivePlayAtReady=playArchive
        }
        val item=MediaItem.Builder().setUri(uri)
        archiveMediaId=if(archive)"archive-"+(++archiveMediaSerial) else null
        archiveMediaId?.let{item.setMediaId(it)}
        val path=runCatching{URI(sources[i].first).path.orEmpty()}.getOrDefault("")
        if(path.lowercase(Locale.ROOT).endsWith(".m3u8")||(playing?.let{ c -> c.streamMetadata[c.urls[sources[i].second]]?.hls ?: (sources[i].second==0&&c.hls) }==true))item.setMimeType(MimeTypes.APPLICATION_M3U8)
        note.text="Открываю поток "+(sources[i].second+1)+"…"
        val media=item.build()
        pendingArchiveStartEpoch=if(archive)token else -1
        applySubtitlePreference(p)
        applyChannelAspect()
        if(archive) {
            p.pause()
            p.setMediaItem(media,0L)
        }else p.setMediaItem(media)
        p.prepare()
        if(allowPlay&&!archive){p.play();main.removeCallbacks(liveWatch);main.postDelayed(liveWatch,2000L)}
        if(raceAlternate&&liveFastAttempt){
            if(probeDelay==0L)warmLiveAlternates(token,beganAt,p,i)
            else main.postDelayed({
                if(allowPlay&&token==playbackEpoch&&!gotFrame&&p.playWhenReady&&p.playbackState==Player.STATE_BUFFERING)
                    warmLiveAlternates(token,beganAt,p,i)
            },probeDelay)
        }
        val deadline=if(liveFastAttempt)LiveStartProbe.FAST_BUFFER_MS else 22_000L
        main.postDelayed({
            if(allowPlay&&token==playbackEpoch&&!gotFrame&&p.playbackState!=Player.STATE_READY&&
                (!liveFastAttempt||p.playWhenReady))failSource(token)
        },deadline)
    }
    private fun failSource(token:Int,permanent:Boolean=false){
        if(token!=playbackEpoch||isDestroyed||!allowPlay||livePause!=null||playing==null)return
        afrController.release()
        val live=player?.let{!archive&&liveCandidate(it)}==true
        if(live&&sources.isNotEmpty()){
            stopLiveRecovery(clear=false)
            if(permanent&&!liveRecovery.markPermanent(activeSource,sources.size)){
                playbackEpoch++
                suppressLivePauseSignal=true
                try{player?.let{it.pause();it.stop();it.setAudioAttributes(playbackAudio,false)}}
                finally{suppressLivePauseSignal=false}
                setLiveStatus("Источники недоступны · выберите поток")
                syncPlaybackScreenOn();return
            }
            val next=liveRecovery.failure(activeSource,sources.size)
            val e=++playbackEpoch
            setLiveStatus(if(next.delayMs>=10000L)"Переподключение через ${next.delayMs/1000} с" else "Переподключение…")
            val p=player
            suppressLivePauseSignal=true
            try{p?.stop()}finally{suppressLivePauseSignal=false}
            val task=Runnable{
                liveRetryTask=null
                if(e==playbackEpoch&&allowPlay&&!isDestroyed&&playing!=null&&!archive&&livePause==null&&player===p)
                    playSource(next.index,fastLiveStartup=sources.size>1)
            }
            liveRetryTask=task;main.postDelayed(task,next.delayMs);syncPlaybackScreenOn()
            return
        }
        val target=if(archive)archivePosition()else null
        val keepPlaying=!archive||(player?.playWhenReady==true||
            (archiveWindowAtReady==null&&archivePlayAtReady))
        val fast=liveFastAttempt&&!gotFrame&&!retried
        saveArchivePosition()
        playbackEpoch++
        if(activeSource+1<sources.size){playSource(activeSource+1,target,keepPlaying,fastLiveStartup=fast);return}
        if(!retried){
            retried=true;val e=playbackEpoch
            main.postDelayed({if(e==playbackEpoch&&allowPlay)playSource(0,target,keepPlaying)},1600);return
        }
        suppressLivePauseSignal=true
        try { player?.let { it.pause();it.setAudioAttributes(playbackAudio,false) } }
        finally { suppressLivePauseSignal=false }
        val failure=if(archive&&archiveBlocked)"Источник не отдаёт запись. Попробуй другую передачу или другой канал." else if(archive)"Архив не открылся" else "Ни один поток не открылся"
        if(!playerFullscreen)note.text=failure
        toast(failure,NoticeTone.ERROR)
    }
    private fun syncFullscreenArchiveActions(){
        val controls=archiveFullscreenActions?:return
        controls.visibility=if(archive&&playerFullscreen&&controllerVisible)View.VISIBLE else View.GONE
        controls.findViewWithTag<Button>("archive_start")?.isEnabled=canSeekArchive()
    }

    private fun syncArchiveControls(){
        syncFullscreenArchiveActions()
        val enabled=canSeekArchive()
        archiveActionRow?.visibility=if(archive)View.VISIBLE else View.GONE
        updateArchiveTime()
        main.removeCallbacks(archiveTick)
        if(archive&&allowPlay)main.postDelayed(archiveTick,250L)
        for(b in archiveControls){b.visibility=if(archive)View.VISIBLE else View.GONE;b.isEnabled=enabled;b.alpha=if(enabled)1f else .45f}
    }
    private fun updateArchiveTime(){
        val view=archiveTime?:return
        view.visibility=if(archive) View.VISIBLE else View.GONE
        val p=player?:return
        if(!archive)return
        fun stamp(ms:Long):String {
            val sec=ms.coerceAtLeast(0L)/1000L
            return if(sec>=3600L) String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600L,sec/60L%60L,sec%60L)
            else String.format(Locale.ROOT,"%d:%02d",sec/60L,sec%60L)
        }
        val position=stamp(archivePosition())
        val duration=archiveDisplayLength()
        val label=if(duration>0L) position+" / "+stamp(duration) else position
        if(view.text.toString()!=label)view.text=label
    }
    private fun archiveLength()=playingArchiveProgramme?.let{(it.stopMs-it.startMs).coerceAtLeast(0L)}?:0L

    private fun archiveAvailableLength(now:Long=System.currentTimeMillis())=playingArchiveProgramme?.let{
        ArchiveTimelineRules.availableLength(it.startMs,it.stopMs,now)
    }?:0L

    private fun archiveWindowOffset(p:Player):Long {
        val timeline=p.currentTimeline
        val index=p.currentMediaItemIndex
        return if(index in 0 until timeline.windowCount)
            timeline.getWindow(index,archiveWindow).positionInFirstPeriodMs else 0L
    }

    private fun archiveWindowStart(p:Player):Long {
        val initial=archiveWindowAtReady?:return archiveRequestBase
        return archiveRequestBase+(archiveWindowOffset(p)-initial).coerceAtLeast(0L)
    }

    private fun archiveDisplayLength():Long {
        val p=player?:return 0L
        val available=archiveAvailableLength()
        if(available<=0L)return 0L
        return if(archiveCanReopen)available
            else ArchiveTimelineRules.localLength(p.duration,available)
    }

    private fun archivePosition():Long {
        val p=player?:return 0L
        val available=archiveAvailableLength()
        if(available<=0L)return 0L
        if(archiveWindowAtReady==null)return archiveStartMs.coerceIn(0L,available)
        return ArchiveTimelineRules.position(archiveWindowStart(p),p.currentPosition,available)
    }

    private fun canSeekArchive()=archive&&archiveDisplayLength()>0L&&
        (archiveCanReopen||player?.isCurrentMediaItemSeekable==true)

    private fun lookupNextArchive(channel:TvChannel,programme:TvProgramme){
        val mode=loadedMode
        val token=++archiveGuideGeneration
        archiveGuideCheckedAt=SystemClock.elapsedRealtime()
        if(archiveByTime){
            val now=System.currentTimeMillis()
            val zone=java.util.TimeZone.getDefault()
            archiveNextProgramme=TimeArchivePolicy.next(channel,programme,now,zone)
            archiveManualNext=archiveNextProgramme
            archiveManualPrevious=TimeArchivePolicy.previous(channel,programme,now,zone)
            return
        }
        if(mode.isBlank()||guideLookup.isShutdown)return
        guideLookup.execute{
            val rows=GuideJobs.readFor(applicationContext,mode,channel)
            val now=System.currentTimeMillis()
            val previousManual=ArchiveBoundaryPolicy.adjacent(rows,programme,-1)
            val nextManual=ArchiveBoundaryPolicy.adjacent(rows,programme,1)
            val next=rows.asSequence().filter{it.startMs>programme.startMs&&it.stopMs<=now}
                .filter{it.startMs in (programme.stopMs-2000L)..(programme.stopMs+30_000L)}
                .minByOrNull{it.startMs}
                ?.takeIf{IptvData.archiveSources(channel,it,now).isNotEmpty()}
            main.post{
                if(!isDestroyed&&archive&&archiveGuideGeneration==token&&playing===channel&&playingArchiveProgramme===programme){
                    archiveNextProgramme=next
                    archiveManualPrevious=previousManual
                    archiveManualNext=nextManual
                    if(player?.playbackState==Player.STATE_ENDED)advanceArchiveIfReady(ended=true)
                }
            }
        }
    }

    private fun advanceArchiveIfReady(ended:Boolean=false){
        val p=player?:return
        val channel=playing?:return
        val current=playingArchiveProgramme?:return
        if(archiveWindowAtReady==null)return
        val position=archiveWindowStart(p)+p.currentPosition
        val next=archiveNextProgramme
        if(next==null){
            if(position>=archiveLength()-30_000L&&SystemClock.elapsedRealtime()-archiveGuideCheckedAt>=60_000L)
                lookupNextArchive(channel,current)
            return
        }
        val offset=next.startMs-current.startMs
        // A continuous archive already contains the next programme. Relabel
        // the same window without interrupting audio or reopening the stream.
        if(!ended&&(!p.isCurrentMediaItemDynamic||position<offset))return
        if(ended&&archiveCanReopen&&position+2_000L<archiveLength())return
        clearArchivePosition()
        if(ended){
            open(channel,next,explicitArchiveStart=0L,timeArchive=archiveByTime)
            return
        }
        cancelHiddenSeek()
        playbackPanel?.cancelTimelinePreview()
        playingArchiveProgramme=next
        archiveNextProgramme=null
        archiveManualPrevious=null;archiveManualNext=null
        archiveRequestBase-=offset
        archiveStartMs=(position-offset).coerceAtLeast(0L)
        archiveBookmarkKey=bookmarkKey(channel,next,archiveByTime)
        now.text=channel.name+" · "+next.title
        lookupNextArchive(channel,next)
        updatePlaybackPanel()
    }

    private fun jumpArchive(ms:Long,playAfter:Boolean?=null,animateVisual:Boolean=false,manualBoundary:Boolean=false):Boolean {
        val p=player?:return false
        if(!canSeekArchive())return false
        val shouldPlay=playAfter?:if(archiveWindowAtReady==null)archivePlayAtReady else p.playWhenReady
        if(manualBoundary){
            val channel=playing
            val current=playingArchiveProgramme
            val sourceIndex=sources.getOrNull(activeSource)?.second
            if(channel!=null&&current!=null&&sourceIndex!=null){
                val move=ArchiveBoundaryPolicy.resolve(channel,current,ms,archiveManualPrevious,archiveManualNext,
                    System.currentTimeMillis(),sourceIndex,archiveByTime)
                if(move!=null){
                    // Continuous seekable windows may already contain the requested timestamp.
                    val local=ArchiveTimelineRules.inWindow(ms,archiveWindowStart(p),p.duration)
                    val newSource=move.sources.indexOfFirst{it.second==sourceIndex}
                    if(archiveWindowAtReady!=null&&p.isCurrentMediaItemDynamic&&p.isCurrentMediaItemSeekable&&local!=null&&newSource>=0){
                        saveArchivePosition()
                        val offset=move.programme.startMs-current.startMs
                        playingArchiveProgramme=move.programme
                        archiveBookmarkKey=bookmarkKey(channel,move.programme,archiveByTime)
                        archiveNextProgramme=null;archiveManualPrevious=null;archiveManualNext=null
                        archiveRequestBase-=offset;archiveStartMs=move.offset
                        sources=move.sources;activeSource=newSource
                        now.text=channel.name+" · "+move.programme.title
                        p.seekTo(local)
                        if(shouldPlay){p.setAudioAttributes(playbackAudio,true);p.play()}else p.pause()
                        lookupNextArchive(channel,move.programme);updatePlaybackPanel()
                    }else open(channel,move.programme,explicitArchiveStart=move.offset,allowInProgressArchive=true,
                        timeArchive=archiveByTime,boundaryMove=move,archivePlayAfter=shouldPlay)
                    return true
                }
            }
        }
        val target=ArchiveTimelineRules.target(ms,archiveDisplayLength())
        val windowStart=archiveWindowStart(p)
        archiveStartMs=target
        val local=ArchiveTimelineRules.inWindow(target,windowStart,p.duration)
        if(archiveWindowAtReady!=null&&p.isCurrentMediaItemSeekable&&local!=null){
            if(animateVisual)playbackPanel?.animateManualSeek(target)
            p.seekTo(local)
            if(shouldPlay){p.setAudioAttributes(playbackAudio,true);p.play()} else p.pause()
        }else if(archiveCanReopen){
            if(animateVisual)playbackPanel?.animateManualSeek(target)
            retried=false
            playSource(activeSource,target,shouldPlay)
        }else return false
        updatePlaybackPanel()
        return true
    }

    private fun seekArchive(relative:Long){
        if(!archive)return
        if(relative==0L)clearArchivePosition()
        val target=if(relative==0L)0L else archivePosition()+relative
        if(!jumpArchive(target,animateVisual=relative!=0L,manualBoundary=relative!=0L))toast("Этот источник не даёт перематывать запись",NoticeTone.WARNING)
    }
    private fun chooseStream(){
        val c=playing?:return
        if(sources.isEmpty())return
        if(playerFullscreen){showRemoteStreams(RemoteDock.BOTTOM);return}
        val labels=sources.mapIndexed { i,p -> IptvData.streamLabel(c,p.second)+(if(i==activeSource)" · текущий" else "")}
        AlertDialog.Builder(this).setTitle(c.name).setAdapter(pickerRows(labels)){_, i->val target=archivePosition().takeIf{archive};saveArchivePosition()
            retried=false;liveRecovery.reset();playSource(i,target)}
            .setNegativeButton("Назад",null).showWithRemote()
    }
    private fun resolveGuideLogo(c:TvChannel,deliver:(String?)->Unit){
        val key=loadedMode
        if(key.isBlank()||guideLookup.isShutdown){deliver(null);return}
        guideLookup.execute{
            val preview=GuideJobs.previewRevision(key)
            val logo=GuideJobs.logoFor(applicationContext,key,c)
            if(!isDestroyed)main.post{
                if(!isDestroyed&&key==loadedMode)
                    deliver(logo.takeIf{preview==GuideJobs.previewRevision(key)})
            }
        }
    }
    // Ordinary logo/network policy is independent of the selected EPG source.
    private fun invalidateVisibleLogos(){
        if(!playerFullscreen&&::screen.isInitialized){
            val displayed=grid
            if(displayed!=null)displayed.refreshVisibleGuideMetadata()
            else if(::shelves.isInitialized)refreshVisibleShelfLogos(shelves)
        }
    }
    private fun syncOfflineTransferPolicy(refreshVisible:Boolean=true):Boolean{
        val unlocked=TvLogoLoader.setNetworkAllowed(GuideUiPolicy.logosAllowed(restoreCommitInProgress))
        if(unlocked&&refreshVisible)invalidateVisibleLogos()
        return unlocked
    }
    private fun allowQuickGuide(key:String)=isBuiltInMode(key)&&guideChoice(settingsValue())==0&&!restoreCommitInProgress

    private fun cachedProgramme(c:TvChannel,deliver:(TvProgramme?)->Unit){
        val key=loadedMode
        if(key.isBlank()||guideLookup.isShutdown){deliver(null);return}
        fun report(p:TvProgramme?,previewVersion:Long?=null){
            if(!isDestroyed)main.post{if(!isDestroyed&&key==loadedMode&&
                (previewVersion==null||(guideProgrammePreviewEnabled()&&previewVersion==GuideJobs.programmePreviewRevision(key))))deliver(p)}
        }
        guideLookup.execute{
            val now=System.currentTimeMillis()
            val committed=GuideJobs.readFor(applicationContext,key,c).firstOrNull{it.startMs<=now&&it.stopMs>now}
            val previewVersion=if(guideProgrammePreviewEnabled())GuideJobs.programmePreviewRevision(key)else null
            val found=committed?:previewVersion?.let{GuideJobs.previewProgrammes(key,c).firstOrNull{it.startMs<=now&&it.stopMs>now}}
            if(found!=null||!allowQuickGuide(key)){
                report(found,if(committed==null&&found!=null)previewVersion else null)
            }else{
                try{
                    quickGuideWorker.execute{
                        val at=System.currentTimeMillis()
                        val quick=StandardGuide.fetch(c).firstOrNull{it.startMs<=at&&it.stopMs>at}
                        report(quick)
                    }
                }catch(_:java.util.concurrent.RejectedExecutionException){report(null)}
            }
        }
    }

    private fun showProgrammeSearch(initialQuery:String="",initialFilter:ProgrammeFilter=ProgrammeFilter.ALL){
        val content=vbox()
        val field=EditText(this).apply{
            hint="Канал или передача";setSingleLine()
            filters=arrayOf(android.text.InputFilter.LengthFilter(100))
            setTextColor(Color.WHITE);setHintTextColor(subtle)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            background=dialogControlBackground();setPaddingRelative(px(12),0,px(12),0)
            setText(initialQuery);setSelection(length())
        }
        content.addView(field,LinearLayout.LayoutParams(-1,px(46)))
        val filter=remoteReadySpinner("Когда идёт передача").apply{
            adapter=spinnerLabels(ProgrammeFilter.entries.map{it.label})
            setSelection(initialFilter.ordinal)
        }
        val controls=hrow()
        controls.addView(filter,LinearLayout.LayoutParams(0,px(42),1f))
        content.addView(controls)
        val status=text("",13f,true).apply{maxLines=2;setPadding(px(6),px(4),px(6),px(5))}
        content.addView(status)
        val resultList=dockList().apply{setItemsCanFocus(false)}
        val cap=(resources.displayMetrics.heightPixels*.44f).toInt().coerceIn(px(112),px(340))
        content.addView(resultList,LinearLayout.LayoutParams(-1,cap))
        val dlg=remoteModal("Поиск по телепрограмме",content)
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val mode=loadedMode
        val channels=visibleChannels().toList()
        val fmt=SimpleDateFormat("dd.MM HH:mm",Locale.getDefault())
        var rows=emptyList<ProgrammeSearchHit>()
        var generation=0
        fun render(data:List<ProgrammeSearchHit>,truncated:Boolean){
            rows=data
            status.text=when{
                truncated->"Первые 160 результатов. Уточни запрос."
                rows.isEmpty()->"Ничего не найдено в скачанной телепрограмме."
                else->"Найдено: "+rows.size
            }
            resultList.adapter=object:BaseAdapter(){
                override fun getCount()=data.size
                override fun getItem(i:Int)=data[i]
                override fun getItemId(i:Int)=i.toLong()
                override fun getView(i:Int,view:View?,parent:ViewGroup):View{
                    val hit=data[i];val p=hit.item
                    return dockRow(view,p?.title?:hit.channel.name).apply{
                        maxLines=3;minHeight=px(65)
                        val cue=programmeActionLabel(hit)
                        text=if(p==null)hit.channel.name+" · "+cue
                            else p.title+"\n"+hit.channel.name+" · "+fmt.format(Date(p.startMs))+" · "+cue
                    }
                }
            }
        }
        fun search(now:Boolean=false){
            programmeSearchPending?.let(main::removeCallbacks)
            programmeSearchJob?.cancel(true)
            val q=field.text.toString().trim()
            val part=ProgrammeFilter.entries[filter.selectedItemPosition.coerceIn(0,ProgrammeFilter.entries.lastIndex)]
            val stamp=++generation
            if(q.isEmpty()&&part==ProgrammeFilter.ALL){
                rows=emptyList();resultList.adapter=null
                status.text="Введи название или выбери фильтр. Поиск работает по скачанной программе."
                return
            }
            rows=emptyList();resultList.adapter=null
            status.text="Ищу в скачанной программе…"
            val call=Runnable{
                if(!dlg.isShowing||isDestroyed||programmeSearchWorker.isShutdown)return@Runnable
                programmeSearchJob=programmeSearchWorker.submit{
                    val found=GuideJobs.searchDownloaded(applicationContext,mode,channels,q,part,System.currentTimeMillis()){
                        Thread.currentThread().isInterrupted
                    }
                    main.post{
                        if(dlg.isShowing&&remoteDialog===dlg&&stamp==generation&&!isDestroyed&&loadedMode==mode)
                            render(found.first,found.second)
                    }
                }
            }
            programmeSearchPending=call
            if(now)call.run() else main.postDelayed(call,325L)
        }
        fun hideSearchKeyboard(){
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(field.windowToken,0)
        }
        resultList.setOnItemClickListener { _,_,index,_ ->
            val hit=rows.getOrNull(index)?:return@setOnItemClickListener
            val p=hit.item
            when(if(p==null)ProgrammeAction.CHANNEL else programmeAction(hit.channel,p,System.currentTimeMillis())){
                ProgrammeAction.CHANNEL,ProgrammeAction.LIVE->{hideSearchKeyboard();dlg.dismiss();activateCatalogChannel(hit.channel)}
                ProgrammeAction.ARCHIVE->{hideSearchKeyboard();dlg.dismiss();open(hit.channel,p)}
                ProgrammeAction.LATER->p?.let{addWatchLater(hit.channel,it)}
                ProgrammeAction.UNAVAILABLE->p?.let{
                    val q=field.text.toString()
                    val f=ProgrammeFilter.entries[filter.selectedItemPosition.coerceAtLeast(0)]
                    hideSearchKeyboard()
                    showProgrammeDetails(hit.channel,it,RemoteDock.END){showProgrammeSearch(q,f)}
                }
            }
        }
        resultList.setOnItemLongClickListener { _,_,index,_ ->
            val hit=rows.getOrNull(index)?:return@setOnItemLongClickListener false
            val p=hit.item?:return@setOnItemLongClickListener false
            val q=field.text.toString()
            val f=ProgrammeFilter.entries[filter.selectedItemPosition.coerceAtLeast(0)]
            hideSearchKeyboard()
            showProgrammeDetails(hit.channel,p,RemoteDock.END){showProgrammeSearch(q,f)}
            true
        }
        val go=button("Найти"){hideSearchKeyboard();search(true)}
        controls.addView(go,LinearLayout.LayoutParams(-2,px(42)).apply{marginStart=px(6)})
        field.setOnEditorActionListener { _,id,_ ->
            if(id==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){hideSearchKeyboard();search(true);true}else false
        }
        field.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int)=search()
            override fun afterTextChanged(s:android.text.Editable?)=Unit
        })
        filter.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long)=search()
        }
        search()
    }

    private fun programmeActionLabel(hit:ProgrammeSearchHit)=hit.action.label

    /** Fallback only: a local time selector, not generated schedule. */
    private fun showTimeArchive(c:TvChannel,dock:RemoteDock,onBack:(()->Unit)?,returnArrow:Int,restoredDate:DockCursor?=null):Boolean {
        val zone=java.util.TimeZone.getDefault()
        val initialNow=System.currentTimeMillis()
        val dates=TimeArchivePolicy.days(c,initialNow,zone)
        if(dates.isEmpty())return false
        val title="Архив по времени (нет телепрограммы)"
        fun heading(v:TextView){v.maxLines=2;v.textSize=15f}
        fun backFromDates(){remoteDialog?.dismiss();onBack?.invoke()}
        fun showHours(day:TimeArchivePolicy.Day,dayCursor:DockCursor){
            val blocks=TimeArchivePolicy.blocks(c,day,System.currentTimeMillis(),zone).asReversed()
            if(blocks.isEmpty()){
                toast("Архив на эту дату уже недоступен",NoticeTone.WARNING)
                return
            }
            val options=dockList().apply{
                adapter=object:BaseAdapter(){
                    override fun getCount()=blocks.size
                    override fun getItem(i:Int)=blocks[i]
                    override fun getItemId(i:Int)=blocks[i].startMs
                    override fun getView(i:Int,reuse:View?,parent:ViewGroup):View=
                        dockRow(reuse,TimeArchivePolicy.blockLabel(blocks[i],zone)).apply{
                            setTextColor(Color.rgb(255,182,96))
                            compoundDrawablePadding=px(6)
                            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.archive_film,0,0,0)
                        }
                }
            }
            fun dateBack(){showTimeArchive(c,dock,onBack,returnArrow,dayCursor)}
            fun choose(i:Int){
                val block=blocks.getOrNull(i)?:return
                val fresh=TimeArchivePolicy.refreshBlock(c,block,System.currentTimeMillis())
                if(fresh==null){toast("Этот отрезок уже недоступен",NoticeTone.WARNING);dateBack();return}
                val p=TimeArchivePolicy.programme(c,fresh,zone)
                remoteDialog?.dismiss()
                open(c,p,allowInProgressArchive=true,timeArchive=true)
            }
            options.setOnItemClickListener{_,_,i,_->choose(i)}
            val content=vbox().apply{
                addView(text(c.name+" · "+TimeArchivePolicy.dateLabel(day.startMs,zone),14f).apply{setPadding(px(4),0,px(4),px(4))})
                addView(options,LinearLayout.LayoutParams(-1,0,1f))
            }
            val dialog=remoteModal(title,content,dockListHeight(blocks.size+1,dock),dock,onBack={dateBack()},
                onHeading=::heading,
                swipeAction={dir,_,_->if(dir<0){dateBack();true}else false},
                keyAction={code->when(code){returnArrow->{dateBack();true};else->false}})
            if(dialog.isShowing)options.restore(DockCursor(0))
        }
        val options=dockList().apply{
            adapter=object:BaseAdapter(){
                override fun getCount()=dates.size
                override fun getItem(i:Int)=dates[i]
                override fun getItemId(i:Int)=dates[i].startMs
                override fun getView(i:Int,reuse:View?,parent:ViewGroup):View=
                    dockRow(reuse,TimeArchivePolicy.dateLabel(dates[i].startMs,zone))
            }
        }
        fun choose(i:Int){dates.getOrNull(i)?.let{showHours(it,options.cursor())}}
        options.setOnItemClickListener{_,_,i,_->choose(i)}
        val content=vbox().apply{
            addView(text(c.name+" · даты по сроку архива в плейлисте",14f).apply{setPadding(px(4),0,px(4),px(4))})
            addView(options,LinearLayout.LayoutParams(-1,0,1f))
        }
        val dialog=remoteModal(title,content,dockListHeight(dates.size+1,dock),dock,onBack=onBack,onHeading=::heading,
            swipeAction={dir,_,_->if(dir<0){backFromDates();true}else false},
            keyAction={code->when(code){returnArrow->{backFromDates();true};else->false}})
        if(dialog.isShowing)options.restore(restoredDate?:DockCursor(0))
        return true
    }

    private fun showGuide(channel:TvChannel?=playing,dock:RemoteDock=RemoteDock.END,onBack:(()->Unit)?=null,
        returnArrow:Int=exitArrow(dock)){
        val c=channel?:run{toast("Сначала выбери канал");return}
        val key=loadedMode
        val title=c.name+" · Программа"
        val goBack:(Int)->Boolean = { code ->
            if(code==returnArrow&&onBack!=null){remoteDialog?.dismiss();onBack();true}else false
        }
        val pending=remoteModal(title,text("Загружаю программу…",15f).apply{
            setPadding(px(6),px(6),px(6),px(8))
        },dock=dock,onBack=onBack,keyAction=goBack)
        if(guideLookup.isShutdown)return
        guideLookup.execute{
            val saved=GuideJobs.readFor(applicationContext,key,c)
            val items=if(saved.isNotEmpty())saved else if(allowQuickGuide(key))StandardGuide.fetch(c)else emptyList()
            main.post{
                if(isDestroyed||remoteDialog!==pending||!pending.isShowing)return@post
                val nowMs=System.currentTimeMillis()
                val window=items.sortedBy{it.startMs}.filter{it.stopMs>=nowMs-7*86_400_000L}
                val cursor=window.indexOfFirst{it.stopMs>nowMs}.let{if(it<0)window.size else it}
                val first=(cursor-220).coerceAtLeast(0)
                val rows=window.subList(first,(first+300).coerceAtMost(window.size))
                if(rows.isEmpty()){
                    if(showTimeArchive(c,dock,onBack,returnArrow))return@post
                    remoteModal(title,text("Нет расписания для канала. Эфир по-прежнему доступен.",15f).apply{
                        setPadding(px(6),px(6),px(6),px(10))
                    },dock=dock,onBack=onBack,keyAction=goBack)
                    return@post
                }
                fun renderGuide(restored:DockCursor?){
                    val fmt=SimpleDateFormat("dd.MM HH:mm",Locale.getDefault())
                    val referenceTime=System.currentTimeMillis()
                    val archiveFlags=rows.map{p->IptvData.archiveSources(c,p,referenceTime).isNotEmpty()}
                    val initialRow=rows.indexOfFirst{it.startMs<=referenceTime&&referenceTime<it.stopMs}
                        .let{if(it>=0)it else archiveFlags.indexOfLast{it}.takeIf{it>=0}?:0}
                    val options=dockList().apply{
                        adapter=object:BaseAdapter(){
                            override fun getCount()=rows.size
                            override fun getItem(i:Int)=rows[i]
                            override fun getItemId(i:Int)=i.toLong()
                            override fun getView(i:Int,reuse:View?,parent:ViewGroup):View{
                                val p=rows[i]
                                val has=archiveFlags[i]
                                return dockRow(reuse,fmt.format(Date(p.startMs))+"  "+p.title).apply{
                                    setTextColor(if(has)Color.rgb(255,182,96)else if(p.stopMs<=referenceTime)subtle else Color.WHITE)
                                    compoundDrawablePadding=px(6)
                                    setCompoundDrawablesRelativeWithIntrinsicBounds(if(has)R.drawable.archive_film else 0,0,0,0)
                                    contentDescription=if(has)text.toString()+", воспроизвести запись" else text
                                }
                            }
                        }
                    }
                    fun details(index:Int){
                        val p=rows.getOrNull(index)?:return
                        val saved=options.cursor().let{if(it.row==index)it else DockCursor(index)}
                        showProgrammeDetails(c,p,dock,returnArrow){renderGuide(saved)}
                    }
                    options.setOnItemClickListener { _,_,i,_ ->
                        val p=rows.getOrNull(i)?:return@setOnItemClickListener
                        // Re-evaluate the selected row; it may have finished while the guide was open.
                        if(IptvData.archiveSources(c,p,System.currentTimeMillis()).isNotEmpty()){
                            remoteDialog?.dismiss();open(c,p)
                        }else details(i)
                    }
                    val dialog=remoteModal(title,options,dockListHeight(rows.size,dock),dock,onBack=onBack,
                        swipeAction={dir,x,y->
                            if(dir<0){remoteDialog?.dismiss();onBack?.invoke()}
                            else details(dockTouchRow(options,x,y,options.cursor().row))
                            true
                        },
                        keyAction={code->when{
                            code==KeyEvent.KEYCODE_DPAD_RIGHT->{details(options.cursor().row);true}
                            code==returnArrow->goBack(code)
                            else->false
                        }})
                    if(dialog.isShowing)options.restore(restored?:DockCursor(initialRow))
                }
                renderGuide(null)
            }
        }
    }

    private fun showProgrammeDetails(c:TvChannel,p:TvProgramme,dock:RemoteDock,returnArrow:Int=exitArrow(dock),onBack:()->Unit){
        val timestamp=System.currentTimeMillis()
        val past=IptvData.archiveSources(c,p,timestamp).isNotEmpty()
        val live=ArchiveTimelineRules.isAiring(p.startMs,p.stopMs,timestamp)
        val restart=live&&IptvData.archiveSources(c,p,timestamp,allowInProgress=true).isNotEmpty()
        val time=SimpleDateFormat("dd.MM HH:mm",Locale.getDefault())
        val body=text(time.format(Date(p.startMs))+" · "+time.format(Date(p.stopMs))+
            "\n\n"+(p.description?.takeIf{it.isNotBlank()}?:"В телепрограмме нет описания."),15f).apply{
            setPadding(px(6),px(4),px(6),px(7));setLineSpacing(px(2).toFloat(),1f)
        }
        val scroll=object:ScrollView(this){
            override fun onMeasure(w:Int,h:Int){
                if(playerFullscreen&&(dock==RemoteDock.START||dock==RemoteDock.END)&&
                    View.MeasureSpec.getMode(h)==View.MeasureSpec.EXACTLY){
                    super.onMeasure(w,h)
                    return
                }
                val max=px(if(dock==RemoteDock.TOP||dock==RemoteDock.BOTTOM)144 else 232)
                val cap=minOf(max,(resources.displayMetrics.heightPixels*.42f).toInt()).coerceAtLeast(px(48))
                val limit=if(View.MeasureSpec.getMode(h)==View.MeasureSpec.UNSPECIFIED)cap else minOf(cap,View.MeasureSpec.getSize(h))
                super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(limit,View.MeasureSpec.AT_MOST))
            }
        }.apply{addView(body)}
        fun back(){remoteDialog?.dismiss();onBack()}
        var restartFocus:Button?=null
        var liveFocus:Button?=null
        val side=dock==RemoteDock.START||dock==RemoteDock.END
        val content=vbox().apply{
            addView(scroll,if(playerFullscreen&&side)LinearLayout.LayoutParams(-1,0,1f) else LinearLayout.LayoutParams(-1,-2))
            if(p.startMs>timestamp)addView(button("Смотреть позже"){
                addWatchLater(c,p)
            },LinearLayout.LayoutParams(-1,-2))
            if(past)addView(button("Смотреть запись"){
                remoteDialog?.dismiss();open(c,p)
            },LinearLayout.LayoutParams(-1,-2))
            if(restart){
                val action=button("Смотреть сначала"){
                    if(IptvData.archiveSources(c,p,System.currentTimeMillis(),allowInProgress=true).isEmpty()){
                        toast("Начало передачи пока недоступно. Можно смотреть эфир.",NoticeTone.WARNING)
                    }else{
                        remoteDialog?.dismiss()
                        open(c,p,explicitArchiveStart=0L,allowInProgressArchive=true)
                    }
                }
                restartFocus=action
                addView(action,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=px(6)})
            }
            if(live){
                val action=button("Смотреть эфир"){remoteDialog?.dismiss();open(c)}
                liveFocus=action
                addView(action,LinearLayout.LayoutParams(-1,-2))
            }
        }
        restartFocus?.let{first->liveFocus?.let{second->
            first.id=View.generateViewId();second.id=View.generateViewId()
            first.nextFocusDownId=second.id;second.nextFocusUpId=first.id
        }}
        val dlg=remoteModal(p.title,content,dock=dock,onBack=onBack,
            swipeAction={dir,_,_->if(dir<0){back();true}else false},
            keyAction={code->if(code==returnArrow){back();true}else false})
        val initial=restartFocus?:liveFocus
        val useRemote=!usesTouch()||dispatchingScreenRemote&&controlMode()!=1
        if(initial!=null&&useRemote)initial.post{
            if(dlg.isShowing&&remoteDialog===dlg){initial.requestFocusFromTouch();initial.requestFocus()}
        }
    }

    override fun onKeyDown(code:Int,event:KeyEvent):Boolean{
        if(event.repeatCount==0){
            if(code==KeyEvent.KEYCODE_GUIDE){showGuide();return true}
            if(code==KeyEvent.KEYCODE_CHANNEL_UP||code==KeyEvent.KEYCODE_CHANNEL_DOWN){
                val scope=currentChannelOrder()
                val old=scope.indexOf(playing);if(scope.isNotEmpty())open(scope[(old+(if(code==KeyEvent.KEYCODE_CHANNEL_UP||old<0)1 else -1)+scope.size)%scope.size])
                return true
            }
        }
        return super.onKeyDown(code,event)
    }
    @Deprecated("DPAD back for TV")
    override fun onBackPressed() {
        val now=android.os.SystemClock.elapsedRealtime()
        when {
            remoteDialog?.isShowing==true -> {lastExitBackAt=0;remoteDialog?.dismiss()}
            playerFullscreen && nowNextOverlay!=null -> {lastExitBackAt=0;dismissNowNext(true)}
            playerFullscreen && customControlsVisible() && playbackPanel?.timelineFocused()==true -> {
                lastExitBackAt=0;playbackPanel?.focusPrimary();renewControlsDeadline()
            }
            playerFullscreen && customControlsVisible() -> {lastExitBackAt=0;hideCustomControls()}
            playerFullscreen && (archive||channelRemote()) && controllerVisible -> {lastExitBackAt=0;video.hideController()}
            playerFullscreen -> setFullscreen(false)
            grid?.closeMenu()==true -> lastExitBackAt=0
            playing!=null -> {lastExitBackAt=0;stopInlinePlayback()}
            lastExitBackAt!=0L&&now-lastExitBackAt<=2500L -> {
                lastExitBackAt=0
                if(cfg.getBoolean("minimize_instead_of_exit",false))moveTaskToBack(true)
                else finishAndRemoveTask()
            }
            else -> {lastExitBackAt=now;toast("Нажми «Назад» ещё раз, чтобы выйти")}
        }
    }
    private fun clearNotice(){
        main.removeCallbacks(dismissNotice)
        val current=noticeView ?: return
        noticeView=null
        current.animate().cancel()
        (current.parent as? ViewGroup)?.removeView(current)
    }

    private fun slideNoticeOut(){
        val current=noticeView ?: return
        current.animate().translationX((current.width+px(28)).toFloat()).alpha(0f).setDuration(210L)
            .withEndAction {
                if(noticeView===current)noticeView=null
                (current.parent as? ViewGroup)?.removeView(current)
            }.start()
    }

    private fun toast(msg:String,tone:NoticeTone=NoticeTone.NORMAL) {
        if(isDestroyed||!allowPlay)return
        clearNotice()
        val dialogContent=listOf(remoteDialog,settingsDialog)
            .firstOrNull{it?.isShowing==true}?.window?.findViewById<FrameLayout>(android.R.id.content)
        val root=dialogContent ?: fullscreenRoot ?: findViewById<FrameLayout>(android.R.id.content) ?: return
        val border=when(tone){
            NoticeTone.NORMAL -> tint(colors.surface,colors.secondary,.53f)
            NoticeTone.WARNING -> 0xFFFFBA59.toInt()
            NoticeTone.ERROR -> 0xFFFF777C.toInt()
        }
        val bg=when(tone){
            NoticeTone.NORMAL -> colors.surface
            NoticeTone.WARNING -> 0xFF382B18.toInt()
            NoticeTone.ERROR -> 0xFF47262B.toInt()
        }
        val prefix=when(tone){NoticeTone.NORMAL -> "";NoticeTone.WARNING -> "Важно: ";NoticeTone.ERROR -> "Ошибка: "}
        val notice=text(prefix+msg,15f).apply {
            setPadding(px(14),px(10),px(14),px(10))
            maxWidth=minOf(px(330),(root.width.takeIf{it>0}?:resources.displayMetrics.widthPixels)-px(30)).coerceAtLeast(px(135))
            background=frame(bg,13,border)
            elevation=px(8).toFloat()
            isFocusable=false
            isClickable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            alpha=0f
        }
        root.addView(notice,FrameLayout.LayoutParams(-2,-2,Gravity.END or Gravity.BOTTOM).apply{
            marginEnd=px(14);marginStart=px(14)
            bottomMargin=px(if(dialogContent==null&&playerFullscreen&&customControlsVisible())120 else 20)
        })
        noticeView=notice
        notice.post {
            if(noticeView!==notice||!notice.isAttachedToWindow)return@post
            notice.translationX=(notice.width+px(24)).toFloat()
            notice.animate().translationX(0f).alpha(1f).setDuration(250L).start()
        }
        main.postDelayed(dismissNotice,if(tone==NoticeTone.ERROR)6000L else 4200L)
    }
}


