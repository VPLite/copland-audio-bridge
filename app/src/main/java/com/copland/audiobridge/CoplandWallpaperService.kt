package com.copland.audiobridge

import android.annotation.TargetApi
import android.app.KeyguardManager
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native Android Live Wallpaper rendering the Copland OS // Protocol 7 ASCII CRT shader,
 * driven directly by AudioBridgeService AND live-configurable via ConfigStore (no APK rebuilds!).
 */
class CoplandWallpaperService : WallpaperService() {

    override fun onCreate() {
        super.onCreate()
        ConfigStore.init(this)
    }

    override fun onCreateEngine(): Engine = CoplandEngine()

    companion object {
        /** The names a shader declares, without those in its comments. */
        internal fun uniforms(code: String): Set<String> =
            Regex("""\buniform\s+\w+\s+(\w+)""").findAll(code.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), " ")).map { it.groupValues[1] }.toSet()

        // 16 ASCII glyphs (16x24 each, 256x24 total): ' ', '.', ':', '-', '=', '+', '*', '#', '%', '@', '|', '/', '\', '0', '1', '~'
        private const val DEFAULT_AGSL = """
            uniform shader font;
            uniform float2 atlasSize;
            uniform float2 size;
            uniform float time;
            uniform float4 base;
            uniform float4 fg;
            uniform float4 mid;
            uniform float4 warnCol;
            uniform float4 chgCol;
            uniform float kick;
            uniform float snare;
            uniform float hihat;
            uniform float energy;
            uniform float live;
            uniform float extra;
            uniform float ringProg;
            uniform float ringAlpha;
            uniform float batLevel;
            uniform float lowBat;
            uniform float charge;
            uniform float osuAmt;
            uniform float osuSnareAmt;
            uniform float barLenMax;
            uniform float waveAmpExtra;
            uniform float middle;
            uniform float axis;
            uniform float wordsHalf;
            uniform float gridDensity;
            uniform float brightness;
            uniform float rainAmt;

            float hash21(float2 p) {
              p = fract(p * float2(123.34, 456.21));
              p += dot(p, p + 45.32);
              return fract(p.x * p.y);
            }

            float sampleGlyph(float idx, float2 lu) {
              float2 g = (lu - 0.5) * float2(1.06, 1.04) + 0.5;
              if (g.x < 0.0 || g.x > 1.0 || g.y < 0.0 || g.y > 1.0) { return 0.0; }
              float u = (clamp(floor(idx + 0.5), 0.0, 15.0) + g.x) / 16.0;
              return font.eval(float2(u * atlasSize.x, g.y * atlasSize.y)).r;
            }

            half4 main(float2 p) {
              float2 uv = p / size;
              float aspect = size.x / size.y;
              float2 cFull = (uv - float2(0.5, middle)) * float2(aspect, 1.0);

              float cw = min(size.x, size.y) / max(20.0, gridDensity);
              float2 cs = float2(cw, cw * 1.5);
              float2 cell = floor(p / cs);
              float2 lu = fract(p / cs);
              float2 cc = (cell + 0.5) * cs;
              float2 cuv = cc / size;
              float2 c = (cuv - float2(0.5, middle)) * float2(aspect, 1.0);

              float vig = 1.0 - dot(cFull, cFull) * 0.45;
              float3 col = base.rgb * clamp(vig, 0.55, 1.0);
              float scan = 0.5 + 0.5 * sin(p.y * 2.1);
              col *= 0.94 + 0.06 * scan;

              float glyphIdx = 0.0;
              float intensity = 0.0;
              float t = time + extra;

              // 1. Subtle Wired binary/telemetry stream
              float colSeed = hash21(float2(cell.x, 7.0));
              if (colSeed > 0.42 && rainAmt > 0.01) {
                float rows = size.y / cs.y;
                float head = fract((time + extra * 0.35) * (0.025 + 0.035 * colSeed) + colSeed * 7.0) * (rows + 28.0) - 14.0;
                float dy = head - cell.y;
                if (dy >= 0.0 && dy < 16.0) {
                  float trail = exp(-dy * 0.28);
                  float bit = floor(hash21(cell + floor(time * 0.8 + colSeed * 5.0)) * 4.0);
                  glyphIdx = bit < 1.5 ? 1.0 : (bit < 2.5 ? 2.0 : (bit < 3.25 ? 13.0 : 14.0));
                  intensity = (0.14 + 0.16 * energy) * trail * rainAmt;
                }
              }

              // 2. Orthographic Navi coordinate grid + '+' crosshairs
              float2 gridP = c * 9.0;
              float2 gCell = abs(fract(gridP - 0.5) - 0.5);
              float onH = step(gCell.y, 0.048);
              float onV = step(gCell.x, 0.048);
              if (onH > 0.5 && onV > 0.5) {
                glyphIdx = 5.0;
                intensity = max(intensity, 0.26 + 0.08 * energy);
              } else if (onH > 0.5 && gCell.x < 0.20) {
                glyphIdx = 3.0;
                intensity = max(intensity, 0.16);
              } else if (onV > 0.5 && gCell.y < 0.20) {
                glyphIdx = 10.0;
                intensity = max(intensity, 0.16);
              }

              // 3. Protocol 7 concentric ASCII reticle with REAL osu!-style beat bounce & radial corona
              float osuScale = 1.0 + osuAmt * kick + osuSnareAmt * snare;
              float rRaw = length(c);
              float2 rc = c / osuScale;
              float r = length(rc);
              float ang = atan(rc.y, rc.x);
              float angFrac = fract((ang + 1.5707963) / 6.2831853);
              float inBatArc = step(angFrac, batLevel);

              float ring1 = exp(-abs(r - 0.21) * 110.0) * mix(0.28, 1.0, inBatArc);
              float ring2 = exp(-abs(r - 0.28) * 95.0);
              float seg = step(0.15, sin(ang * 12.0 + t * 0.18));
              float ring3 = exp(-abs(r - 0.33) * 90.0) * seg;
              float tickMask = step(0.88, cos(ang * 24.0 - t * 0.12)) * step(0.31, r) * step(r, 0.355);

              // Radial osu!-style ASCII '#' bar corona driven by REAL bass / mid / high
              float barCount = 32.0;
              float barPos = angFrac * barCount;
              float barId = floor(barPos);
              float barFrac = fract(barPos);
              float sym = abs((barId / barCount) * 2.0 - 1.0);
              float bandVal = sym < 0.35
                ? (kick * 0.95 + snare * 0.22)
                : (sym < 0.72 ? (snare * 0.95 + kick * 0.22) : (hihat * 0.92 + snare * 0.28));
              float barMod = 0.68 + 0.32 * sin(t * 2.8 + barId * 1.7 + hash21(float2(barId, 3.0)) * 6.28);
              float barLen = live * (0.01 + barLenMax * clamp(bandVal * barMod, 0.0, 1.25));
              float inBarAng = step(abs(barFrac - 0.5), 0.22);
              float barMask = live * inBarAng * step(0.34, r) * step(r, 0.34 + barLen);

              // Real kick-triggered expanding ASCII shockwave ring
              float echoR = 0.34 + ringProg * 0.30;
              float echoRing = ringAlpha * exp(-abs(rRaw - echoR) * 70.0) * 0.78;

              float pulse = 1.0 + 0.35 * charge * (0.65 + 0.35 * sin(time * 2.5))
                                + 0.25 * lowBat * (0.5 + 0.5 * sin(time * 4.0))
                                + 0.55 * kick + 0.20 * snare;
              float reticle = (ring1 * 0.60 + ring2 * 0.38 + ring3 * 0.48 + tickMask * 0.52) * pulse
                            + barMask * (0.76 + 0.24 * kick)
                            + echoRing;

              if (reticle > 0.16) {
                if (tickMask > 0.5) {
                  float aNorm = fract((ang + 3.14159) / 3.14159);
                  glyphIdx = (aNorm < 0.125 || aNorm > 0.875) ? 3.0 : (aNorm < 0.375 ? 11.0 : (aNorm < 0.625 ? 10.0 : 12.0));
                } else if (reticle > 0.48) {
                  glyphIdx = 7.0;
                } else if (reticle > 0.32) {
                  glyphIdx = 6.0;
                } else if (reticle > 0.22) {
                  glyphIdx = 4.0;
                } else {
                  glyphIdx = 2.0;
                }
                intensity = max(intensity, clamp(reticle * 0.76, 0.0, 0.76));
              }

              // Where the words stand nothing else is drawn, so they stay readable
              bool words = abs(cuv.y - axis) < 0.0135 && abs(cuv.x - 0.5) < wordsHalf;

              // Center axis hairlines
              float cellW = cs.x / size.y;
              float cellH = cs.y / size.y;
              if (abs(rc.x) < cellW * 0.55 && abs(rc.y) < 0.34 && abs(rc.y) > 0.03) {
                glyphIdx = 10.0;
                intensity = max(intensity, 0.22 + 0.10 * kick);
              }
              if (abs(rc.y) < cellH * 0.55 && abs(rc.x) < 0.34 && abs(rc.x) > 0.03) {
                glyphIdx = 3.0;
                intensity = max(intensity, 0.22 + 0.10 * snare);
              }
              if (r < 0.016) {
                glyphIdx = 9.0;
                intensity = max(intensity, 0.48 + 0.35 * kick);
              }

              // 4. The Wired signal waveforms (3 harmonic ASCII waves driven by REAL bass/mid/high)
              float waveMax = 0.0;
              for (int i = 0; i < 3; i++) {
                float fi = float(i);
                float b = i == 0 ? kick : (i == 1 ? snare : hihat);
                float amp = (0.018 + 0.008 * fi) + live * (waveAmpExtra * b + 0.025 * energy);
                float freq = 5.5 + fi * 3.1;
                float speed = 0.45 + fi * 0.22;
                float yWave = amp * sin(cuv.x * freq + t * speed + fi * 1.7)
                            + (amp * 0.45) * cos(cuv.x * (freq * 2.3) - t * (speed * 1.4));
                float d = abs(cuv.y - axis - yWave);
                float w = exp(-d * (68.0 - 16.0 * b * live)) * (0.62 - fi * 0.12) * (live > 0.5 ? (0.45 + 0.72 * max(b, energy * 0.6)) : 0.75);
                waveMax = max(waveMax, w);
              }
              if (waveMax > 0.15) {
                glyphIdx = waveMax > 0.50 ? 9.0 : (waveMax > 0.38 ? 8.0 : (waveMax > 0.26 ? 15.0 : 3.0));
                intensity = max(intensity, clamp(waveMax * 0.80, 0.0, 0.88));
              }
              if (words) intensity = 0.0;

              // 5. Slow vertical sync-bar / interference sweep
              float sweepY = fract(time * 0.055);
              float sweepDist = abs(cuv.y - sweepY);
              float sweep = exp(-sweepDist * 45.0) * 0.05;
              float sweepLine = exp(-sweepDist * 380.0) * 0.08;
              col = mix(col, fg.rgb, sweep + sweepLine);
              if (sweepDist < 0.012 && hash21(cell + floor(time * 6.0)) > 0.65) {
                glyphIdx = hash21(cell * 1.7 + floor(time * 8.0)) > 0.5 ? 11.0 : 12.0;
                intensity = max(intensity, 0.28);
              }

              float3 activeFg = fg.rgb;
              activeFg = mix(activeFg, chgCol.rgb, charge * 0.35);
              activeFg = mix(activeFg, warnCol.rgb, lowBat * 0.55);

              float g = sampleGlyph(glyphIdx, lu);
              float scaledInt = clamp(intensity * brightness, 0.0, 0.96);
              float3 glyphCol = mix(mid.rgb, activeFg, clamp(scaledInt * 1.4, 0.0, 1.0));
              col = mix(col, glyphCol, g * scaledInt);

              float grain = (hash21(floor(p) + fract(time * 7.3) * 100.0) - 0.5) * 0.025;
              col += grain;

              float3 outRgb = clamp(col, 0.0, 1.0);
              return half4(half(outRgb.r), half(outRgb.g), half(outRgb.b), half(1.0));
            }
        """
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private class AsciiShaderRenderer(
        private val shader: RuntimeShader,
        code: String,
        private val atlasW: Float,
        private val atlasH: Float
    ) {
        private val paint = Paint()

        // Setting a uniform the shader does not have kills a debuggable app past any catch: the text of Android's error is broken there.
        private val known = uniforms(code)

        fun draw(
            c: Canvas,
            w: Float,
            h: Float,
            time: Float,
            extra: Float,
            cfg: WallpaperConfig,
            kick: Float,
            snare: Float,
            hihat: Float,
            energy: Float,
            live: Boolean,
            ringProg: Float,
            ringAlpha: Float,
            batLevel: Float,
            lowBat: Boolean,
            charge: Boolean,
            fg: Int,
            md: Int,
            middle: Float,
            axis: Float,
            wordsHalf: Float,
            light: Float,
            rain: Float
        ) {
            val bg = cfg.bgColor
            fun setSafe(name: String, v: Float) { if (name in known) runCatching { shader.setFloatUniform(name, v) } }
            fun setSafe2(name: String, a: Float, b: Float) { if (name in known) runCatching { shader.setFloatUniform(name, a, b) } }
            fun setSafeColor(name: String, col: Int) {
                if (name in known) runCatching { shader.setFloatUniform(name, Color.red(col) / 255f, Color.green(col) / 255f, Color.blue(col) / 255f, 1f) }
            }

            setSafe2("size", w, h)
            setSafe2("atlasSize", atlasW, atlasH)
            setSafe("time", time)
            setSafe("extra", extra)
            setSafeColor("base", bg)
            setSafeColor("fg", fg)
            setSafeColor("mid", md)
            setSafeColor("warnCol", Color.rgb(224, 108, 117))
            setSafeColor("chgCol", Color.rgb(152, 195, 121))
            setSafe("kick", kick)
            setSafe("snare", snare)
            setSafe("hihat", hihat)
            setSafe("energy", energy)
            setSafe("live", if (live) 1f else 0f)
            setSafe("ringProg", ringProg)
            setSafe("ringAlpha", ringAlpha)
            setSafe("batLevel", batLevel)
            setSafe("lowBat", if (lowBat) 1f else 0f)
            setSafe("charge", if (charge) 1f else 0f)
            setSafe("osuAmt", cfg.osuScale)
            setSafe("osuSnareAmt", cfg.osuSnareScale)
            setSafe("barLenMax", cfg.barLength)
            setSafe("waveAmpExtra", cfg.waveAmp)
            setSafe("middle", middle)
            setSafe("axis", axis)
            setSafe("wordsHalf", wordsHalf)
            setSafe("gridDensity", cfg.gridDensity)
            setSafe("brightness", cfg.brightness * light)
            setSafe("rainAmt", cfg.rainIntensity * rain)
            paint.shader = shader
            c.drawRect(0f, 0f, w, h, paint)
        }
    }

    private inner class CoplandEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())

        private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }
        private val fallbackAsciiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.LEFT
        }
        private val rowSb = StringBuilder(64)

        private var atlasBmp: Bitmap? = null
        private var shaderRenderer: AsciiShaderRenderer? = null
        private var builtShaderVersion = -1

        private var visible = false
        private var width = 0
        private var height = 0
        private var lastFrameMs = 0L
        private var simTime = 0f
        private var phaseExtra = 0f

        private var sLevel = 0f
        private var sBass = 0f
        private var sMid = 0f
        private var sHigh = 0f
        private val tempo = Tempo()
        private val wordsLine = Words()
        private var lastLookMs = 0L
        private var locked = false
        private var lain: LainState? = null

        private var ringProg = 0f
        private var ringActive = false

        private var lastBatReadMs = 0L
        private var batPct = 100
        private var batCharging = false
        private var batTempC = 0

        private val drawRunnable = object : Runnable {
            override fun run() {
                if (!visible) return
                val delayMs = drawFrame()
                handler.postDelayed(this, delayMs)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w
            height = h
            ConfigStore.wallWidth = w
            ConfigStore.wallHeight = h
            if (visible) scheduleNext(0L)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            ConfigStore.wallVisible = visible
            handler.removeCallbacks(drawRunnable)
            if (visible) {
                lastFrameMs = SystemClock.uptimeMillis()
                scheduleNext(0L)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            ConfigStore.wallVisible = false
            handler.removeCallbacks(drawRunnable)
            super.onSurfaceDestroyed(holder)
        }

        private fun scheduleNext(delayMs: Long) {
            handler.removeCallbacks(drawRunnable)
            if (visible) handler.postDelayed(drawRunnable, delayMs)
        }

        private fun ensureShader(): AsciiShaderRenderer? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            val targetVer = ConfigStore.shaderVersion
            if (targetVer == builtShaderVersion) return shaderRenderer
            builtShaderVersion = targetVer

            val code = ConfigStore.customShader ?: DEFAULT_AGSL
            val built = runCatching {
                val bmp = atlasBmp ?: BitmapFactory.decodeResource(
                    resources,
                    R.drawable.ascii_atlas,
                    BitmapFactory.Options().apply { inScaled = false }
                )?.also { atlasBmp = it } ?: throw IllegalStateException("ascii_atlas missing")
                val atlasShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                check("font" in uniforms(code)) { "no 'uniform shader font' in the shader" }
                val runtime = RuntimeShader(code)
                runtime.setInputShader("font", atlasShader)
                ConfigStore.wallShaderErr = ""
                AsciiShaderRenderer(runtime, code, bmp.width.toFloat(), bmp.height.toFloat())
            }.getOrElse { ex ->
                ConfigStore.wallShaderErr = ex.message?.take(120) ?: "shader compile failed"
                // Fall back to default built-in shader if custom shader failed
                if (code !== DEFAULT_AGSL) {
                    runCatching {
                        val bmp = atlasBmp ?: return@runCatching null
                        val atlasShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        val runtime = RuntimeShader(DEFAULT_AGSL)
                        runtime.setInputShader("font", atlasShader)
                        AsciiShaderRenderer(runtime, DEFAULT_AGSL, bmp.width.toFloat(), bmp.height.toFloat())
                    }.getOrNull()
                } else null
            }
            shaderRenderer = built
            return built
        }

        private fun drawFrame(): Long {
            val cfg = ConfigStore.config
            if (width <= 0 || height <= 0) return 50L
            val nowMs = SystemClock.uptimeMillis()
            val dt = ((nowMs - lastFrameMs).coerceIn(1L, 100L)) / 1000f
            lastFrameMs = nowMs

            if (nowMs - lastBatReadMs > 20_000L || lastBatReadMs == 0L) {
                readBattery()
                lastBatReadMs = nowMs
            }

            val powerSaver = runCatching {
                getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            }.getOrDefault(false)

            val live = AudioBridgeService.liveRunning
            val rawLvl = if (live) AudioBridgeService.liveLevel else 0f
            val rawBass = if (live) AudioBridgeService.liveBass else 0f
            val rawMid = if (live) AudioBridgeService.liveMid else 0f
            val rawHigh = if (live) AudioBridgeService.liveHigh else 0f

            val atk = (dt * cfg.attack).coerceIn(0f, 1f)
            val rel = (dt * cfg.release).coerceIn(0f, 1f)
            sLevel += (rawLvl - sLevel) * (if (rawLvl > sLevel) atk else rel)
            sBass += (rawBass - sBass) * (if (rawBass > sBass) atk else rel)
            sMid += (rawMid - sMid) * (if (rawMid > sMid) atk else rel)
            sHigh += (rawHigh - sHigh) * (if (rawHigh > sHigh) atk else rel)

            val kick = (maxOf(0f, sBass - cfg.bassFloor) * cfg.bassGain).pow(cfg.bassPow).coerceIn(0f, 1.30f)
            val snare = (maxOf(0f, sMid - cfg.midFloor) * cfg.midGain).pow(cfg.midPow).coerceIn(0f, 1.35f)
            val hihat = (maxOf(0f, sHigh - cfg.highFloor) * cfg.highGain).pow(cfg.highPow).coerceIn(0f, 1.35f)
            val energy = (maxOf(0f, sLevel - 0.015f) * 1.15f + 0.28f * snare + 0.14f * hihat).coerceIn(0f, 1.35f)

            val timeScale = if (powerSaver) 0.15f else 1f
            simTime += dt * timeScale
            phaseExtra += (0.25f + energy * 2.2f) * (0.5f / tempo.period) * dt * timeScale

            if (tempo.step(dt, sBass) && live) {
                ringProg = 0f
                ringActive = true
            }
            val ringAlpha = if (ringActive) {
                ringProg += dt * 0.8f / tempo.period // the ring is out just before the next beat
                if (ringProg >= 1f) {
                    ringActive = false
                    ringProg = 0f
                    0f
                } else {
                    (1f - ringProg) * (1f - ringProg)
                }
            } else 0f

            val isLow = batPct <= 20 && !batCharging
            val isHot = batTempC >= 42

            if (nowMs - lastLookMs > 1000L || lastLookMs == 0L) {
                lastLookMs = nowMs
                locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
                NowPlaying.refresh(this@CoplandWallpaperService)
                lain = LainLink.state(this@CoplandWallpaperService, SystemClock.elapsedRealtime())
            }
            val home = lain
            val clock = System.currentTimeMillis() / 1000.0
            val dark = home?.mains == false
            val minutesTo = if (home != null && home.from > clock) (home.from - clock) / 60 else 9999.0
            val soon = !dark && minutesTo <= 60
            val busy = (home?.percent ?: -1) >= 0
            val ink = if (dark) Color.rgb(217, 164, 91) else if (soon) Color.rgb(220, 201, 166) else if (busy) Color.rgb(185, 211, 230) else cfg.fgColor
            val dim = if (dark) Color.rgb(122, 98, 64) else cfg.midColor
            val axis = if (locked) cfg.wordsLock else cfg.wordsHome

            val song = if (NowPlaying.playing) Lyrics.at(Lyrics.of(NowPlaying.title, NowPlaying.artist, NowPlaying.duration), NowPlaying.seconds()) else null
            val words = song?.first ?: when {
                NowPlaying.playing && NowPlaying.title.isNotEmpty() -> listOf(Lyrics.cleanArtist(NowPlaying.artist), Lyrics.cleanTitle(NowPlaying.title)).filter { it.isNotEmpty() }.joinToString(" - ")
                dark -> "НЕМАЄ СВІТЛА"
                isLow -> "НИЗЬКИЙ ЗАРЯД"
                !home?.onAir.isNullOrEmpty() -> "${home?.onAir} В ЕФІРІ"
                !home?.doing.isNullOrEmpty() -> home?.doing.orEmpty()
                else -> "COPLAND OS"
            }

            val holder = surfaceHolder
            var canvas: Canvas? = null
            try {
                canvas = runCatching { holder.lockHardwareCanvas() }.getOrElse { holder.lockCanvas() }
                if (canvas != null) {
                    val renderer = if (canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ensureShader()
                    } else null

                    var usedShader = false
                    if (renderer != null) {
                        val drawRes = runCatching {
                            renderer.draw(
                                canvas,
                                width.toFloat(),
                                height.toFloat(),
                                simTime,
                                phaseExtra,
                                cfg,
                                kick,
                                snare,
                                hihat,
                                energy,
                                live,
                                ringProg,
                                ringAlpha,
                                batPct / 100f,
                                isLow || isHot || !home?.problem.isNullOrEmpty(),
                                batCharging,
                                ink,
                                dim,
                                cfg.reticle,
                                axis,
                                Words.half(words),
                                if (dark) 0.6f else 1f,
                                if (dark) 0f else if (isLow) 0.4f else if (busy) 2.2f else 1f
                            )
                        }
                        if (drawRes.isSuccess) {
                            usedShader = true
                            ConfigStore.wallLastErr = ""
                        } else {
                            ConfigStore.wallLastErr = drawRes.exceptionOrNull()?.message?.take(120) ?: "shader draw failed"
                        }
                    }
                    ConfigStore.wallUsingShader = usedShader
                    if (!usedShader) {
                        drawAsciiFallback(canvas, cfg, live, kick, snare, hihat, energy)
                    }

                    wordsLine.draw(canvas, width.toFloat(), height * axis, words, song?.second ?: 1f, kick, ink, simTime)
                    if (cfg.showHud && locked) { // on home the dock and the tiles would cover it
                        drawHud(canvas, cfg, live, isLow || isHot, home, soon, dark, clock, ink, dim)
                    }
                }
            } catch (ex: Exception) {
                ConfigStore.wallLastErr = ex.message?.take(120) ?: ex.javaClass.simpleName
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }

            val fps = when {
                powerSaver -> 12L
                live && energy > 0.03f -> cfg.fpsActive
                else -> cfg.fpsIdle
            }.coerceIn(5L, 60L)
            return 1000L / fps
        }

        private fun drawAsciiFallback(
            c: Canvas,
            cfg: WallpaperConfig,
            live: Boolean,
            kick: Float,
            snare: Float,
            hihat: Float,
            energy: Float
        ) {
            c.drawColor(cfg.bgColor)
            val w = width.toFloat()
            val h = height.toFloat()
            val aspect = w / h
            val cols = 42
            val cw = w / cols
            val ch = cw * 1.5f
            val rows = (h / ch).toInt()
            fallbackAsciiPaint.textSize = ch * 0.9f
            val osuScale = 1f + cfg.osuScale * kick + cfg.osuSnareScale * snare
            val t = simTime + phaseExtra

            val ramps = " .:-=+*#%@"
            val fg = cfg.fgColor
            val rC = Color.red(fg)
            val gC = Color.green(fg)
            val bC = Color.blue(fg)
            fallbackAsciiPaint.color = Color.argb((175 * cfg.brightness).toInt().coerceIn(40, 255), rC, gC, bC)

            for (ry in 0 until rows) {
                rowSb.setLength(0)
                val cyNorm = ((ry + 0.5f) / rows - 0.5f)
                for (rx in 0 until cols) {
                    val cxNorm = ((rx + 0.5f) / cols - 0.5f) * aspect
                    val r = hypot(cxNorm, cyNorm) / osuScale
                    var v = 0f
                    if (abs(r - 0.21f) < 0.018f) v = maxOf(v, 0.55f + 0.35f * kick)
                    if (abs(r - 0.30f) < 0.018f) v = maxOf(v, 0.45f + 0.35f * snare)
                    val wy = (0.025f + (if (live) cfg.waveAmp * (kick + snare) * 0.5f else 0.01f)) *
                        sin((rx.toFloat() / cols) * 8f + t * 1.1f)
                    if (abs(cyNorm - wy) < 0.025f) v = maxOf(v, 0.5f + 0.4f * maxOf(energy, hihat))
                    val idx = (v.coerceIn(0f, 1f) * (ramps.length - 1)).toInt()
                    rowSb.append(ramps[idx])
                }
                c.drawText(rowSb.toString(), 0f, (ry + 1) * ch, fallbackAsciiPaint)
            }
        }

        private fun drawHud(c: Canvas, cfg: WallpaperConfig, live: Boolean, warn: Boolean, home: LainState?, soon: Boolean, dark: Boolean, clock: Double, ink: Int, dim: Int) {
            val w = width.toFloat()
            val hudSize = (min(w, height.toFloat()) / 36f).coerceIn(18f, 34f)
            hudPaint.textSize = hudSize
            val red = Color.rgb(224, 108, 117)
            val green = Color.rgb(152, 195, 121)
            val amber = Color.rgb(217, 164, 91)
            fun cells(share: Float, on: Char) = (0 until 10).joinToString("") { if (it < (share * 10).roundToInt()) on.toString() else "." }
            fun hour(t: Double) = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date((t * 1000).toLong()))
            val lines = ArrayList<Pair<String, Int>>()
            val bpm = if (live && tempo.known) "  ${tempo.bpm} BPM" else ""
            lines += "SIG [${if (live) "LIVE" else if (AudioBridgeService.currentState.running) "IDLE" else "BRIDGE OFF"}]$bpm" to dim
            lines += "BAT [${cells(batPct / 100f, '|')}] $batPct%  ${batTempC}C  ${if (batCharging) "AC CHG" else if (warn) "LOW!" else "ON BAT"}" to (if (warn) red else if (batCharging) green else ink)
            if (home != null) {
                if (home.mains != null) {
                    lines += (if (dark) "PWR [DOWN]" + (if (home.to > clock) "  BACK ${hour(home.to)}" else "") else "PWR [ONLINE]" + (if (soon) "  OFF ${hour(home.from)}" else "")) to (if (dark || soon) amber else dim)
                }
                val doing = if (home.problem.isNotEmpty()) "LAIN ! ${home.problem}" else if (home.onAir.isNotEmpty()) "LAIN // ${home.onAir} ON AIR"
                else "LAIN // ${home.doing}" + (if (home.percent >= 0) " [${cells(home.percent / 100f, '#')}]" else "")
                lines += doing.take(44).uppercase() to (if (home.problem.isNotEmpty()) red else ink)
            }
            var y = height - height * cfg.hudOffset - (lines.size - 2) * hudSize * 1.45f
            for ((text, color) in lines) {
                hudPaint.color = Color.argb(205, Color.red(color), Color.green(color), Color.blue(color))
                c.drawText(text, w * 0.5f, y, hudPaint)
                y += hudSize * 1.45f
            }
        }

        private fun readBattery() {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
            val lvl = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (lvl >= 0 && scale > 0) {
                batPct = ((lvl * 100f) / scale).roundToInt().coerceIn(0, 100)
            }
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            batCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            batTempC = (temp / 10f).roundToInt()
        }
    }
}
