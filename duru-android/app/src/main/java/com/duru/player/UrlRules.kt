package com.duru.player

import java.net.URI

/** URL decisions, free of Android types so they can be unit tested on the JVM. */
object UrlRules {
    const val HOME = "https://m.youtube.com/"

    private val adDomains = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "2mdn.net",
    )
    private val adPaths = listOf("/pagead/", "/api/stats/ads")
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val link = Regex("https?://\\S+")

    private fun isOrUnder(host: String, domain: String) = host == domain || host.endsWith(".$domain")

    private fun isYouTube(host: String) = isOrUnder(host, "youtube.com")

    fun isAd(host: String?, path: String?): Boolean {
        val h = host?.lowercase() ?: return false
        if (adDomains.any { isOrUnder(h, it) }) return true
        return isYouTube(h) && adPaths.any { path.orEmpty().startsWith(it) }
    }

    /** Pages allowed inside the app: YouTube itself and Google's sign-in/consent pages. */
    fun opensInApp(scheme: String?, host: String?): Boolean {
        if (scheme?.lowercase() != "https") return false
        val h = host?.lowercase() ?: return false
        return isYouTube(h) || h == "youtu.be" ||
            h == "accounts.google.com" || h == "consent.google.com" ||
            // Sign-in sets cookies through the country domain, e.g. accounts.google.com.tr
            Regex("accounts\\.google\\.(com?\\.)?[a-z]{2}").matches(h)
    }

    /** Finds a YouTube link in opened or shared text and returns its mobile page, or null. */
    fun pageFor(text: String?): String? =
        link.findAll(text.orEmpty()).firstNotNullOfOrNull { toMobile(it.value) }

    private fun toMobile(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val query = uri.rawQuery
        return when {
            host == "youtu.be" -> {
                val id = uri.path.orEmpty().trim('/')
                if (!videoId.matches(id)) return null
                "${HOME}watch?v=$id" + if (query.isNullOrEmpty()) "" else "&$query"
            }
            host == "youtube.com" || host == "www.youtube.com" || host == "m.youtube.com" ->
                HOME + uri.rawPath.orEmpty().trimStart('/') +
                    if (query.isNullOrEmpty()) "" else "?$query"
            else -> null
        }
    }
}
