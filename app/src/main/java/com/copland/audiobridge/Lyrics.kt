package com.copland.audiobridge

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.abs

/** A line of the song: when it begins, in seconds, and its words. */
data class LyricLine(val t: Double, val text: String)

/** Words of the song from lrclib.net (free, no key), the way the signal-clock widget finds them. */
object Lyrics {
    const val WIDTH = 24
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "CoplandLyrics").apply { isDaemon = true } }
    private var asked = ""

    @Volatile
    private var found: Pair<String, List<LyricLine>> = "" to emptyList()

    /** The lines of this song, or none while they are looked up or when there are none. */
    fun of(title: String, artist: String, duration: Double): List<LyricLine> {
        val key = "$title|$artist"
        if (title.isNotBlank() && key != asked) {
            asked = key
            worker.execute {
                val lines = runCatching { find(cleanTitle(title), cleanArtist(artist), duration) }.getOrDefault(emptyList())
                found = key to lines
            }
        }
        return found.takeIf { it.first == key }?.second ?: emptyList()
    }

    fun cleanTitle(raw: String): String {
        val t = raw.replace(Regex("^(.{2,}?)\\s*[(\\[（【].*$"), "$1").trim()
        return t.replace(Regex("(?i)^(.{2,}?)\\s+-\\s+(?:remaster|live|acoustic|radio|edit|ver\\.?|version|single|mono|stereo|demo|mix|instrumental|20\\d\\d|19\\d\\d).*$"), "$1").trim()
    }

    fun cleanArtist(raw: String): String = raw.replace(" - Topic", "").replace(Regex("^(.{2,}?)\\s*[(\\[（【].*$"), "$1").trim()

    private fun letters(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun find(title: String, artist: String, duration: Double): List<LyricLine> {
        val tries = listOfNotNull(
            if (artist.isNotEmpty()) "track_name=${enc(title)}&artist_name=${enc(artist)}" else null,
            "q=${enc(title)}"
        )
        for (q in tries) {
            val rows = JSONArray(get("https://lrclib.net/api/search?$q"))
            val best = (0 until rows.length()).map { rows.getJSONObject(it) }
                .filter { !it.optBoolean("instrumental") && words(it).isNotBlank() && same(it, title) }
                .minByOrNull {
                    (if (synced(it).isNotBlank()) 0.0 else 500.0) +
                        (if (artist.isNotEmpty() && letters(it.optString("artistName")).contains(letters(artist))) 0.0 else 200.0) +
                        (if (duration > 0) minOf(400.0, abs(it.optDouble("duration", 0.0) - duration) * 10) else 0.0)
                } ?: continue
            return chunks(if (synced(best).isNotBlank()) parse(synced(best)) else spread(words(best), duration), duration)
        }
        return emptyList()
    }

    private fun synced(r: JSONObject) = if (r.isNull("syncedLyrics")) "" else r.optString("syncedLyrics")

    private fun words(r: JSONObject) = synced(r).ifBlank { if (r.isNull("plainLyrics")) "" else r.optString("plainLyrics") }

    private fun same(r: JSONObject, title: String): Boolean {
        val a = letters(r.optString("trackName"))
        val b = letters(title)
        return a.isNotEmpty() && b.isNotEmpty() && (a.contains(b) || b.contains(a))
    }

    private val STAMP = Regex("^\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?](?:\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?])*\\s*(.+)$")

    fun parse(lrc: String): List<LyricLine> = lrc.lines().mapNotNull { l ->
        STAMP.find(l.trim())?.destructured?.let { (m, s, f, text) ->
            LyricLine(m.toInt() * 60 + s.toInt() + (if (f.isEmpty()) 0.0 else "0.$f".toDouble()), text.trim())
        }
    }.filter { it.text.isNotEmpty() }.sortedBy { it.t }

    /** Words without times: evenly over the song. */
    fun spread(text: String, duration: Double): List<LyricLine> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("[") }
        val step = ((if (duration > 20) duration else maxOf(60.0, lines.size * 4.2)) / maxOf(1, lines.size)).coerceIn(2.5, 6.5)
        return lines.mapIndexed { i, l -> LyricLine(2.0 + i * step, l) }
    }

    /** Lines longer than the room for words become several, each at its share of the time. */
    fun chunks(lines: List<LyricLine>, duration: Double): List<LyricLine> = lines.flatMapIndexed { i, l ->
        val parts = ArrayList<String>()
        for (w in l.text.split(Regex("\\s+")).flatMap { it.chunked(WIDTH) }) {
            if (parts.isNotEmpty() && parts.last().length + 1 + w.length <= WIDTH) parts[parts.size - 1] = parts.last() + " " + w else parts.add(w)
        }
        val end = if (i + 1 < lines.size) lines[i + 1].t else l.t + maxOf(4.5, l.text.length * 0.18 + 2.5)
        val span = (end - l.t).coerceIn(0.25, maxOf(4.5, l.text.length * 0.22 + 3.0))
        val total = maxOf(1, parts.sumOf { it.length })
        var before = 0
        parts.map { p -> LyricLine(l.t + span * before / total, p).also { before += p.length } }
    }

    /** What is sung at this second and how much of it has been typed out (0..1); null between the lines. */
    fun at(lines: List<LyricLine>, pos: Double): Pair<String, Float>? {
        val i = lines.indexOfLast { it.t <= pos }
        if (i < 0) return null
        val until = if (i + 1 < lines.size) minOf(lines[i + 1].t, lines[i].t + 7.5) else lines[i].t + 7
        if (pos > until) return null
        return lines[i].text to ((pos - lines[i].t) / ((until - lines[i].t) * 0.35).coerceIn(0.15, 0.65)).coerceIn(0.0, 1.0).toFloat()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "copland-audio-bridge")
        try {
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }
}
