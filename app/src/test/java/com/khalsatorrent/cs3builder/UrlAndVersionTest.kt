package com.khalsatorrent.cs3builder

import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.monitor.HostClassifier
import com.khalsatorrent.cs3builder.monitor.HostClassifier.Kind
import com.khalsatorrent.cs3builder.network.AdBlocker
import com.khalsatorrent.cs3builder.network.DeepCapture
import com.khalsatorrent.cs3builder.ui.MediaTypes
import com.khalsatorrent.cs3builder.ui.MediaTypes.Source
import com.khalsatorrent.cs3builder.updates.Versions
import com.khalsatorrent.cs3builder.utils.Urls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlAndVersionTest {

    @Test fun registrableDomain() {
        assertEquals("site.com", Urls.registrable("www.site.com"))
        assertEquals("site.co.uk", Urls.registrable("api.site.co.uk"))
        assertEquals("site.com.br", Urls.registrable("site.com.br"))
        assertEquals("one.vercel.app", Urls.registrable("one.vercel.app"))
        assertEquals("192.168.1.5", Urls.registrable("192.168.1.5"))
        assertFalse(Urls.sameSite("https://a.co.uk/", "https://b.co.uk/"))
        assertTrue(Urls.sameSite("https://api.a.to/x", "https://a.to/"))
    }

    @Test fun originKeepsThePort() {
        assertEquals("http://192.168.1.5:8096", Urls.origin("http://192.168.1.5:8096/web/index.html"))
        assertEquals("https://site.com", Urls.origin("HTTPS://Site.com:443/a?b"))
        assertEquals("", Urls.origin("about:blank"))
    }

    @Test fun hostOfOddAddresses() {
        assertEquals("cdn.x.com", Urls.host("https://cdn.x.com/a|b c?d={1}"))
        assertEquals("x.com", Urls.host("https://user:pw@x.com:8443/a"))
    }

    @Test fun typedAddresses() {
        assertEquals("https://site.com/a", Urls.fromTyped("HTTPS://site.com/a"))
        assertEquals("https://site.com", Urls.fromTyped("site.com"))
        assertEquals("http://192.168.1.5:8096", Urls.fromTyped("192.168.1.5:8096"))
        assertEquals("http://localhost:3000/x", Urls.fromTyped("localhost:3000/x"))
        assertTrue(Urls.fromTyped("golden river 1.5 movie").startsWith("https://duckduckgo.com/?q=golden+river"))
        assertTrue(Urls.fromTyped("what is 3.14").contains("duckduckgo"))
        assertTrue(Urls.fromTyped("3.14").contains("duckduckgo"))
    }

    @Test fun versions() {
        assertTrue(Versions.isNewer("2.0.9", "2.0.10"))
        assertFalse(Versions.isNewer("2.0.10", "2.0.9"))
        assertFalse(Versions.isNewer("2.0.10", "2.0.10"))
        assertEquals("2.0.28", Versions.ofApk("CS3-Extension-Builder-v2.0.28.apk"))
        assertEquals("FIXED\n• Big change in the app", Versions.prettyNotes("### Fixed\n- **Big** change in [the app](https://x.y)\n---"))
    }

    @Test fun whatThePlayerOpens() {
        assertEquals(Source.FILE, MediaTypes.sourceOf("https://cdn.x/hls/movie.mp4?t=1"))
        assertEquals(Source.HLS, MediaTypes.sourceOf("https://cdn.x/dash/master.m3u8"))
        assertEquals(Source.HLS, MediaTypes.sourceOf("https://cdn.x/p?u=https://y/z.m3u8"))
        assertEquals(Source.DASH, MediaTypes.sourceOf("https://cdn.x/a/manifest.mpd"))
        assertEquals(Source.HLS, MediaTypes.sourceOf("https://cdn.x/playlist.txt", LogKind.STREAM))
        assertTrue(MediaTypes.looksPlayable("https://cdn.x/a.mkv"))
        assertFalse(MediaTypes.looksPlayable("https://site.x/watch/movie.mp4.html"))
        assertFalse(MediaTypes.looksPlayable("https://cdn.x/seg-1.ts"))
    }

    @Test fun adRedirectsNeedWholeWords() {
        assertTrue(AdBlocker.isAd("https://ads.popads.net/x"))
        assertTrue(AdBlocker.looksLikeAdRedirect("https://x.com/go/1"))
        assertTrue(AdBlocker.looksLikeAdRedirect("https://x.com/a?zoneid=5"))
        assertFalse(AdBlocker.looksLikeAdRedirect("https://x.com/movie/the-soundtrack-of-coffers"))
        assertFalse(AdBlocker.looksLikeAdRedirect("https://tracker-movies.com/"))
    }

    @Test fun hostKinds() {
        assertEquals(Kind.APP, HostClassifier.classify("pineapple.com"))
        assertEquals(Kind.APP, HostClassifier.classify("vivotv.app"))
        assertEquals(Kind.APP, HostClassifier.classify("opposite.com"))
        assertEquals(Kind.MEDIA, HostClassifier.classify("hls-segment.site.com"))
        assertEquals(Kind.MEDIA, HostClassifier.classify("firebasestorage.googleapis.com"))
        assertEquals(Kind.API, HostClassifier.classify("firestore.googleapis.com"))
        assertEquals(Kind.SYSTEM, HostClassifier.classify("www.googleapis.com"))
        assertEquals(Kind.SYSTEM, HostClassifier.classify("connectivitycheck.gstatic.com"))
        assertEquals(Kind.ADS, HostClassifier.classify("graph.facebook.com"))
        assertEquals(Kind.ADS, HostClassifier.classify("app.adjust.com"))
        assertEquals(Kind.API, HostClassifier.classify("api2.site.co.uk"))
        assertEquals(Kind.API, HostClassifier.classify("api.dashreels.com", "com.dashreels.app"))
        assertEquals(Kind.AUTH, HostClassifier.classify("login.site.com"))
        assertEquals("Chrome's test whether the network answers to anything", Kind.SYSTEM, HostClassifier.classify("tyjikfktvlat"))
    }

    @Test fun contentSniffing() {
        assertEquals("application/vnd.apple.mpegurl", DeepCapture.sniffMime("#EXTM3U\n#EXT-X-VERSION:3"))
        assertEquals("text/html", DeepCapture.sniffMime("\n<!DOCTYPE html><html>"))
        assertEquals("application/json", DeepCapture.sniffMime("{\"a\":1}"))
        assertNull(DeepCapture.sniffMime("\u0000\u0001\u0002"))
        assertEquals("windows-1251", DeepCapture.charsetOf(null, "<html><head><meta charset=\"windows-1251\">".toByteArray(), "text/html").name())
        assertEquals("Shift_JIS", DeepCapture.charsetOf("shift_jis", ByteArray(0), "text/html").name())
        assertEquals("UTF-8", DeepCapture.charsetOf("no-such-charset", "<p>".toByteArray(), "text/html").name())
        assertEquals(LogKind.STREAM, LogKind.sniff("#EXTM3U"))
    }
}
