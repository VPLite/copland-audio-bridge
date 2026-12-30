package com.copland.audiobridge

import android.annotation.SuppressLint
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** What a home server says about itself: is there light, when it goes, what it is doing. */
data class LainState(
    val mains: Boolean?,
    val from: Double,
    val to: Double,
    val doing: String,
    val percent: Int,
    val problem: String,
    val onAir: String
)

/**
 * Optional: files/lain.json holds {"url", "pin", "key"}: an https address, the SHA-256 of its certificate and the key it asks for.
 * Nothing of it is in this repository, and without the file the wallpaper simply knows nothing of it.
 */
object LainLink {
    private const val FILE = "lain.json"
    private const val EVERY_MS = 15_000L
    private const val STALE_MS = 60_000L
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "CoplandLain").apply { isDaemon = true } }
    private var askedAt = 0L

    @Volatile private var last: LainState? = null
    @Volatile private var lastAt = 0L
    @Volatile var status = "OFF"
        private set

    fun read(ctx: Context): JSONObject? = runCatching { JSONObject(File(ctx.filesDir, FILE).readText()) }.getOrNull()

    fun setKey(ctx: Context, key: String) {
        val j = read(ctx) ?: JSONObject()
        File(ctx.filesDir, FILE).writeText(j.put("key", key.trim()).toString())
        askedAt = 0L
    }

    /** The newest answer, null without one in the last minute. Asks again by itself. */
    fun state(ctx: Context, nowMs: Long): LainState? {
        if (nowMs - askedAt >= EVERY_MS || askedAt == 0L) {
            askedAt = nowMs
            worker.execute {
                status = try {
                    val j = read(ctx)
                    if (j == null || j.optString("url").isEmpty()) "OFF"
                    else if (j.optString("key").isEmpty()) "NO KEY"
                    else {
                        last = parse(JSONObject(ask(j.getString("url"), j.getString("pin"), j.getString("key"))))
                        lastAt = nowMs
                        "ONLINE"
                    }
                } catch (e: WrongKey) {
                    "WRONG KEY"
                } catch (e: Exception) {
                    "NO LINK"
                }
            }
        }
        return last?.takeIf { nowMs - lastAt < STALE_MS }
    }

    private class WrongKey : Exception()

    fun parse(j: JSONObject): LainState {
        val power = j.optJSONObject("power")
        val now = j.optJSONObject("now")
        val people = j.optJSONArray("streamers")
        return LainState(
            mains = power?.takeIf { !it.isNull("mains") }?.optBoolean("mains"),
            from = power?.optDouble("from", 0.0)?.takeIf { !it.isNaN() } ?: 0.0,
            to = power?.optDouble("to", 0.0)?.takeIf { !it.isNaN() } ?: 0.0,
            doing = now?.optString("text").orEmpty(),
            percent = now?.takeIf { !it.isNull("pct") }?.optInt("pct", -1) ?: -1,
            problem = j.optJSONArray("problems")?.takeIf { it.length() > 0 }?.optString(0).orEmpty(),
            onAir = people?.let { p -> (0 until p.length()).map { p.getJSONObject(it) }.firstOrNull { it.optBoolean("live") }?.optString("name") }.orEmpty()
        )
    }

    private fun ask(url: String, pin: String, key: String): String {
        val c = URL(url).openConnection() as HttpsURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        // Its certificate is made at home: exactly this one is trusted, by its fingerprint, whatever name it carries.
        c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Pinned(pin)), null) }.socketFactory
        c.setHostnameVerifier { _, _ -> true }
        c.setRequestProperty("Authorization", "Bearer $key")
        try {
            if (c.responseCode == 401) throw WrongKey()
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    @SuppressLint("CustomX509TrustManager")
    private class Pinned(pin: String) : X509TrustManager {
        private val wanted = pin.filter { it.isLetterOrDigit() }.uppercase()

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val got = chain?.firstOrNull()?.encoded?.let { MessageDigest.getInstance("SHA-256").digest(it) }?.joinToString("") { "%02X".format(it) }
            if (wanted.length != 64 || got != wanted) throw CertificateException("another certificate")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("no clients")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
