package com.khalsatorrent.cs3builder.network

import com.khalsatorrent.cs3builder.utils.Urls

/** Host-based ad / popup / redirect blocker used when "Block ads" is on. */
object AdBlocker {

    private val AD_HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "adnxs.com", "moatads.com", "adsafeprotected.com", "advertising.com", "amazon-adsystem.com",
        "outbrain.com", "taboola.com", "revcontent.com", "mgid.com", "criteo.com", "pubmatic.com",
        "popads.net", "popcash.net", "propellerads.com", "trafficjunky.com", "trafficjunky.net",
        "exoclick.com", "exosrv.com", "adsterra.com", "adsterratech.com", "hilltopads.net", "juicyads.com",
        "clicksor.com", "yllix.com", "plugrush.com", "traffichaus.com", "go2url.net", "redirectvoluum.com",
        "earnhub.net", "clkads.com", "onclick.io", "onclkds.com", "onclickads.net", "adf.ly", "bc.vc",
        "linkbucks.com", "shorte.st", "adfoc.us", "adcash.com", "a-ads.com", "realsrv.com", "bidgear.com",
        "highperformanceformat.com", "profitablegatecpm.com", "displayvertising.com", "adskeeper.com",
        "monetag.com", "galaksion.com", "clickadu.com", "zeydoo.com", "richpartners.co", "pushance.com",
        "dolohen.com", "acint.net", "betterads.co", "tsyndicate.com", "magsrv.com", "ad-maven.com", "admaven.com"
    )

    /** Whole words only: "track" is also in "soundtrack" and "offer" in "coffer". */
    private val REDIRECT_HINTS = Regex(
        "(?:^|[/?&=._-])(?:redirect|redir|click|go|track|tracking|tracker|aff|affiliate|smartlink|offer|offers|landing|lander|popunder)(?:[/?&=._-]|$)" +
            "|[?&](?:zoneid|aff_\\w+|clickid|click_id|subid|campaign_?id)="
    )

    fun isAd(url: String): Boolean {
        val host = Urls.host(url).ifEmpty { return false }
        return AD_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    fun looksLikeAdRedirect(url: String): Boolean {
        val afterHost = url.lowercase().substringAfter("://").let { it.substring(it.indexOfFirst { c -> c == '/' || c == '?' }.let { i -> if (i < 0) it.length else i }) }
        return isAd(url) || REDIRECT_HINTS.containsMatchIn(afterHost)
    }
}
