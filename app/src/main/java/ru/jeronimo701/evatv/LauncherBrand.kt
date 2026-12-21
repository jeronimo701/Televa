package ru.jeronimo701.evatv

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle

object LauncherBrand {
    private val entries=listOf(
        LaunchAmber::class.java,
        LaunchAmberMy::class.java,
        LaunchAmberOwn::class.java,
        LaunchArchive::class.java,
        LaunchArchiveMy::class.java,
        LaunchArchiveOwn::class.java,
        LaunchPixel::class.java,
        LaunchPixelMy::class.java,
        LaunchPixelOwn::class.java,
        LaunchOrbit::class.java,
        LaunchOrbitMy::class.java,
        LaunchOrbitOwn::class.java
    )
    val names=listOf("Телева","Моё ТВ","Своё ТВ")
    val icons=listOf(R.drawable.tv_icon_amber,R.drawable.tv_icon_archive,R.drawable.tv_icon_pixel,R.drawable.tv_icon_orbit)
    val banners=listOf(
        listOf(R.drawable.tv_banner_amber,R.drawable.tv_banner_amber_my,R.drawable.tv_banner_amber_own),
        listOf(R.drawable.tv_banner_archive,R.drawable.tv_banner_archive_my,R.drawable.tv_banner_archive_own),
        listOf(R.drawable.tv_banner_pixel,R.drawable.tv_banner_pixel_my,R.drawable.tv_banner_pixel_own),
        listOf(R.drawable.tv_banner_orbit,R.drawable.tv_banner_orbit_my,R.drawable.tv_banner_orbit_own)
    )

    fun switch(context:Context,icon:Int,name:Int):Boolean{
        if(icon !in icons.indices||name !in names.indices)return false
        val target=icon*names.size+name
        return runCatching{
            val pm=context.packageManager
            val components=entries.map { ComponentName(context,it) }
            val dka=PackageManager.DONT_KILL_APP
            val enabled=PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            val disabled=PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if(Build.VERSION.SDK_INT>=33){
                pm.setComponentEnabledSettings(components.mapIndexed{ index,component ->
                    PackageManager.ComponentEnabledSetting(component,if(index==target)enabled else disabled,dka)
                })
            }else {
                pm.setComponentEnabledSetting(components[target],enabled,dka)
                components.forEachIndexed { index,component ->
                    if(index!=target)pm.setComponentEnabledSetting(component,disabled,dka)
                }
            }
            true
        }.getOrDefault(false)
    }
}

abstract class LauncherEntry : Activity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

class LaunchAmber:LauncherEntry()
class LaunchAmberMy:LauncherEntry()
class LaunchAmberOwn:LauncherEntry()
class LaunchArchive:LauncherEntry()
class LaunchArchiveMy:LauncherEntry()
class LaunchArchiveOwn:LauncherEntry()
class LaunchPixel:LauncherEntry()
class LaunchPixelMy:LauncherEntry()
class LaunchPixelOwn:LauncherEntry()
class LaunchOrbit:LauncherEntry()
class LaunchOrbitMy:LauncherEntry()
class LaunchOrbitOwn:LauncherEntry()
