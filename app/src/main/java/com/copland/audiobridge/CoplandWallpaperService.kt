package com.copland.audiobridge

import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native Android Live Wallpaper driven DIRECTLY by AudioBridgeService's real-time FFT/level snapshot.
 * Zero WebSocket overhead, works on both home screen and lock screen.
 */
class CoplandWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = CoplandEngine()

    private inner class CoplandEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private val bgColor = Color.rgb(13, 15, 16)
        private val fgRgb = intArrayOf(230, 232, 234)
        private val mutedRgb = intArrayOf(138, 146, 154)
        private val warnRgb = intArrayOf(224, 96, 96)
        private val chgRgb = intArrayOf(116, 200, 140)

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }
        private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }
        private val scanPaint = Paint().apply {
            color = Color.argb(14, 0, 0, 0)
            strokeWidth = 1f
        }
        private val sweepPaint = Paint().apply {
            color = Color.argb(26, 230, 232, 234)
        }

        private val arcRect = RectF()
        private val wavePath = Path()

        private var visible = false
        private var width = 0
        private var height = 0
        private var lastFrameMs = 0L
        private var simTime = 0f
        private var phaseExtra = 0f

        // Smoothed audio bands (balanced against AudioAnalyzer RMS dilution)
        private var sLevel = 0f
        private var sBass = 0f
        private var sMid = 0f
        private var sHigh = 0f
        private var prevKick = 0f

        // Up to 4 real-beat-triggered expanding shockwave rings (0..1 progress)
        private val echoRings = FloatArray(4) { -1f }
        private var lastRingTime = -10f

        // Per-bar osu! radial corona smoothed heights (32 symmetrical bars)
        private val barCount = 32
        private val barLevels = FloatArray(barCount)

        // Cached battery & power saver state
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
            if (visible) scheduleNext(0L)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            handler.removeCallbacks(drawRunnable)
            if (visible) {
                lastFrameMs = SystemClock.uptimeMillis()
                scheduleNext(0L)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            handler.removeCallbacks(drawRunnable)
            super.onSurfaceDestroyed(holder)
        }

        private fun scheduleNext(delayMs: Long) {
            handler.removeCallbacks(drawRunnable)
            if (visible) handler.postDelayed(drawRunnable, delayMs)
        }

        private fun drawFrame(): Long {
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

            val atk = (dt * 34f).coerceIn(0f, 1f)
            val rel = (dt * 9.5f).coerceIn(0f, 1f)
            sLevel += (rawLvl - sLevel) * (if (rawLvl > sLevel) atk else rel)
            sBass += (rawBass - sBass) * (if (rawBass > sBass) atk else rel)
            sMid += (rawMid - sMid) * (if (rawMid > sMid) atk else rel)
            sHigh += (rawHigh - sHigh) * (if (rawHigh > sHigh) atk else rel)

            // Same RMS-compensation gains tuned in 05-copland-clock.owl
            val kick = (maxOf(0f, sBass - 0.025f) * 1.30f).pow(1.15f).coerceIn(0f, 1.25f)
            val snare = (maxOf(0f, sMid - 0.004f) * 4.60f).pow(0.85f).coerceIn(0f, 1.30f)
            val hihat = (maxOf(0f, sHigh - 0.002f) * 7.50f).pow(0.80f).coerceIn(0f, 1.30f)
            val energy = (maxOf(0f, sLevel - 0.015f) * 1.15f + 0.28f * snare + 0.14f * hihat).coerceIn(0f, 1.35f)

            val timeScale = if (powerSaver) 0.2f else 1f
            simTime += dt * timeScale
            phaseExtra += (0.35f + energy * 2.4f) * dt * timeScale

            // Spawn a real shockwave ring on actual kick peaks
            if (live && kick > 0.42f && (kick - prevKick) > 0.06f && (simTime - lastRingTime) > 0.28f) {
                for (i in echoRings.indices) {
                    if (echoRings[i] < 0f) {
                        echoRings[i] = 0f
                        lastRingTime = simTime
                        break
                    }
                }
            }
            prevKick = kick

            for (i in echoRings.indices) {
                if (echoRings[i] >= 0f) {
                    echoRings[i] += dt * 1.35f
                    if (echoRings[i] > 1f) echoRings[i] = -1f
                }
            }

            // Update 32 symmetrical radial corona bars (bass top/bottom, mid sides, high accents)
            for (i in 0 until barCount) {
                val u = abs(((i.toFloat() / barCount) * 2f) - 1f) // 0..1 mirrored
                val jitter = 0.72f + 0.28f * sin(simTime * (3.0f + (i % 5) * 0.9f) + i * 1.3f)
                val target = when {
                    u < 0.35f -> kick * 0.95f + snare * 0.20f
                    u < 0.72f -> snare * 0.95f + kick * 0.22f
                    else -> hihat * 0.90f + snare * 0.28f
                } * jitter
                val clamped = if (live) target.coerceIn(0f, 1.25f) else (0.04f + 0.03f * sin(simTime * 1.2f + i * 0.4f))
                val k = if (clamped > barLevels[i]) atk else rel
                barLevels[i] += (clamped - barLevels[i]) * k
            }

            val holder = surfaceHolder
            var canvas: Canvas? = null
            try {
                canvas = runCatching { holder.lockHardwareCanvas() }.getOrElse { holder.lockCanvas() }
                if (canvas != null) {
                    render(canvas, live, kick, snare, hihat, energy)
                }
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }

            return when {
                powerSaver -> 80L
                live && energy > 0.03f -> 24L // ~41 fps while music is playing
                else -> 50L // ~20 fps idle
            }
        }

        private fun render(
            c: Canvas,
            live: Boolean,
            kick: Float,
            snare: Float,
            hihat: Float,
            energy: Float
        ) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w * 0.5f
            val cy = h * 0.5f
            val minDim = min(w, h)

            val isLow = batPct <= 20 && !batCharging
            val isHot = batTempC >= 42
            val activeRgb = when {
                isLow || isHot -> warnRgb
                batCharging -> chgRgb
                else -> fgRgb
            }

            // 1. Background
            c.drawColor(bgColor)

            // 2. Subtle orthographic Navi grid + '+' crosshairs
            val gridStep = minDim / 6.5f
            gridPaint.color = rgb(mutedRgb, 0.14f)
            var gx = (cx % gridStep)
            while (gx < w) {
                c.drawLine(gx, 0f, gx, h, gridPaint)
                gx += gridStep
            }
            var gy = (cy % gridStep)
            while (gy < h) {
                c.drawLine(0f, gy, w, gy, gridPaint)
                gy += gridStep
            }

            // Subtle sparse Wired binary telemetry rain (only ~14 columns, very cheap & authentic)
            val charSize = (minDim / 38f).coerceIn(18f, 36f)
            glyphPaint.textSize = charSize
            val cols = 14
            val colGap = w / cols
            val rows = (h / (charSize * 1.45f)).toInt()
            for (ci in 0 until cols) {
                val seed = hash(ci * 13.7f + 7f)
                if (seed < 0.35f) continue
                val x = (ci + 0.5f) * colGap
                val head = (((simTime + phaseExtra * 0.25f) * (0.045f + seed * 0.055f) + seed * 7f) % 1f) * (rows + 14) - 7
                for (step in 0..8) {
                    val ry = floor(head - step).toInt()
                    if (ry < 0 || ry > rows) continue
                    val trail = exp(-step * 0.32f)
                    val a = (0.08f + 0.14f * energy) * trail
                    glyphPaint.color = rgb(activeRgb, a)
                    val ch = when ((hash(ci * 3.1f + ry * 7.3f + floor(simTime * 1.5f)) * 4f).toInt()) {
                        0 -> "."
                        1 -> ":"
                        2 -> "0"
                        else -> "1"
                    }
                    c.drawText(ch, x, ry * charSize * 1.45f, glyphPaint)
                }
            }

            // 3. Protocol 7 concentric reticle with REAL osu!-style beat bounce
            val osuScale = 1f + 0.13f * kick + 0.04f * snare
            val baseR = minDim * 0.31f
            val rInner = baseR * 0.62f * osuScale
            val rMid = baseR * 0.84f * osuScale
            val rOuter = baseR * osuScale

            // Expanding real-kick shockwave rings
            for (p in echoRings) {
                if (p < 0f) continue
                val er = baseR + p * minDim * 0.26f
                val alpha = (1f - p) * (1f - p) * 0.55f
                linePaint.color = rgb(activeRgb, alpha)
                linePaint.strokeWidth = 2.5f + (1f - p) * 4f
                c.drawCircle(cx, cy, er, linePaint)
            }

            // Inner battery gauge arc (clockwise from 12 o'clock)
            arcRect.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner)
            linePaint.strokeWidth = 2.4f + 1.8f * kick
            linePaint.color = rgb(mutedRgb, 0.22f)
            c.drawCircle(cx, cy, rInner, linePaint)
            linePaint.color = rgb(activeRgb, (0.45f + 0.35f * kick).coerceIn(0f, 0.92f))
            c.drawArc(arcRect, -90f, (batPct / 100f) * 360f, false, linePaint)

            // Middle ring
            linePaint.strokeWidth = 1.8f + 1.4f * snare
            linePaint.color = rgb(mutedRgb, 0.32f + 0.28f * snare)
            c.drawCircle(cx, cy, rMid, linePaint)

            // Outer segmented rotating ring
            val rotDeg = (simTime * 10f + phaseExtra * 14f) % 360f
            arcRect.set(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter)
            linePaint.strokeWidth = 2.6f + 2.2f * kick
            linePaint.color = rgb(activeRgb, 0.36f + 0.36f * kick + 0.14f * hihat)
            for (s in 0 until 8) {
                c.drawArc(arcRect, rotDeg + s * 45f + 4f, 28f, false, linePaint)
            }

            // 32 radial osu!-style equalizer rays jumping from the outer rim on real audio
            linePaint.strokeWidth = (minDim / 180f).coerceIn(3f, 8f)
            for (i in 0 until barCount) {
                val lvl = barLevels[i]
                if (lvl < 0.02f) continue
                val angle = (i.toFloat() / barCount) * 2.0 * Math.PI - Math.PI / 2.0 + Math.toRadians(rotDeg * 0.25)
                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()
                val len = minDim * (0.014f + 0.115f * lvl)
                val x0 = cx + cosA * (rOuter + 6f)
                val y0 = cy + sinA * (rOuter + 6f)
                val x1 = cx + cosA * (rOuter + 6f + len)
                val y1 = cy + sinA * (rOuter + 6f + len)
                linePaint.color = rgb(activeRgb, (0.28f + 0.58f * lvl).coerceIn(0f, 0.90f))
                c.drawLine(x0, y0, x1, y1, linePaint)
            }

            // Center crosshairs
            val cross = rOuter * 0.96f
            gridPaint.color = rgb(mutedRgb, 0.24f + 0.18f * energy)
            c.drawLine(cx - cross, cy, cx - rInner * 0.28f, cy, gridPaint)
            c.drawLine(cx + rInner * 0.28f, cy, cx + cross, cy, gridPaint)
            c.drawLine(cx, cy - cross, cx, cy - rInner * 0.28f, gridPaint)
            c.drawLine(cx, cy + rInner * 0.28f, cx, cy + cross, gridPaint)

            // Center Copland '@' core glyph bouncing on beat
            glyphPaint.textSize = charSize * (1.25f + 0.25f * kick)
            glyphPaint.color = rgb(activeRgb, 0.55f + 0.40f * kick)
            c.drawText("@", cx, cy + charSize * 0.38f, glyphPaint)

            // 4. 3 smooth harmonic Wired waves across the center driven by REAL bands
            val pts = 72
            for (wi in 0 until 3) {
                val band = when (wi) {
                    0 -> kick
                    1 -> snare
                    else -> hihat
                }
                val ampBase = minDim * (0.018f + wi * 0.008f)
                val amp = ampBase + minDim * (if (live) (0.095f * band + 0.045f * energy) else 0.012f)
                val freq = 3.2f + wi * 2.1f
                val spd = 0.7f + wi * 0.45f
                wavePath.reset()
                for (i in 0..pts) {
                    val u = i.toFloat() / pts
                    val env = 0.15f + 0.85f * sin(u * Math.PI).toFloat()
                    val y = cy + env * amp * (
                        sin(u * freq * 3.14159f + phaseExtra * spd + wi * 1.7f)
                            + 0.42f * cos(u * freq * 6.9f - phaseExtra * spd * 1.3f)
                    )
                    val x = u * w
                    if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                }
                wavePaint.strokeWidth = when (wi) {
                    0 -> 2.8f + 1.8f * kick
                    1 -> 2.0f + 1.4f * snare
                    else -> 1.4f + 1.0f * hihat
                }
                val alpha = when (wi) {
                    0 -> (0.26f + 0.58f * kick).coerceIn(0f, 0.88f)
                    1 -> (0.20f + 0.54f * snare).coerceIn(0f, 0.82f)
                    else -> (0.14f + 0.48f * hihat).coerceIn(0f, 0.76f)
                }
                wavePaint.color = rgb(activeRgb, alpha)
                c.drawPath(wavePath, wavePaint)
            }

            // 5. Horizontal CRT sync sweep bar
            val sweepY = ((simTime * 0.065f) % 1f) * h
            c.drawRect(0f, sweepY - 12f, w, sweepY + 12f, sweepPaint)

            // 6. Lightweight CRT scanlines (every 6 px for clean look + zero overdraw cost)
            var sy = 0f
            while (sy < h) {
                c.drawLine(0f, sy, w, sy, scanPaint)
                sy += 6f
            }

            // 7. Compact Copland OS telemetry HUD above navigation bar
            val hudSize = (minDim / 36f).coerceIn(18f, 34f)
            hudPaint.textSize = hudSize
            val hudY = h - h * 0.11f
            val filledBat = ((batPct / 10f).roundToInt()).coerceIn(0, 10)
            val batBar = "|".repeat(filledBat) + ".".repeat(10 - filledBat)
            val pwrState = if (batCharging) "AC CHG" else if (isLow) "LOW!" else "ON BAT"
            hudPaint.color = rgb(activeRgb, 0.72f)
            c.drawText("BAT [$batBar] ${batPct}%  ${batTempC}C  $pwrState", cx, hudY, hudPaint)

            val lvlCells = ((energy.coerceIn(0f, 1f)) * 8f).roundToInt().coerceIn(0, 8)
            val lvlBar = "#".repeat(lvlCells) + ".".repeat(8 - lvlCells)
            val audTag = if (live) "LIVE" else "IDLE"
            hudPaint.color = rgb(mutedRgb, 0.78f)
            c.drawText("AUD [$audTag]  LVL [$lvlBar]", cx, hudY + hudSize * 1.45f, hudPaint)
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

        private fun rgb(c: IntArray, alpha: Float): Int {
            val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
            return Color.argb(a, c[0], c[1], c[2])
        }

        private fun hash(x: Float): Float {
            val s = sin(x * 12.9898f) * 43758.5453f
            return s - floor(s)
        }
    }
}
