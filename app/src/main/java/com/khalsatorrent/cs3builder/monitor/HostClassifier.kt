package com.khalsatorrent.cs3builder.monitor

import com.khalsatorrent.cs3builder.utils.Urls

/** Sorts the hostnames an app looks up into the ones worth reverse engineering first. */
object HostClassifier {

    enum class Kind(val label: String, val rank: Int) {
        API("API", 0), MEDIA("Video / CDN", 1), APP("App", 2), AUTH("Login / config", 3),
        ADS("Ads / analytics", 4), SYSTEM("System", 5)
    }

    // Everything below is compared with whole domains or whole parts of a name. Looking for the
    // text anywhere made "pineapple.com" an Apple server and "vivotv.app" a phone maker's.

    /** A part of the host name that starts with one of these belongs to an ad or analytics network. */
    private val AD_NAMES = listOf(
        "doubleclick", "googlesyndication", "googleadservices", "googleads", "google-analytics", "googletagmanager", "app-measurement",
        "firebaselogging", "crashlytics", "appsflyer", "facebook", "fbcdn", "unityads", "unity3d", "applovin", "applvn", "ironsrc",
        "ironsource", "supersonicads", "vungle", "liftoff", "chartboost", "mopub", "inmobi", "pangle", "bytedance", "tiktokv", "mintegral",
        "rayjump", "admob", "adcolony", "onesignal", "amplitude", "mixpanel", "bugsnag", "newrelic", "nr-data", "datadoghq", "clevertap",
        "moengage", "webengage", "kochava", "tapjoy", "yandexadexchange", "appmetrica", "criteo", "taboola", "outbrain", "smaato", "startapp",
        "pubmatic", "rubiconproject", "openx", "scorecardresearch", "quantserve", "hotjar", "branchster"
    )
    private val AD_DOMAINS = listOf(
        "adjust.com", "adjust.io", "adjust.world", "branch.io", "app.link", "segment.io", "segment.com", "sentry.io", "singular.net",
        "yandex.net", "yandex.ru", "yandex.com", "adnxs.com", "adsrvr.org", "flurry.com", "comscore.com"
    )
    private val SYSTEM_DOMAINS = listOf(
        "googleapis.com", "gstatic.com", "android.com", "google.com", "gvt1.com", "gvt2.com", "ntp.org", "apple.com", "icloud.com",
        "msftconnecttest.com", "windowsupdate.com", "microsoft.com", "miui.com", "mi.com", "oppo.com", "vivo.com", "vivo.com.cn",
        "vivoglobal.com", "coloros.com", "realme.com", "oneplus.com", "oneplus.net"
    )
    /** Phone makers own many domains (samsungcloud.com, heytapmobile.com …). */
    private val SYSTEM_BRANDS = listOf("samsung", "xiaomi", "heytap", "oppomobile", "huawei", "hicloud", "dbankcloud")

    /** Google's hosting: the app's own files and backend, not Android talking to Google. */
    private val GOOGLE_MEDIA = listOf("storage.googleapis.com", "firebasestorage.googleapis.com", "commondatastorage.googleapis.com")
    private val GOOGLE_API = listOf("firestore.googleapis.com", "cloudfunctions.net", "run.app", "appspot.com", "firebaseio.com", "firebasedatabase.app")

    private val AUTH_NAMES = listOf("firebaseinstallations", "firebaseremoteconfig", "identitytoolkit", "securetoken", "firebaseapp")
    private val AUTH_WORDS = setOf("accounts", "account", "auth", "login", "signin", "oauth", "sso", "config", "remoteconfig", "update", "updates", "version")

    /** CDN / video providers: part of a name anywhere in the host. */
    private val MEDIA_PROVIDERS = listOf(
        "akamai", "cloudfront", "fastly", "bunnycdn", "b-cdn", "llnwd", "edgecast", "byteplus", "volces", "bytecdn",
        "ksyun", "aliyuncs", "myqcloud", "qcloud", "wasabisys", "backblaze", "cdn77", "jwpcdn", "jwplatform", "brightcove", "cloudflarestream"
    )
    private val MEDIA_DOMAINS = listOf("mux.com", "googlevideo.com", "vimeocdn.com", "bunny.net", "r2.dev")
    /** Words matched only against subdomain labels, so "dashreels.com" is not mistaken for "dash". */
    private val MEDIA_WORDS = setOf(
        "cdn", "video", "videos", "vod", "stream", "streams", "media", "hls", "dash", "play", "playback", "storage",
        "static", "img", "image", "images", "pic", "pics", "assets", "s3", "files", "content", "edge", "cover", "covers", "thumb", "thumbs", "poster", "posters", "sub", "subs"
    )
    private val API_WORDS = setOf("api", "apis", "gateway", "gw", "service", "services", "backend", "graphql", "rpc", "server", "mobile", "app", "h5", "m")

    fun classify(host: String, appPackage: String? = null): Kind {
        val h = host.lowercase().trimEnd('.')
        val labels = h.split('.')
        val own = appMatch(h, appPackage)
        // Chrome asks for a few made-up names to find out whether the network answers to anything
        if (labels.size == 1) return Kind.SYSTEM
        fun inDomain(list: List<String>) = list.any { h == it || h.endsWith(".$it") }
        fun named(list: List<String>) = labels.any { l -> list.any { l.startsWith(it) } }

        if (!own && (named(AD_NAMES) || inDomain(AD_DOMAINS))) return Kind.ADS
        if (named(AUTH_NAMES)) return Kind.AUTH
        if (inDomain(GOOGLE_MEDIA)) return Kind.MEDIA
        if (inDomain(GOOGLE_API)) return Kind.API

        val site = Urls.registrable(h)
        if (!own && (inDomain(SYSTEM_DOMAINS) || SYSTEM_BRANDS.any { site.startsWith(it) } || labels.first() == "connectivitycheck")) return Kind.SYSTEM

        val words = h.removeSuffix(site).trimEnd('.').split('.', '-', '_').map { it.trimEnd { c -> c.isDigit() } }.filter { it.isNotEmpty() }
        if (words.any { it in AUTH_WORDS }) return Kind.AUTH
        if (words.any { it in API_WORDS || it.startsWith("api") }) return Kind.API
        if (MEDIA_PROVIDERS.any { h.contains(it) } || inDomain(MEDIA_DOMAINS) || words.any { it in MEDIA_WORDS }) return Kind.MEDIA
        return Kind.APP
    }

    /** True when the host shares a word with the app's package name (com.dashreels.app → dashreels). */
    fun appMatch(host: String, appPackage: String?): Boolean {
        appPackage ?: return false
        val words = appPackage.lowercase().split('.', '_').filter { it.length >= 4 && it !in GENERIC_WORDS }
        return words.any { host.contains(it) }
    }

    private val GENERIC_WORDS = setOf(
        "com", "android", "mobile", "apps", "video", "videos", "player", "movie", "movies", "stream", "google", "client", "main", "free", "live", "play", "media", "music"
    )
}
