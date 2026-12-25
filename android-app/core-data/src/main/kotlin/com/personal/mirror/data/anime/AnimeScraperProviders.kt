package com.personal.mirror.data.anime

import com.personal.mirror.data.api.ExternalSubtitleSpec
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.StreamVariant
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Port of `projector-remote/internal/anime/scrape.go` keyless HTML scrapers:
 * - `animegg` (sub + dub, MP4/HLS)
 * - `anineko` (sub + dub, embed HLS)
 * - `anizone` (sub only, HLS + external subtitles + chapter VTT URL)
 */
class AnimeScraperProvider(
    private val kind: String,
    private val baseUrl: String,
    private val http: AnimeHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AnimeProvider {

    override val name: String get() = kind

    private data class CachedMatch(val slug: String, val untilMs: Long)
    private data class CachedHtml(val body: String, val untilMs: Long)

    private val matchCache = ConcurrentHashMap<Int, CachedMatch>()
    private val pageCache = ConcurrentHashMap<String, CachedHtml>()

    fun clearCache() {
        matchCache.clear()
        pageCache.clear()
    }

    override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo {
        if (kind == KIND_ANIZONE && audio == AnimeCanonicalId.AUDIO_DUB) {
            throw NetMirrorException.SourceUnavailable("AniZone only provides subtitled audio")
        }
        val slug = matchSlug(media)
        return when (kind) {
            KIND_ANINEKO -> resolveAniNeko(slug, episode, audio)
            KIND_ANIMEGG -> resolveAnimeGG(slug, episode, audio)
            KIND_ANIZONE -> resolveAniZone(slug, episode)
            else -> throw NetMirrorException.SourceUnavailable("Unknown scraper kind: $kind")
        }
    }

    private suspend fun fetch(pathOrUrl: String, referer: String): String {
        val target = if (AnimeParsing.validHttpUrl(pathOrUrl)) {
            pathOrUrl
        } else {
            AnimeParsing.endpoint(baseUrl, pathOrUrl)
        }
        val cacheable = kind == KIND_ANIMEGG && pathOrUrl.contains("/series/")
        if (cacheable) {
            val now = clockMs()
            pageCache[target]?.takeIf { now < it.untilMs }?.let { return it.body }
        }
        val headers = if (referer.isNotEmpty()) mapOf("Referer" to referer) else emptyMap()
        val body = http.getText(target, headers = headers)
        if (cacheable && body.contains("anm_det_pop")) {
            if (pageCache.size > 100) pageCache.clear()
            pageCache[target] = CachedHtml(body, clockMs() + PAGE_CACHE_TTL_MS)
        }
        return body
    }

    internal suspend fun matchSlug(media: AnimeMedia): String {
        val now = clockMs()
        matchCache[media.id]?.takeIf { now < it.untilMs }?.let { return it.slug }

        val searchPrefix = when (kind) {
            KIND_ANIMEGG -> "/search/?q="
            KIND_ANIZONE -> "/anime?search="
            else -> "/browser?keyword="
        }
        val queries = mutableListOf<String>()
        val shortTitle = media.displayName().split(':', '-').firstOrNull()?.trim().orEmpty()
        if (shortTitle.length >= 4) {
            queries.add(shortTitle)
        }
        queries.addAll(media.allTitles())

        val seenQueries = HashSet<String>()
        val allCandidates = mutableListOf<AnimeParsing.TitleCandidate>()

        for ((idx, q) in queries.withIndex()) {
            if (idx >= 4) break
            if (q.isBlank() || !seenQueries.add(q)) continue
            val page = fetch(searchPrefix + AnimeParsing.urlEncode(q), baseUrl.trimEnd('/') + "/")
            if (kind == KIND_ANIZONE) {
                val decoded = AnimeParsing.decodeJsonParseArgument(page, """items\s*:\s*""")
                val arr = JSONArray(decoded)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val year = item.optInt("start_year", 0)
                    if (year > 0 && media.startDate.year > 0 && year != media.startDate.year) continue
                    val slug = item.optString("slug")
                    if (slug.isEmpty()) continue
                    val names = mutableListOf<String>()
                    val mainTitle = item.optString("main_title")
                    if (mainTitle.isNotEmpty()) names.add(mainTitle)
                    val titleMap = item.optJSONObject("title_list")
                    if (titleMap != null) {
                        val keys = titleMap.keys()
                        while (keys.hasNext()) {
                            val v = titleMap.optString(keys.next())
                            if (v.isNotEmpty()) names.add(v)
                        }
                    }
                    allCandidates.add(AnimeParsing.TitleCandidate(slug, names))
                }
            } else {
                val hrefPattern = if (kind == KIND_ANIMEGG) """/series/([^/?#]+)""" else """/watch/([^/?#]+)"""
                val titlePattern = if (kind == KIND_ANIMEGG) """<strong[^>]*>(.*?)</strong>""" else """<h3[^>]*>(.*?)</h3>"""
                for (match in ANCHOR_RE.findAll(page)) {
                    val block = match.value
                    val href = AnimeParsing.attr(block, "href")
                    val slug = AnimeParsing.capture(hrefPattern, href)
                    if (slug.isEmpty()) continue
                    var name = AnimeParsing.plain(AnimeParsing.capture(titlePattern, block, IGNORECASE_DOTALL))
                    if (name.isEmpty()) {
                        name = AnimeParsing.plain(AnimeParsing.capture("""<h2[^>]*>(.*?)</h2>""", block, IGNORECASE_DOTALL))
                    }
                    if (name.isEmpty()) name = AnimeParsing.attr(block, "title")
                    if (name.isEmpty()) name = AnimeParsing.plain(block)
                    allCandidates.add(AnimeParsing.TitleCandidate(slug, listOf(name)))
                }
            }
        }

        val slug = runCatching { AnimeParsing.uniqueMatch(media, allCandidates) }
            .getOrElse { throw NetMirrorException.SourceUnavailable("$kind: no unambiguous match", it) }

        if (matchCache.size > 1000) matchCache.clear()
        matchCache[media.id] = CachedMatch(slug, clockMs() + MATCH_CACHE_TTL_MS)
        return slug
    }

    private suspend fun resolveAniNeko(slug: String, ep: Int, audio: String): StreamInfo {
        val page = fetch(
            "/watch/${AnimeParsing.pathSegmentEncode(slug)}/ep-$ep",
            baseUrl.trimEnd('/') + "/watch/$slug",
        )
        val panels = ANINEKO_PANEL_RE.findAll(page).toList()
        for (i in panels.indices) {
            val tag = panels[i].value
            val panelKind = if (AnimeParsing.attr(tag, "data-id").lowercase().contains("dub")) {
                AnimeCanonicalId.AUDIO_DUB
            } else {
                AnimeCanonicalId.AUDIO_SUB
            }
            if (panelKind != audio) continue
            val start = panels[i].range.last + 1
            val end = if (i + 1 < panels.size) panels[i + 1].range.first else page.length
            val section = page.substring(start, end)
            for (v in DATA_VIDEO_RE.findAll(section)) {
                val embed = AnimeParsing.absoluteUrl(baseUrl, v.groupValues[1])
                if (!AnimeParsing.validHttpUrl(embed)) continue
                val body = runCatching { fetch(embed, baseUrl.trimEnd('/') + "/") }.getOrNull() ?: continue
                val hls = AnimeParsing.hlsFromHtml(body)
                if (AnimeParsing.validHttpUrl(hls)) {
                    return StreamInfo(
                        url = hls,
                        referer = AnimeParsing.originOf(embed),
                        mimeType = AnimeParsing.MIME_HLS,
                        provider = name,
                    )
                }
            }
        }
        throw NetMirrorException.SourceUnavailable("AniNeko: no playable $audio episode")
    }

    private suspend fun resolveAnimeGG(slug: String, ep: Int, audio: String): StreamInfo {
        val seriesPage = fetch("/series/${AnimeParsing.pathSegmentEncode(slug)}", baseUrl)
        val wantedBadge = if (audio == AnimeCanonicalId.AUDIO_DUB) "btn-dubbed" else "btn-subbed"
        var epPath = ""
        for (li in LI_RE.findAll(seriesPage)) {
            val block = li.value
            if (!block.contains("anm_det_pop")) continue
            val strong = AnimeParsing.plain(AnimeParsing.capture("""<strong[^>]*>(.*?)</strong>""", block, IGNORECASE_DOTALL))
            val num = AnimeParsing.capture("""(?:^|\s)(\d+)\s*$""", strong).toIntOrNull()
            if (num != ep) continue
            if (!block.contains(wantedBadge)) continue
            val tag = AnimeParsing.capture("""(<a\b[^>]*class=["'][^"']*anm_det_pop[^"']*["'][^>]*>)""", block, IGNORECASE_DOTALL)
            epPath = AnimeParsing.attr(tag, "href")
            if (epPath.isNotEmpty()) break
        }
        if (epPath.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AnimeGG: episode $ep unavailable")
        }
        val epPage = fetch(AnimeParsing.absoluteUrl(baseUrl, epPath), baseUrl)
        for (tagMatch in TAB_LINK_RE.findAll(epPage)) {
            val tag = tagMatch.value
            val version = if (AnimeParsing.attr(tag, "data-version").startsWith("dub", ignoreCase = true)) {
                AnimeCanonicalId.AUDIO_DUB
            } else {
                AnimeCanonicalId.AUDIO_SUB
            }
            if (version != audio) continue
            val embedId = AnimeParsing.attr(tag, "data-id")
            if (embedId.isEmpty()) continue
            val body = runCatching { fetch("/embed/${AnimeParsing.pathSegmentEncode(embedId)}", baseUrl) }.getOrNull()
                ?: continue
            var raw = AnimeParsing.capture("""var\s+videoSources\s*=\s*(\[.*?\]);""", body, setOf(RegexOption.DOT_MATCHES_ALL))
            if (raw.isEmpty()) continue
            raw = UNQUOTED_KEY_RE.replace(raw, """$1"$2":""")
            raw = SINGLE_QUOTED_VAL_RE.replace(raw, """: "$1"""")
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: continue
            // The page lists one file per quality, lowest first.
            val variants = (0 until arr.length()).mapNotNull { i ->
                val src = arr.optJSONObject(i) ?: return@mapNotNull null
                val file = src.optString("file").ifEmpty { return@mapNotNull null }
                val target = AnimeParsing.absoluteUrl(baseUrl, file)
                if (!AnimeParsing.validHttpUrl(target)) return@mapNotNull null
                StreamVariant(src.optString("label").filter(Char::isDigit).toIntOrNull() ?: 0, target)
            }.sortedByDescending { it.height }
            val best = variants.firstOrNull() ?: continue
            return StreamInfo(
                url = best.url,
                referer = baseUrl.trimEnd('/') + "/",
                mimeType = if (best.url.contains(".m3u8", ignoreCase = true)) {
                    AnimeParsing.MIME_HLS
                } else {
                    AnimeParsing.MIME_MP4
                },
                provider = name,
                height = best.height,
                variants = variants,
            )
        }
        throw NetMirrorException.SourceUnavailable("AnimeGG: no playable source")
    }

    private suspend fun resolveAniZone(slug: String, ep: Int): StreamInfo {
        val path = "/anime/${AnimeParsing.pathSegmentEncode(slug)}/$ep"
        val page = fetch(path, baseUrl.trimEnd('/') + "/anime/$slug")
        val decoded = AnimeParsing.decodeJsonParseArgument(page, """vidstackPlayer\s*\(\s*""")
        val playerObj = JSONObject(decoded)
        val rawSrc = playerObj.optString("src")
        if (rawSrc.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AniZone: missing HLS stream")
        }
        val streamUrl = AnimeParsing.absoluteUrl(baseUrl, rawSrc)
        val rawChapter = playerObj.optString("chapter")
        val chapterUrl = if (rawChapter.isNotEmpty()) {
            AnimeParsing.absoluteUrl(baseUrl, rawChapter).takeIf { AnimeParsing.validHttpUrl(it) }.orEmpty()
        } else {
            ""
        }
        val subArr = playerObj.optJSONArray("subtitles")
        val subtitles = buildList {
            if (subArr != null) {
                for (i in 0 until subArr.length()) {
                    val s = subArr.optJSONObject(i) ?: continue
                    val file = s.optString("file")
                    if (file.isEmpty()) continue
                    val subUrl = AnimeParsing.absoluteUrl(baseUrl, file)
                    if (!AnimeParsing.validHttpUrl(subUrl)) continue
                    add(
                        ExternalSubtitleSpec(
                            url = subUrl,
                            label = s.optString("title"),
                            language = s.optString("language"),
                            mimeType = AnimeParsing.subtitleMime(s.optString("format")),
                            isDefault = s.optBoolean("default", false),
                        ),
                    )
                }
            }
        }
        return StreamInfo(
            url = streamUrl,
            referer = baseUrl.trimEnd('/') + path,
            mimeType = AnimeParsing.MIME_HLS,
            subtitles = subtitles,
            chapterUrl = chapterUrl,
            provider = name,
        )
    }

    companion object {
        const val KIND_ANIMEGG = "animegg"
        const val KIND_ANINEKO = "anineko"
        const val KIND_ANIZONE = "anizone"

        private const val MATCH_CACHE_TTL_MS = 60 * 60 * 1000L
        private const val PAGE_CACHE_TTL_MS = 10 * 60 * 1000L

        private val IGNORECASE_DOTALL = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        private val ANCHOR_RE = Regex("""<a\b[^>]*>.*?</a>""", IGNORECASE_DOTALL)
        private val LI_RE = Regex("""<li\b[^>]*>.*?</li>""", IGNORECASE_DOTALL)
        private val ANINEKO_PANEL_RE = Regex("""<div\b[^>]*class=["'][^"']*nv-server-grid[^"']*["'][^>]*>""", IGNORECASE_DOTALL)
        private val DATA_VIDEO_RE = Regex("""data-video=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val TAB_LINK_RE = Regex("""<a\b[^>]*data-toggle=["']tab["'][^>]*>""", IGNORECASE_DOTALL)
        private val UNQUOTED_KEY_RE = Regex("""([{,]\s*)([A-Za-z_][A-Za-z0-9_]*)\s*:""")
        private val SINGLE_QUOTED_VAL_RE = Regex(""":\s*'([^']*)'""")
    }
}
