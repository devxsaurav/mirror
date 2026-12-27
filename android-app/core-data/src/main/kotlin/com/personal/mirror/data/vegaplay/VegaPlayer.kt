package com.personal.mirror.data.vegaplay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONException
import org.json.JSONObject

/**
 * VegaPlay's embeddable player, and nothing else of the site, filling this view.
 *
 * A blank page holds the player in a frame, the way the site is meant to be embedded, and talks to
 * it with the site's own `PLAYER_COMMAND` / `PLAYER_EVENT` messages. The app reads the result by
 * polling, so no page ever gets a bridge into the app. Popups, downloads and leaving the player are
 * refused, and cookies and storage are cleared around each session so profiles never share them.
 *
 * With [siteControls] off, the caller draws its own controls and sends [command]s.
 */
class VegaPlayer(context: Context, private val siteControls: Boolean) : FrameLayout(context) {
    var onState: (VegaPlayerState) -> Unit = {}

    private var web: WebView? = null
    private var frameUrl = ""
    private var loads = 0
    private var pollMs = if (siteControls) 1_000L else 500L
    private val poll = object : Runnable {
        override fun run() {
            val view = web ?: return
            val load = loads
            view.evaluateJavascript("mirrorState()") { raw ->
                // An answer from the previous episode's page would be misread as this one.
                if (web === view && load == loads) VegaPlayerState.parse(raw)?.let(onState)
            }
            postDelayed(this, pollMs)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
    }

    /** Starts [contentId]. False when it isn't playable here, or the device has no usable WebView. */
    fun load(contentId: String, startMs: Long = 0, audioLang: String = "", subtitleLang: String = ""): Boolean {
        val url = VegaPlayUrls.embed(contentId, startMs, siteControls, audioLang, subtitleLang) ?: return false
        val view = web ?: createWeb() ?: return false
        frameUrl = url
        loads++
        view.loadDataWithBaseURL(VegaPlayUrls.HOME, hostPage(url, siteControls), "text/html", "utf-8", null)
        removeCallbacks(poll)
        postDelayed(poll, pollMs)
        return true
    }

    /** Sends one of the site player's commands, such as `seek` with a `time` in seconds. */
    fun command(name: String, vararg args: Pair<String, Any>) {
        val message = JSONObject().put("type", "PLAYER_COMMAND").put("command", name)
        args.forEach { (key, value) -> message.put(key, value) }
        web?.evaluateJavascript("mirrorSend($message)", null)
    }

    /** Switches episode inside the running player. False means it has to be loaded instead. */
    fun switchEpisode(season: Int, episode: Int, onResult: (Boolean) -> Unit) {
        val view = web ?: return onResult(false)
        view.evaluateJavascript("mirrorEpisode($season,$episode)") { onResult(it == "true") }
    }

    /** Answers the site's "next episode" countdown: play it now, or cancel it. */
    fun answerAutoNext(play: Boolean) {
        web?.evaluateJavascript("mirrorAutoNext($play)", null)
    }

    fun resume() {
        val view = web ?: return
        view.onResume()
        removeCallbacks(poll)
        post(poll)
    }

    /** Stops the video as well as the page, so nothing is heard once the app is left. */
    fun pause() {
        removeCallbacks(poll)
        command("pause")
        web?.onPause()
    }

    fun release() {
        removeCallbacks(poll)
        onState = {}
        val view = web ?: return
        web = null
        view.stopLoading()
        removeView(view)
        view.destroy()
        clearSiteData()
    }

    private fun clearSiteData() {
        // The HTTP cache stays: it only holds the player's scripts, and makes the next start quicker.
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWeb(): WebView? {
        val view = try {
            WebView(context)
        } catch (_: RuntimeException) {
            // Some TV boxes ship without a usable Android System WebView.
            return null
        }
        clearSiteData()
        view.setBackgroundColor(Color.BLACK)
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.overScrollMode = OVER_SCROLL_NEVER
        if (!siteControls) {
            view.isFocusable = false
            view.isFocusableInTouchMode = false
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Pressing Play in Mirror is the gesture.
            mediaPlaybackRequiresUserGesture = false
            // With multiple windows on and onCreateWindow refusing, popups go nowhere.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            setGeolocationEnabled(false)
            useWideViewPort = true
        }
        view.setDownloadListener { _, _, _, _, _ -> }
        view.webViewClient = client
        view.webChromeClient = chrome
        addView(view, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = view
        return view
    }

    private fun fail(message: String) = onState(VegaPlayerState(error = message))

    private val client = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Our own page never goes anywhere, and the frame stays on the site.
            return request.isForMainFrame || !VegaPlayUrls.isSiteUrl(request.url.toString())
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (VegaPlayUrls.isWasted(request.url.host.orEmpty(), request.url.path.orEmpty())) {
                WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), null)
            } else {
                null
            }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.url.toString() == frameUrl) fail("Couldn't reach VegaPlay. Check your connection and try again.")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            // 403, 429 and 503 may be a browser check, which finishes on its own.
            if (request.url.toString() == frameUrl && response.statusCode in setOf(404, 410, 500, 502, 504)) {
                fail("VegaPlay couldn't load this title.")
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            removeCallbacks(poll)
            removeView(view)
            view.destroy()
            if (web === view) web = null
            fail("The player stopped unexpectedly.")
            return true
        }
    }

    private val chrome = object : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = false

        override fun onPermissionRequest(request: PermissionRequest) {
            // Protected media playback only; never camera, microphone or MIDI.
            val allowed = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
        }

        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = dismiss(result)
        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = dismiss(result)
        override fun onJsPrompt(
            view: WebView,
            url: String,
            message: String,
            defaultValue: String?,
            result: JsPromptResult,
        ) = dismiss(result)

        private fun dismiss(result: JsResult): Boolean {
            result.cancel()
            return true
        }
    }

    internal companion object {
        /** Mirror's amber, and none of the site's sharing, saving or full-screen buttons. */
        private const val STYLE =
            ":root,html,body,.player{--accent:#e5a93b!important;--accent-hi:#f3ca74!important;--accent-glow:#e5a93b59!important}" +
                "#embedChromeActions,#btnHomeBack,#btnFullscreen,#btnPip,.top-actions,.pa-resume-ask{display:none!important}"
        private const val OWN_CONTROLS_STYLE =
            "#centerOverlay,#posterVeil,#volHud,.pa-lock-side,.player-error{visibility:hidden!important}" +
                ".pa-autonext{right:48px!important;bottom:48px!important;transform:scale(1.35);transform-origin:100% 100%}"

        fun hostPage(url: String, siteControls: Boolean): String {
            val style = JSONObject.quote(if (siteControls) STYLE else STYLE + OWN_CONTROLS_STYLE)
            val origin = JSONObject.quote(VegaPlayUrls.HOME.trimEnd('/'))
            return """
<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body,iframe{display:block;margin:0;border:0;width:100%;height:100%;background:#000;overflow:hidden}</style>
<iframe id="f" allow="autoplay; encrypted-media; fullscreen"></iframe>
<script>
var f=document.getElementById('f'),info={},tracks=null,started=false,ended=false;
function mirrorSend(m){try{f.contentWindow.postMessage(m,$origin)}catch(e){}}
function doc(){try{return f.contentDocument}catch(e){return null}}
addEventListener('message',function(e){
  if(e.source!==f.contentWindow||e.origin!==$origin)return;
  var m=e.data;if(!m||m.type!=='PLAYER_EVENT'||!m.data)return;
  var d=m.data;info=d;
  if(d.event==='tracks')tracks={audio:d.audio,subtitles:d.subtitles,qualities:d.qualities,autoQuality:d.autoQuality};
  if(d.event==='loaded'||d.event==='sourcechange'){started=false;ended=false}
  if(d.event==='ended')ended=true;
  if(d.event==='play'||d.event==='seeked')ended=false;
  if(d.event==='audiochange'||d.event==='subtitlechange'||d.event==='qualitychange')
    mirrorSend({type:'PLAYER_COMMAND',command:'getTracks'});
});
f.onload=function(){var d=doc();if(!d||!d.head)return;var s=d.createElement('style');s.textContent=$style;d.head.appendChild(s)};
function autonext(){var d=doc(),n=d&&d.querySelector('.pa-autonext');return n&&!n.hidden?n:null}
function mirrorAutoNext(play){var n=autonext(),b=n&&n.querySelector(play?'[data-go]':'[data-x]');if(b)b.click()}
function mirrorEpisode(s,e){var d=doc(),a=d&&d.querySelector('#rail a[data-s="'+s+'"][data-ep="'+e+'"]');if(!a)return false;a.click();return true}
function mirrorState(){
  var d=doc(),v=d&&d.getElementById('video');if(!v)return{};
  if(!started){if(v.currentTime>0&&!v.paused&&v.readyState>2)started=true;
    else if(v.readyState>0&&v.paused)mirrorSend({type:'PLAYER_COMMAND',command:'play'})}
  var b=0;for(var i=0;i<v.buffered.length;i++)if(v.buffered.start(i)<=v.currentTime+1)b=Math.max(b,v.buffered.end(i));
  var x=d.querySelector('.player-error.visible');
  return{started:started,paused:v.paused,ended:ended,buffering:!v.paused&&v.readyState<3,time:v.currentTime,
    duration:isFinite(v.duration)?v.duration:0,buffered:b,season:info.season,episode:info.episode,
    autoNext:!!autonext(),error:x?x.textContent:'',tracks:tracks}
}
f.src=${JSONObject.quote(url)};
</script>
            """.trim()
        }
    }
}

