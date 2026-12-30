package com.copland.audiobridge

import android.Manifest
import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS = 101
        private const val REQ_CAPTURE = 102
    }

    private lateinit var statusView: TextView
    private lateinit var wallStatusView: TextView
    private lateinit var metersView: TextView
    private lateinit var toggleBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ConfigStore.init(this)
        setContentView(buildUi())
        renderState(AudioBridgeService.currentState)
    }

    override fun onStart() {
        super.onStart()
        AudioBridgeService.onStateChanged = { state ->
            renderState(state)
        }
        renderState(AudioBridgeService.currentState)
    }

    override fun onStop() {
        AudioBridgeService.onStateChanged = null
        super.onStop()
    }

    private fun buildUi(): LinearLayout {
        val bg = Color.parseColor("#0D0F10")
        val panel = Color.parseColor("#14171A")
        val border = Color.parseColor("#4D545C")
        val fg = Color.parseColor("#E6E8EA")
        val muted = Color.parseColor("#8A929A")

        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }

        val header = TextView(this).apply {
            text = "COPLAND OS // AUDIO_BRIDGE"
            setTextColor(fg)
            textSize = 14f
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.08f
        }
        root.addView(header)

        val sub = TextView(this).apply {
            text = "ws://127.0.0.1:${AudioBridgeService.PORT} · AudioPlaybackCapture"
            setTextColor(muted)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(4), 0, dp(20))
        }
        root.addView(sub)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(panel)
                setStroke(dp(1), border)
            }
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        statusView = TextView(this).apply {
            text = "STATUS: IDLE"
            setTextColor(fg)
            textSize = 13f
            typeface = Typeface.MONOSPACE
        }
        card.addView(statusView)

        wallStatusView = TextView(this).apply {
            text = "WALL: INIT"
            setTextColor(muted)
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(wallStatusView)

        metersView = TextView(this).apply {
            text = meterText(0f, 0f, 0f, 0f)
            setTextColor(muted)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(14), 0, dp(4))
        }
        card.addView(metersView)

        root.addView(card)

        toggleBtn = Button(this).apply {
            text = "START BRIDGE"
            setTextColor(fg)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(panel)
                setStroke(dp(1), fg)
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            ).apply {
                topMargin = dp(20)
            }
            layoutParams = lp
            setOnClickListener {
                if (AudioBridgeService.currentState.running) {
                    stopBridge()
                } else {
                    ensurePermissionsAndCapture()
                }
            }
        }
        root.addView(toggleBtn)

        val wallBtn = Button(this).apply {
            text = "SET LIVE WALLPAPER"
            setTextColor(muted)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(panel)
                setStroke(dp(1), border)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                topMargin = dp(10)
            }
            setOnClickListener { openLiveWallpaperPicker() }
        }
        root.addView(wallBtn)

        val songBtn = Button(this).apply {
            text = "SONG ACCESS (LYRICS)"
            setTextColor(muted)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            background = GradientDrawable().apply {
                setColor(panel)
                setStroke(dp(1), border)
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(10) }
            setOnClickListener { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
        }
        root.addView(songBtn)

        if (LainLink.read(this) != null) { // only where the address of the home server was put in
            val keyField = EditText(this).apply {
                hint = "LAIN KEY"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setTextColor(fg)
                setHintTextColor(muted)
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setSingleLine()
            }
            root.addView(keyField)
            root.addView(Button(this).apply {
                text = "SAVE KEY"
                setTextColor(muted)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                background = GradientDrawable().apply {
                    setColor(panel)
                    setStroke(dp(1), border)
                }
                setOnClickListener {
                    if (keyField.text.isNotBlank()) {
                        LainLink.setKey(this@MainActivity, keyField.text.toString())
                        keyField.setText("")
                        keyField.hint = "LAIN KEY SAVED"
                    }
                }
            })
        }

        val note = TextView(this).apply {
            text = "> Keep the service running while using the widget.\n" +
                "> DRM-protected apps may block AudioPlaybackCapture.\n" +
                "> Use STOP here or in the notification to close."
            setTextColor(muted)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(20), 0, 0)
        }
        root.addView(note)

        return root
    }

    private fun renderState(state: BridgeState) {
        statusView.text = "STATUS: ${state.status}"
        val vis = if (ConfigStore.wallVisible) "VIS" else "HID"
        val mode = if (ConfigStore.wallUsingShader) "AGSL" else "TXT"
        val err = ConfigStore.wallLastErr.ifEmpty { ConfigStore.wallShaderErr }
        wallStatusView.text = if (err.isNotEmpty()) {
            "WALL: $vis ${ConfigStore.wallWidth}x${ConfigStore.wallHeight} $mode · ERR: $err"
        } else {
            "WALL: $vis ${ConfigStore.wallWidth}x${ConfigStore.wallHeight} · $mode"
        }
        wallStatusView.append("\nSONG: ${if (NowPlaying.allowed) "OK" else "NO ACCESS"} · LAIN: ${LainLink.status}")
        metersView.text = meterText(state.level, state.bass, state.mid, state.high)
        toggleBtn.text = if (state.running) "STOP BRIDGE" else "START BRIDGE"
    }

    private fun meterText(level: Float, bass: Float, mid: Float, high: Float): String {
        fun bar(v: Float): String {
            val filled = (v.coerceIn(0f, 1f) * 16).toInt()
            return "#".repeat(filled) + ".".repeat(16 - filled)
        }
        return "LVL  [${bar(level)}]\n" +
            "BASS [${bar(bass)}]\n" +
            "MID  [${bar(mid)}]\n" +
            "HIGH [${bar(high)}]"
    }

    private fun ensurePermissionsAndCapture() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMS)
        } else {
            requestMediaProjection()
        }
    }

    private fun requestMediaProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                requestMediaProjection()
            } else {
                statusView.text = "STATUS: RECORD_AUDIO DENIED"
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                val intent = Intent(this, AudioBridgeService::class.java).apply {
                    action = AudioBridgeService.ACTION_START
                    putExtra(AudioBridgeService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(AudioBridgeService.EXTRA_RESULT_DATA, data)
                }
                startForegroundService(intent)
            } else {
                statusView.text = "STATUS: CAPTURE CANCELLED"
            }
        }
    }

    private fun stopBridge() {
        val intent = Intent(this, AudioBridgeService::class.java).apply {
            action = AudioBridgeService.ACTION_STOP
        }
        startService(intent)
    }

    private fun openLiveWallpaperPicker() {
        val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this@MainActivity, CoplandWallpaperService::class.java)
            )
        }
        try {
            startActivity(direct)
        } catch (_: Exception) {
            runCatching {
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            }.onFailure {
                statusView.text = "STATUS: WALLPAPER PICKER UNAVAILABLE"
            }
        }
    }
}
