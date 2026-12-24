package com.khalsatorrent.cs3builder.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView

/**
 * Plays a captured media url with ExoPlayer.
 *
 * The WebView cannot decode HLS at all - handing a .m3u8 to it shows nothing, which is why players
 * like lulustream/luluvdo look broken here even though the stream is fine. This activity plays the
 * url straight from the log with the headers the CDN actually checks.
 *
 * Referer and Origin matter on these hosts (cdn-tnmr.org, bxcdn, bkcdn all answer 403 without
 * them), and both are taken from the captured request, so what plays here is what the browser
 * played. HLS gets an HlsMediaSource, everything else a ProgressiveMediaSource, which covers the
 * direct .mp4 files these sites serve alongside the playlists.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_REFERER = "referer"
        private const val EXTRA_HEADERS = "headers"
        private const val EXTRA_KIND = "kind"

        private const val FALLBACK_UA =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"

        fun start(
            context: Context,
            url: String,
            referer: String? = null,
            headers: Map<String, String> = emptyMap(),
            kind: String? = null
        ) {
            val intent = Intent(context, PlayerActivity::class.java)
            intent.putExtra(EXTRA_URL, url)
            intent.putExtra(EXTRA_REFERER, referer)
            intent.putExtra(EXTRA_KIND, kind)
            if (headers.isNotEmpty()) {
                intent.putExtra(EXTRA_HEADERS, HashMap(headers))
            }
            try {
                context.startActivity(intent)
            } catch (_: Throwable) { }
        }
    }

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            finish()
            return
        }

        val referer = intent.getStringExtra(EXTRA_REFERER)
        @Suppress("DEPRECATION", "UNCHECKED_CAST")
        val captured = (intent.getSerializableExtra(EXTRA_HEADERS) as? HashMap<String, String>).orEmpty()

        val requestHeaders = HashMap<String, String>()
        captured.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) requestHeaders[k] = v
        }
        if (!referer.isNullOrBlank() && requestHeaders.keys.none { it.equals("Referer", true) }) {
            requestHeaders["Referer"] = referer
        }
        // Many of these CDNs check Origin as well as Referer; derive it when the capture had none.
        if (requestHeaders.keys.none { it.equals("Origin", true) }) {
            requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.let { ref ->
                Regex("""^(https?://[^/]+)""").find(ref)?.groupValues?.get(1)?.let {
                    requestHeaders["Origin"] = it
                }
            }
        }
        val userAgent = requestHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: FALLBACK_UA
        requestHeaders.keys.filter { it.equals("User-Agent", true) }.forEach { requestHeaders.remove(it) }
        requestHeaders["User-Agent"] = userAgent
        // Some hosts hand the stream out only to the browser session that opened the page
        if (requestHeaders.keys.none { it.equals("Cookie", true) }) {
            try { CookieManager.getInstance().getCookie(url) } catch (_: Throwable) { null }
                ?.takeIf { it.isNotBlank() }?.let { requestHeaders["Cookie"] = it }
        }

        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(requestHeaders)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)

        val exo = try { ExoPlayer.Builder(this).build() } catch (t: Throwable) {
            android.widget.Toast.makeText(this, "Could not start the player: ${t.message ?: t.javaClass.simpleName}", android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        player = exo

        val mediaItem = MediaItem.fromUri(url)
        fun sourceFor(type: MediaTypes.Source): MediaSource = when (type) {
            MediaTypes.Source.HLS -> HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            MediaTypes.Source.DASH -> DashMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            MediaTypes.Source.FILE -> ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
        }
        val first = MediaTypes.sourceOf(url, intent.getStringExtra(EXTRA_KIND))
        // Many links do not say what they are. When the data is not what the name promised, the
        // other formats are tried before giving up.
        val untried = MediaTypes.fallbacks(first).toMutableList()
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val wrongFormat = error.errorCode in listOf(
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
                )
                if (wrongFormat && untried.isNotEmpty()) {
                    exo.setMediaSource(sourceFor(untried.removeAt(0)))
                    exo.prepare()
                    return
                }
                // On the screen instead of a toast: Android 12 and later cut those off after two lines
                playerView?.setCustomErrorMessage(explain(error)) ?: Toast.makeText(this@PlayerActivity, explain(error), Toast.LENGTH_LONG).show()
            }
        })

        val view = PlayerView(this).apply {
            this.player = exo
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            setKeepScreenOn(true)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        playerView = view
        try {
            setContentView(view)
            exo.setMediaSource(sourceFor(first))
            exo.prepare()
            exo.playWhenReady = true
        } catch (t: Throwable) {
            android.widget.Toast.makeText(this, "Could not play this stream: ${t.message ?: t.javaClass.simpleName}", android.widget.Toast.LENGTH_LONG).show()
            finish()
        }
    }

    /** A black screen says nothing; the reason usually tells what to do next. */
    private fun explain(error: PlaybackException): String {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                return when (cause.responseCode) {
                    401, 403 -> "The server refused this link (HTTP ${cause.responseCode}). It has probably expired - press play on the page again and use the new one."
                    404, 410 -> "This link does not exist any more (HTTP ${cause.responseCode}). Press play on the page again to capture a new one."
                    else -> "The server answered HTTP ${cause.responseCode}."
                }
            }
            cause = cause.cause
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Could not reach the server. Check the connection and try again."
            else -> "Could not play this: ${error.errorCodeName}"
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
        playerView = null
    }
}
