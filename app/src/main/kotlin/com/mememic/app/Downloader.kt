package com.mememic.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Finds meme sounds at a "source" link and downloads them. A source can be:
 *  - a direct audio link (…/bruh.mp3)
 *  - a JSON list, e.g. [{"name":"Bruh","url":"https://…/bruh.mp3"}, …] (key names are flexible,
 *    and nested objects/arrays are searched too)
 *  - a web page: every link to an .mp3/.wav/.ogg/.m4a/.aac/.opus/.flac file on it is found
 */
object Downloader {
    data class Found(val name: String, val url: String)

    private val AUDIO_EXT = Regex("""\.(mp3|wav|ogg|oga|m4a|aac|opus|flac|webm)(\?[^\s"'<>]*)?$""", RegexOption.IGNORE_CASE)
    private val ABS_LINK = Regex("""(?:https?:)?//[^\s"'<>()\\]+?\.(?:mp3|wav|ogg|oga|m4a|aac|opus|flac)(?:\?[^\s"'<>()\\]*)?""", RegexOption.IGNORE_CASE)
    private val REL_LINK = Regex("""["'(]((?:\.{0,2}/)?[^\s"'<>()\\:]+?\.(?:mp3|wav|ogg|oga|m4a|aac|opus|flac)(?:\?[^\s"'<>()\\]*)?)["')]""", RegexOption.IGNORE_CASE)
    /** Pages like myinstants: <button onclick="play('/media/sounds/x.mp3', …)" title="Play Nice Name sound"> */
    private val PLAY_TITLED = Regex("""play\(\s*['"]([^'"]+?\.(?:mp3|wav|ogg|m4a|aac|opus))['"][^>]*?title="Play (.+?)(?: sound)?"""", RegexOption.IGNORE_CASE)
    private val NAME_KEYS = listOf("name", "title", "label", "text", "caption", "description")
    private const val UA = "Mozilla/5.0 (Linux; Android) MemeMic/1.0"
    private const val MAX_PAGE = 8 * 1024 * 1024
    private const val MAX_FILE = 15 * 1024 * 1024

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(6) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IllegalStateException("Redirect without location")
                c.disconnect(); u = URL(u, loc); return@repeat
            }
            if (code == 404) { c.disconnect(); throw NoResults() }
            if (code !in 200..299) { c.disconnect(); throw IllegalStateException("HTTP $code from ${u.host}") }
            return c
        }
        throw IllegalStateException("Too many redirects")
    }

    /** Built-in source (Indian memes on myinstants); more can be added in the app */
    const val DEFAULT_SOURCE = "https://www.myinstants.com/en/index/in/"

    /** myinstants pages offered as one-tap sources. {r} = region (in = India, us = global) */
    data class Section(val label: String, val path: String)
    val SECTIONS = listOf(
        Section("🔥 Trending", "/en/index/{r}/"),
        Section("🏆 Best of all time", "/en/best_of_all_time/{r}/"),
        Section("😂 Memes", "/en/categories/memes/{r}/"),
        Section("😮 Reactions", "/en/categories/reactions/{r}/"),
        Section("🚀 Viral", "/en/categories/viral/{r}/"),
        Section("🎮 Games", "/en/categories/games/{r}/"),
        Section("🎬 Movies", "/en/categories/movies/{r}/"),
        Section("📺 TV", "/en/categories/television/{r}/"),
        Section("🎵 Music", "/en/categories/music/{r}/"),
        Section("💥 Sound effects", "/en/categories/sound%20effects/{r}/"),
        Section("💬 WhatsApp audios", "/en/categories/whatsapp%20audios/{r}/"),
        Section("📱 TikTok trends", "/en/categories/tiktok%20trends/{r}/"),
        Section("⚽ Sports", "/en/categories/sports/{r}/"),
        Section("🗳 Politics", "/en/categories/politics/{r}/"),
        Section("🍥 Anime", "/en/categories/anime%20&%20manga/{r}/"),
        Section("🤡 Pranks", "/en/categories/pranks/{r}/"),
    )
    fun sectionUrl(sec: Section, region: String) = "https://www.myinstants.com" + sec.path.replace("{r}", region)
    fun searchUrl(q: String) = "https://www.myinstants.com/en/search/?name=" + java.net.URLEncoder.encode(q.trim(), "UTF-8")

    /** Thrown when a page simply has no results (myinstants answers an empty search with 404) */
    class NoResults : Exception("No results")

    /** [page] > 1 asks for the next page of a paged site (adds ?page=N) */
    fun pageUrl(source: String, page: Int): String {
        val url = source.trim().let { if (!it.startsWith("http://") && !it.startsWith("https://")) "https://$it" else it }
        if (page <= 1) return url
        val noPage = url.replace(Regex("([?&])page=\\d+&?"), "$1").trimEnd('?', '&')
        return noPage + (if ('?' in noPage) "&" else "?") + "page=$page"
    }

    /** Look at [source] (page [page]) and list the sounds it offers. Blocking. */
    fun find(source: String, page: Int = 1): List<Found> {
        val url = pageUrl(source, page)
        if (AUDIO_EXT.containsMatchIn(URL(url).path)) return listOf(Found(nameFromUrl(url), url))
        val c = open(url)
        try {
            val type = c.contentType ?: ""
            val finalUrl = c.url.toString()
            if (type.startsWith("audio/")) return listOf(Found(nameFromUrl(finalUrl), finalUrl))
            val text = c.inputStream.use { ins ->
                val b = ins.readNBytesCompat(MAX_PAGE)
                String(b, Charsets.UTF_8)
            }
            val t = text.trimStart()
            val out = LinkedHashMap<String, Found>()
            if (t.startsWith("[") || t.startsWith("{")) {
                runCatching { walkJson(JSONTokener(t).nextValue(), finalUrl, null, out) }
            }
            if (out.isEmpty()) scanHtml(text, finalUrl, out)
            return out.values.take(1000)
        } finally { c.disconnect() }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val bo = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (bo.size() < max) {
            val n = read(buf); if (n < 0) break
            bo.write(buf, 0, n)
        }
        return bo.toByteArray()
    }

    private fun walkJson(v: Any?, base: String, parentName: String?, out: MutableMap<String, Found>) {
        when (v) {
            is JSONObject -> {
                val name = NAME_KEYS.firstNotNullOfOrNull { k -> v.optString(k).takeIf { it.isNotBlank() && !looksLikeAudio(it) } } ?: parentName
                for (k in v.keys()) {
                    val x = v.opt(k)
                    if (x is String && looksLikeAudio(x)) add(x, base, name ?: k.takeIf { it.length > 2 && !it.matches(Regex("(?i)url|mp3|src|file|sound|audio|link|path")) }, out)
                    else if (x is JSONObject || x is JSONArray) walkJson(x, base, if (x is JSONObject) null else name, out)
                }
            }
            is JSONArray -> for (i in 0 until v.length()) walkJson(v.opt(i), base, parentName, out)
            is String -> if (looksLikeAudio(v)) add(v, base, parentName, out)
        }
    }

    private fun looksLikeAudio(s: String) = s.length < 2000 && AUDIO_EXT.containsMatchIn(s.substringBefore('#'))

    private fun scanHtml(html: String, base: String, out: MutableMap<String, Found>) {
        // named buttons first, so their nice titles win over file names
        PLAY_TITLED.findAll(html).forEach { add(it.groupValues[1], base, unescape(it.groupValues[2]), out) }
        ABS_LINK.findAll(html).forEach { add(it.value, base, null, out) }
        REL_LINK.findAll(html).forEach { add(it.groupValues[1], base, null, out) }
    }

    private fun add(raw: String, base: String, name: String?, out: MutableMap<String, Found>) {
        val u = runCatching {
            val r = raw.replace("\\/", "/").replace("&amp;", "&")
            if (r.startsWith("//")) "https:$r" else URL(URL(base), r).toString()
        }.getOrNull() ?: return
        if (!u.startsWith("http")) return
        if (out.containsKey(u)) return
        out[u] = Found(name?.trim()?.take(60)?.ifEmpty { null } ?: nameFromUrl(u), u)
    }

    private fun unescape(s: String) = s.replace("&#39;", "'").replace("&#x27;", "'").replace("&quot;", "\"")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    fun nameFromUrl(u: String): String {
        val last = URL(u).path.substringAfterLast('/').substringBeforeLast('.')
        return runCatching { URLDecoder.decode(last, "UTF-8") }.getOrDefault(last)
            .replace(Regex("[_\\-+]+"), " ").replace(Regex("\\s+"), " ").trim()
            .replaceFirstChar { it.uppercase() }.ifEmpty { "Sound" }.take(60)
    }

    /** Download one sound and add it to the library. Blocking. */
    fun download(ctx: Context, f: Found): SoundStore.Sound {
        val tmp = File.createTempFile("meme_dl", ".bin", ctx.cacheDir)
        try {
            val c = open(f.url)
            try {
                c.inputStream.use { ins ->
                    tmp.outputStream().use { os ->
                        val buf = ByteArray(16384); var total = 0
                        while (true) {
                            val n = ins.read(buf); if (n < 0) break
                            total += n; if (total > MAX_FILE) throw IllegalStateException("File too big (over 15 MB)")
                            os.write(buf, 0, n)
                        }
                    }
                }
            } finally { c.disconnect() }
            return SoundStore.addFile(ctx, tmp, f.name)
        } finally { tmp.delete() }
    }
}
