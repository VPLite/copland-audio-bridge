package com.copland.audiobridge

import android.content.Context
import android.graphics.Color
import org.json.JSONObject
import java.io.File

data class WallpaperConfig(
    val bassGain: Float = 1.30f,
    val bassFloor: Float = 0.025f,
    val bassPow: Float = 1.15f,
    val midGain: Float = 4.60f,
    val midFloor: Float = 0.004f,
    val midPow: Float = 0.85f,
    val highGain: Float = 7.50f,
    val highFloor: Float = 0.002f,
    val highPow: Float = 0.80f,
    val attack: Float = 34.0f,
    val release: Float = 9.5f,
    val osuScale: Float = 0.14f,
    val osuSnareScale: Float = 0.04f,
    val barLength: Float = 0.105f,
    val waveAmp: Float = 0.055f,
    val ringThreshold: Float = 0.42f,
    val ringDelta: Float = 0.055f,
    val ringCooldown: Float = 0.26f,
    val ringSpeed: Float = 1.55f,
    val gridDensity: Float = 54.0f,
    val brightness: Float = 1.0f,
    val rainIntensity: Float = 1.0f,
    val showHud: Boolean = true,
    val hudOffset: Float = 0.11f,
    val bgHex: String = "#0b0c0e",
    val fgHex: String = "#d8dce0",
    val midHex: String = "#6e737b",
    val fpsActive: Long = 40L,
    val fpsIdle: Long = 20L,
    val reticle: Float = 0.5f, // from the top; the rings are whole only near the middle
    val wordsHome: Float = 0.68f, // the waves with the words in them: on home, in the gap between the tiles
    val wordsLock: Float = 0.66f
) {
    val bgColor: Int get() = parseHex(bgHex, Color.rgb(11, 12, 14))
    val fgColor: Int get() = parseHex(fgHex, Color.rgb(216, 220, 224))
    val midColor: Int get() = parseHex(midHex, Color.rgb(110, 115, 123))

    fun toJson(): JSONObject = JSONObject().apply {
        put("bassGain", bassGain.toDouble())
        put("bassFloor", bassFloor.toDouble())
        put("bassPow", bassPow.toDouble())
        put("midGain", midGain.toDouble())
        put("midFloor", midFloor.toDouble())
        put("midPow", midPow.toDouble())
        put("highGain", highGain.toDouble())
        put("highFloor", highFloor.toDouble())
        put("highPow", highPow.toDouble())
        put("attack", attack.toDouble())
        put("release", release.toDouble())
        put("osuScale", osuScale.toDouble())
        put("osuSnareScale", osuSnareScale.toDouble())
        put("barLength", barLength.toDouble())
        put("waveAmp", waveAmp.toDouble())
        put("ringThreshold", ringThreshold.toDouble())
        put("ringDelta", ringDelta.toDouble())
        put("ringCooldown", ringCooldown.toDouble())
        put("ringSpeed", ringSpeed.toDouble())
        put("gridDensity", gridDensity.toDouble())
        put("brightness", brightness.toDouble())
        put("rainIntensity", rainIntensity.toDouble())
        put("showHud", showHud)
        put("hudOffset", hudOffset.toDouble())
        put("bgHex", bgHex)
        put("fgHex", fgHex)
        put("midHex", midHex)
        put("fpsActive", fpsActive)
        put("fpsIdle", fpsIdle)
        put("reticle", reticle.toDouble())
        put("wordsHome", wordsHome.toDouble())
        put("wordsLock", wordsLock.toDouble())
    }

    fun mergedWith(j: JSONObject): WallpaperConfig {
        fun f(key: String, cur: Float, lo: Float, hi: Float): Float {
            return if (j.has(key) && !j.isNull(key)) j.optDouble(key, cur.toDouble()).toFloat().coerceIn(lo, hi) else cur
        }
        fun s(key: String, cur: String): String {
            return if (j.has(key) && !j.isNull(key)) j.optString(key, cur) else cur
        }
        fun l(key: String, cur: Long, lo: Long, hi: Long): Long {
            return if (j.has(key) && !j.isNull(key)) j.optLong(key, cur).coerceIn(lo, hi) else cur
        }
        return WallpaperConfig(
            bassGain = f("bassGain", bassGain, 0f, 20f),
            bassFloor = f("bassFloor", bassFloor, 0f, 0.5f),
            bassPow = f("bassPow", bassPow, 0.2f, 4f),
            midGain = f("midGain", midGain, 0f, 30f),
            midFloor = f("midFloor", midFloor, 0f, 0.5f),
            midPow = f("midPow", midPow, 0.2f, 4f),
            highGain = f("highGain", highGain, 0f, 40f),
            highFloor = f("highFloor", highFloor, 0f, 0.5f),
            highPow = f("highPow", highPow, 0.2f, 4f),
            attack = f("attack", attack, 1f, 120f),
            release = f("release", release, 0.5f, 60f),
            osuScale = f("osuScale", osuScale, 0f, 0.5f),
            osuSnareScale = f("osuSnareScale", osuSnareScale, 0f, 0.5f),
            barLength = f("barLength", barLength, 0f, 0.4f),
            waveAmp = f("waveAmp", waveAmp, 0f, 0.35f),
            ringThreshold = f("ringThreshold", ringThreshold, 0.05f, 1.5f),
            ringDelta = f("ringDelta", ringDelta, 0.01f, 1f),
            ringCooldown = f("ringCooldown", ringCooldown, 0.05f, 3f),
            ringSpeed = f("ringSpeed", ringSpeed, 0.2f, 6f),
            gridDensity = f("gridDensity", gridDensity, 20f, 120f),
            brightness = f("brightness", brightness, 0.1f, 3f),
            rainIntensity = f("rainIntensity", rainIntensity, 0f, 3f),
            showHud = if (j.has("showHud") && !j.isNull("showHud")) j.optBoolean("showHud", showHud) else showHud,
            hudOffset = f("hudOffset", hudOffset, 0.02f, 0.45f),
            bgHex = s("bgHex", bgHex),
            fgHex = s("fgHex", fgHex),
            midHex = s("midHex", midHex),
            fpsActive = l("fpsActive", fpsActive, 10L, 60L),
            fpsIdle = l("fpsIdle", fpsIdle, 5L, 60L),
            reticle = f("reticle", reticle, 0.1f, 0.9f),
            wordsHome = f("wordsHome", wordsHome, 0.1f, 0.9f),
            wordsLock = f("wordsLock", wordsLock, 0.1f, 0.9f)
        )
    }

    companion object {
        private fun parseHex(hex: String, fallback: Int): Int {
            return runCatching { Color.parseColor(hex.trim()) }.getOrDefault(fallback)
        }
    }
}