data class VegaTrack(val index: Int, val label: String, val active: Boolean)

/** One reading of the player. [started] turns true once the first frame has played. */
data class VegaPlayerState(
    val started: Boolean = false,
    val paused: Boolean = false,
    val ended: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val season: Int? = null,
    val episode: Int? = null,
    /** The site is counting down to the next episode. */
    val autoNext: Boolean = false,
    val audio: List<VegaTrack> = emptyList(),
    val subtitles: List<VegaTrack> = emptyList(),
    val qualities: List<VegaTrack> = emptyList(),
    val autoQuality: Boolean = true,
    val error: String = "",
) {
    companion object {
        /** Null while the player hasn't appeared yet. */
        fun parse(raw: String?): VegaPlayerState? {
            val json = try {
                JSONObject(raw.orEmpty())
            } catch (_: JSONException) {
                return null
            }
            if (!json.has("time")) return null
            fun millis(key: String) = (json.optDouble(key, 0.0) * 1000).toLong().coerceAtLeast(0)
            val tracks = json.optJSONObject("tracks")
            fun list(key: String, label: (JSONObject) -> String): List<VegaTrack> {
                val rows = tracks?.optJSONArray(key) ?: return emptyList()
                return (0 until rows.length()).mapNotNull(rows::optJSONObject).map {
                    VegaTrack(it.optInt("index"), label(it).ifBlank { "Track ${it.optInt("index") + 1}" }, it.optBoolean("active"))
                }
            }
            val language = { row: JSONObject -> row.optString("name").ifBlank { row.optString("lang").uppercase() } }
            return VegaPlayerState(
                started = json.optBoolean("started"),
                paused = json.optBoolean("paused"),
                ended = json.optBoolean("ended"),
                buffering = json.optBoolean("buffering"),
                positionMs = millis("time"),
                durationMs = millis("duration"),
                bufferedMs = millis("buffered"),
                season = json.opt("season") as? Int,
                episode = json.opt("episode") as? Int,
                autoNext = json.optBoolean("autoNext"),
                audio = list("audio", language),
                subtitles = list("subtitles", language),
                qualities = list("qualities") { it.optString("label") },
                autoQuality = tracks?.optBoolean("autoQuality", true) ?: true,
                error = json.optString("error"),
            )
        }
    }
}
