package ru.jeronimo701.evatv

import java.net.URI
import java.util.Locale

internal object LogoRedirectRules {
    private val epgOne = setOf("epg.one", "www.epg.one", "ru.epg.one", "cdn.epg.one")
    fun permitted(from: URI, to: URI): Boolean {
        val a = from.host?.lowercase(Locale.ROOT) ?: return false
        val b = to.host?.lowercase(Locale.ROOT) ?: return false
        val old = from.scheme?.lowercase(Locale.ROOT) ?: return false
        val new = to.scheme?.lowercase(Locale.ROOT) ?: return false
        if (new !in setOf("http","https") || to.userInfo != null || to.fragment != null || from == to) return false
        fun port(u: URI) = if (u.port != -1) u.port else if (u.scheme.equals("https",true)) 443 else 80
        // EPG.ONE sends its static, public PNGs to its HTTP-only mirror.
        // Permit only the same public PNG path, without query or credentials.
        if (a in epgOne && b == "ru.epg.one" && port(to) == 80 && new == "http" &&
            port(from) in setOf(80,443) && from.userInfo == null && from.rawQuery == null &&
            to.rawQuery == null && from.rawPath == to.rawPath &&
            to.rawPath.orEmpty().matches(Regex("/(?:img|img2)/[a-zA-Z0-9_.-]+[.]png"))) return true
        if (old == "https" && new != "https") return false
        if (a == b && old == new && port(from) == port(to)) return true
        if (new == "https" && port(to) == 443) return (a == b && old == "http" && port(from) == 80) ||
            (a in epgOne && b in epgOne && port(from) in setOf(80,443))
        return false
    }
}

internal object ArchivePlaybackRules {
    fun isArchivePlaceholder(host: String?): Boolean =
        host.equals("zabava-block-htvod.cdn.ngenix.net",ignoreCase=true)
}
