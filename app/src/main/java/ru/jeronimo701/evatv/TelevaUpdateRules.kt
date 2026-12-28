package ru.jeronimo701.evatv

import java.net.URI

internal object TelevaUpdateRules {
    const val API="https://api.github.com/repos/jeronimo701/Televa/releases/latest"
    const val CAP=128L*1024*1024
    fun isStableInstall(packageName:String)=packageName=="ru.jeronimo701.evatv"
    private val stable=Regex("[vV]?([0-9]{1,5})[.]([0-9]{1,5})[.]([0-9]{1,5})")
    private val releaseHosts=setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com",
        "github-releases.githubusercontent.com")
    private val sha256=Regex("sha256:([a-fA-F0-9]{64})")

    fun version(name:String)=stable.matchEntire(name.trim())?.groupValues?.drop(1)?.map(String::toInt)
    fun newer(remote:String,current:String):Boolean{
        val a=version(remote)?:return false
        val b=version(current)?:return false
        for(i in 0..2)if(a[i]!=b[i])return a[i]>b[i]
        return false
    }
    fun assetName(tag:String)=version(tag)?.let{ "Televa-"+it.joinToString(".")+".apk" }
    fun assetUrl(tag:String,name:String,raw:String):Boolean{
        if(assetName(tag)!=name)return false
        val uri=runCatching{URI(raw)}.getOrNull()?:return false
        return https(uri)&&uri.host.equals("github.com",true)&&uri.rawQuery==null&&
            uri.rawPath=="/jeronimo701/Televa/releases/download/$tag/$name"
    }
    private fun https(uri:URI)=uri.scheme.equals("https",true)&&uri.userInfo==null&&uri.fragment==null&&
        (uri.port==-1||uri.port==443)
    fun allowedRedirect(uri:URI)=https(uri)&&uri.host?.lowercase(java.util.Locale.ROOT) in releaseHosts
    fun checksum(value:String?):String?=value?.let{sha256.matchEntire(it)?.groupValues?.get(1)?.lowercase(java.util.Locale.ROOT)}
    fun isUpdate(installedId:String,candidateId:String,installedVersion:Long,candidateVersion:Long,
                 installedSigners:Set<String>,candidateSigners:Set<String>,allowSame:Boolean=false):Boolean =
        installedId==candidateId&&(candidateVersion>installedVersion||allowSame&&candidateVersion==installedVersion)&&
            installedSigners.isNotEmpty()&&installedSigners==candidateSigners
}
