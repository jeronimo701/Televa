package ru.jeronimo701.evatv

import java.net.URI
import java.util.Locale

/** Exact origins and redirects shared by the download and the lightweight availability check. */
internal object GuideHttpPolicy {
    const val LOGANET = "https://iptvx.one/EPG"
    const val IPTVX_DOWNLOAD = "https://doas.top/epg.xml.gz"
    const val ACCEPT = "application/gzip, application/xml, text/xml, application/octet-stream, */*"
    val redirects = setOf(301, 302, 303, 307, 308)
    private val epgOnePublicPaths = setOf(
        "/epg.xml", "/epg2.xml", "/epg.xml.gz", "/epg2.xml.gz",
        "/ru.xml.gz", "/ru2.xml.gz", "/rupp.xml.gz",
    )

    fun checkedUri(raw: String): URI? = runCatching {
        if (raw.length > 4096) null else URI(raw).takeIf {
            it.scheme?.lowercase(Locale.ROOT) in setOf("https", "http") && !it.host.isNullOrBlank() &&
                it.userInfo == null && it.fragment == null
        }
    }.getOrNull()

    fun redirect(from: URI, location: String?): URI? {
        if (location.isNullOrBlank() || location.length > 4096) return null
        val target = runCatching { checkedUri(from.resolve(location).toString()) }.getOrNull() ?: return null
        // Public own GitHub release only: exact named asset, same repo versioned
        // redirect, then the dedicated HTTPS signed asset endpoint. No generic cross-host grants.
        fun secureGithub(uri:URI)=uri.scheme.equals("https",true)&&(uri.port==-1||uri.port==443)&&uri.rawQuery==null
        val ownAsset=TelevaEpgPlan.files.firstOrNull { file ->
            val latest="/jeronimo701/Televa-EPG/releases/latest/download/$file"
            val versioned=Regex("/jeronimo701/Televa-EPG/releases/download/[A-Za-z0-9._-]+/"+Regex.escape(file))
            from.rawPath==latest||versioned.matches(from.rawPath.orEmpty())
        }
        if(ownAsset!=null&&from.host.equals("github.com",true)&&secureGithub(from)){
            val versioned=Regex("/jeronimo701/Televa-EPG/releases/download/[A-Za-z0-9._-]+/"+Regex.escape(ownAsset))
            if(target.host.equals("github.com",true)&&secureGithub(target)&&versioned.matches(target.rawPath.orEmpty()))return target
            if(target.host.equals("release-assets.githubusercontent.com",true)&&target.scheme.equals("https",true)&&
                (target.port==-1||target.port==443)&&target.rawPath.orEmpty().startsWith("/github-production-release-asset/"))return target
            return null
        }
        if (from.toString() == LOGANET && target.toString() == IPTVX_DOWNLOAD) return target
        val fromScheme = from.scheme.lowercase(Locale.ROOT)
        val targetScheme = target.scheme.lowercase(Locale.ROOT)
        // EPG.One serves these public, credential-free addresses via its regional host.
        // Keep the original URL; this exception applies only to the published XMLTV files
        // and lets the server pick the current archive URL on its own mirrors.
        val epgOneHosts = setOf("epg.one", "ru.epg.one", "cdn.epg.one")
        fun publicMirror(uri: URI, scheme: String): Boolean =
            uri.host.lowercase(Locale.ROOT) in epgOneHosts && uri.rawQuery == null &&
                (uri.port == -1 || uri.port == if (scheme == "https") 443 else 80)
        if (from.rawPath in epgOnePublicPaths && target.rawPath in epgOnePublicPaths &&
            publicMirror(from, fromScheme) && publicMirror(target, targetScheme) &&
            !target.host.equals(from.host, true)) return target
        if (!target.host.equals(from.host, true)) return null
        fun port(uri: URI, scheme: String) = if (uri.port >= 0) uri.port else if (scheme == "https") 443 else 80
        return when {
            targetScheme == fromScheme && port(target,targetScheme) == port(from,fromScheme) -> target
            targetScheme == "https" && fromScheme == "http" &&
                port(target,targetScheme) == 443 && port(from,fromScheme) == 80 -> target
            else -> null
        }
    }
}