object ConfigStore {
    private const val CONFIG_FILE = "config.json"
    private const val SHADER_FILE = "custom.agsl"

    @Volatile
    var config: WallpaperConfig = WallpaperConfig()
        private set

    @Volatile
    var customShader: String? = null
        private set

    @Volatile
    var shaderVersion: Int = 0
        private set

    // Live wallpaper diagnostics exposed to MainActivity & WS get_status
    @Volatile var wallVisible: Boolean = false
        set(value) {
            field = value
            onWallVisibleChanged?.invoke()
        }
    @Volatile var onWallVisibleChanged: (() -> Unit)? = null
    @Volatile var wallWidth: Int = 0
    @Volatile var wallHeight: Int = 0
    @Volatile var wallUsingShader: Boolean = false
    @Volatile var wallShaderErr: String = ""
    @Volatile var wallLastErr: String = ""

    @Volatile
    private var appContext: Context? = null

    fun init(ctx: Context) {
        if (appContext != null) return
        val app = ctx.applicationContext
        appContext = app
        runCatching {
            val f = File(app.filesDir, CONFIG_FILE)
            if (f.exists()) {
                val j = JSONObject(f.readText())
                config = WallpaperConfig().mergedWith(j)
            } else {
                saveConfigToDisk(app)
            }
        }
        runCatching {
            val sf = File(app.filesDir, SHADER_FILE)
            if (sf.exists()) {
                val code = sf.readText()
                if (code.isNotBlank()) {
                    customShader = code
                    shaderVersion++
                }
            }
        }
    }

    fun updateConfig(patch: JSONObject): WallpaperConfig {
        config = config.mergedWith(patch)
        appContext?.let { saveConfigToDisk(it) }
        return config
    }

    fun resetConfig(): WallpaperConfig {
        config = WallpaperConfig()
        appContext?.let { saveConfigToDisk(it) }
        return config
    }

    fun setCustomShader(code: String) {
        customShader = code
        shaderVersion++
        appContext?.let { ctx ->
            runCatching { File(ctx.filesDir, SHADER_FILE).writeText(code) }
            runCatching { ctx.getExternalFilesDir(null)?.let { File(it, SHADER_FILE).writeText(code) } }
        }
    }

    fun clearCustomShader() {
        customShader = null
        shaderVersion++
        wallShaderErr = ""
        appContext?.let { ctx ->
            runCatching { File(ctx.filesDir, SHADER_FILE).delete() }
            runCatching { ctx.getExternalFilesDir(null)?.let { File(it, SHADER_FILE).delete() } }
        }
    }

    private fun saveConfigToDisk(ctx: Context) {
        val text = config.toJson().toString(2)
        runCatching { File(ctx.filesDir, CONFIG_FILE).writeText(text) }
        runCatching { ctx.getExternalFilesDir(null)?.let { File(it, CONFIG_FILE).writeText(text) } }
    }
}
