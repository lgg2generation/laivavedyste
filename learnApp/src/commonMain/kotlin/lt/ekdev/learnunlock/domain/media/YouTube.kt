package lt.ekdev.learnunlock.domain.media

/**
 * Base URL of the local player page: `https://` + the app ID, so YouTube receives the app
 * ID as the Referer (YouTube API Services RMF; FR-16, `add-rich-media` design §2).
 */
const val PLAYER_BASE_URL = "https://lt.ekdev.learnunlock/"

private const val PLAYER_ORIGIN = "https://lt.ekdev.learnunlock"
private const val MIN_PLAYER_PX = 200
private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
private val WATCH_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com")

/** A youtube lesson's clip: [startS] (0 when the lesson has none) to [endS] (null: to the end). */
data class YouTubeClip(val videoId: String, val startS: Int, val endS: Int?) {
    companion object {
        /** The clip of a youtube lesson, or null when [mediaUrl] is not an accepted YouTube URL. */
        fun from(mediaUrl: String?, videoStartS: Int?, videoEndS: Int?): YouTubeClip? {
            val id = youTubeVideoId(mediaUrl) ?: return null
            return YouTubeClip(id, videoStartS ?: 0, videoEndS)
        }
    }
}

/** Whether [id] is an 11-character YouTube video id. */
fun isVideoId(id: String?): Boolean = id != null && VIDEO_ID.matches(id)

/**
 * The video id of an `https` URL of the forms the backend accepts (FR-03): `youtube.com`,
 * `www.youtube.com` or `m.youtube.com` `/watch` with exactly one `v`, or `youtu.be/<id>`;
 * no port, no user info. Anything else is null.
 */
fun youTubeVideoId(url: String?): String? {
    if (url == null || url.length > 2048) return null
    if (!url.startsWith("https://", ignoreCase = true)) return null
    val rest = url.substring(8)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
    val host = rest.substring(0, authorityEnd)
    if (host.isEmpty() || host.any { it == '@' || it == ':' || it == '\\' }) return null
    val afterHost = rest.substring(authorityEnd).substringBefore('#')
    val path = afterHost.substringBefore('?')
    val query = if ('?' in afterHost) afterHost.substringAfter('?') else ""
    return when (host.lowercase()) {
        in WATCH_HOSTS -> {
            if (path != "/watch") return null
            val ids = queryValues(query, "v")
            ids.singleOrNull()?.takeIf { isVideoId(it) }
        }
        "youtu.be" -> path.removePrefix("/").takeIf { path.startsWith("/") && isVideoId(it) }
        else -> null
    }
}

/** Every value of [name] in a raw query string (no percent-decoding: ids are plain ASCII). */
internal fun queryValues(query: String, name: String): List<String> =
    query.split('&').filter { it.substringBefore('=') == name && '=' in it }.map { it.substringAfter('=') }

/**
 * The local player page for [clip] (FR-16): a fixed template whose only substitutions are
 * the validated video id and integer clip bounds, so nothing from the lesson row can inject
 * markup or script. Null when the id is not 11 id characters, the start is negative, or the
 * end is not after the start.
 */
fun youTubePlayerHtml(clip: YouTubeClip): String? {
    if (!isVideoId(clip.videoId) || clip.startS < 0) return null
    val end = clip.endS
    if (end != null && end <= clip.startS) return null
    val endVar = if (end != null) "end:$end," else ""
    // The video id goes in last, so no placeholder name inside it is ever replaced.
    return PLAYER_TEMPLATE
        .replace("{{START_S}}", clip.startS.toString())
        .replace("{{END_VAR}}", endVar)
        .replace("{{ORIGIN}}", PLAYER_ORIGIN)
        .replace("{{BASE_URL}}", PLAYER_BASE_URL)
        .replace("{{VIDEO_ID}}", clip.videoId)
}

private val PLAYER_TEMPLATE = """<!DOCTYPE html><html><head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="strict-origin-when-cross-origin">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline' https://www.youtube.com https://s.ytimg.com; frame-src https://www.youtube-nocookie.com; style-src 'unsafe-inline'">
<style>html,body{margin:0;height:100%;background:#000}#p{width:100%;height:100%}</style>
</head><body><div id="p"></div>
<script>
var player=null, lastError=null;
function onYouTubeIframeAPIReady(){
  player=new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:'{{VIDEO_ID}}',
    playerVars:{start:{{START_S}},{{END_VAR}} playsinline:1,rel:0,autoplay:0,fs:0,enablejsapi:1,
      origin:'{{ORIGIN}}',widget_referrer:'{{BASE_URL}}'},
    events:{onError:function(e){lastError=e.data;}}});
}
window.luSample=function(){
  if(!player||!player.getCurrentTime){return JSON.stringify({t:0,d:0,s:-2,e:lastError});}
  return JSON.stringify({t:player.getCurrentTime(),d:player.getDuration(),s:player.getPlayerState(),e:lastError,u:player.getVideoUrl()});
};
window.luPause=function(){ if(player&&player.pauseVideo){player.pauseVideo();} };
</script>
<script src="https://www.youtube.com/iframe_api"></script>
</body></html>
"""

/**
 * The player's height for a content [widthPx] and the [maxHeightPx] left for it: 16:9 at
 * the largest size that fits, or null when that is under 200 px (RMF minimum; FR-16).
 */
fun playerHeightPx(widthPx: Int, maxHeightPx: Int): Int? {
    val height = minOf(widthPx * 9 / 16, maxHeightPx)
    return if (height >= MIN_PLAYER_PX) height else null
}

/** The 16:9 width for a player [heightPx] from [playerHeightPx]. */
fun playerWidthPx(heightPx: Int): Int = heightPx * 16 / 9
