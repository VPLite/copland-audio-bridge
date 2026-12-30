package com.copland.audiobridge

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean

data class BridgeState(
    val running: Boolean = false,
    val clients: Int = 0,
    val level: Float = 0f,
    val bass: Float = 0f,
    val mid: Float = 0f,
    val high: Float = 0f,
    val status: String = "IDLE"
)

class AudioBridgeService : Service() {

    companion object {
        const val PORT = 8765
        const val ACTION_START = "com.copland.audiobridge.START"
        const val ACTION_STOP = "com.copland.audiobridge.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "copland_audio_bridge"
        private const val NOTIF_ID = 1007
        private const val SAMPLE_RATE = 44100
        private const val FFT_SIZE = 1024
        private const val PAUSE_DELAY_MS = 1500L // a gap between two songs is no reason to stop

        private val CAPTURED_USAGES = setOf(
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN
        )

        @Volatile
        var currentState: BridgeState = BridgeState()
            private set

        @Volatile
        var onStateChanged: ((BridgeState) -> Unit)? = null

        // Lock-free fast snapshot read by CoplandWallpaperService every frame (~43 fps source rate).
        @Volatile var liveRunning: Boolean = false
        @Volatile var liveLevel: Float = 0f
        @Volatile var liveBass: Float = 0f
        @Volatile var liveMid: Float = 0f
        @Volatile var liveHigh: Float = 0f
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val capturing = AtomicBoolean(false)

    private var wsServer: BridgeWebSocketServer? = null
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var clientCount = 0

    // Recording keeps the CPU awake (the system holds the "AudioIn" wake lock for it), so it runs only while
    // the screen is on, something plays and the wallpaper or the widget shows it.
    private val gate = Object()
    @Volatile private var captureWanted = false
    private var playing = false
    private val pauseCapture = Runnable { setCaptureWanted(false) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refreshCapture()
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            playing = isPlaying(configs)
            refreshCapture()
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                stopAll("CAPTURE STOPPED BY SYSTEM")
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ConfigStore.init(this)
        createNotificationChannel()

        val audio = getSystemService(AudioManager::class.java)
        playing = isPlaying(audio.activePlaybackConfigurations)
        audio.registerAudioPlaybackCallback(playbackCallback, mainHandler)
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        ConfigStore.onWallVisibleChanged = { mainHandler.post { refreshCapture() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAll("STOPPED")
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                // Must enter foreground with mediaProjection type BEFORE getMediaProjection() on Android 14+.
                startForeground(
                    NOTIF_ID,
                    buildNotification("Starting ws://127.0.0.1:$PORT…"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = intent.extractDataIntent()
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopAll("MISSING CAPTURE PERMISSION")
                    stopSelf()
                    return START_NOT_STICKY
                }

                stopAll("RESTARTING…")
                startBridge(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ConfigStore.onWallVisibleChanged = null
        runCatching { unregisterReceiver(screenReceiver) }
        getSystemService(AudioManager::class.java).unregisterAudioPlaybackCallback(playbackCallback)
        stopAll("IDLE")
        mainHandler.removeCallbacks(pauseCapture)
        super.onDestroy()
    }

    private fun isPlaying(configs: List<AudioPlaybackConfiguration>): Boolean =
        configs.any { it.audioAttributes.usage in CAPTURED_USAGES }

    /** Main thread. Starts at once, pauses after a moment; with the screen off it pauses at once. */
    private fun refreshCapture() {
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        val shown = ConfigStore.wallVisible || clientCount > 0
        mainHandler.removeCallbacks(pauseCapture)
        when {
            screenOn && playing && shown -> setCaptureWanted(true)
            !screenOn -> setCaptureWanted(false)
            else -> mainHandler.postDelayed(pauseCapture, PAUSE_DELAY_MS)
        }
    }

    private fun setCaptureWanted(wanted: Boolean) {
        synchronized(gate) {
            captureWanted = wanted
            gate.notifyAll()
        }
    }

    private fun startBridge(resultCode: Int, data: Intent) {
        try {
            val server = BridgeWebSocketServer(
                port = PORT,
                onClientCount = { count ->
                    clientCount = count
                    mainHandler.post { refreshCapture() }
                    updateNotification("ws://127.0.0.1:$PORT · $count client(s)")
                    emitState(
                        currentState.copy(
                            running = true,
                            clients = count,
                            status = "ONLINE · $count CLIENT(S)"
                        )
                    )
                },
                onErrorMsg = { msg ->
                    emitState(currentState.copy(status = "WS ERR: $msg"))
                }
            )
            server.start()
            wsServer = server

            val mpm = getSystemService(MediaProjectionManager::class.java)
            val projection = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection returned null")
            projection.registerCallback(projectionCallback, mainHandler)
            mediaProjection = projection

            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferBytes = maxOf(minBuf, FFT_SIZE * 4)

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("AudioRecord failed to initialize")
            }

            audioRecord = record
            capturing.set(true)

            emitState(
                BridgeState(
                    running = true,
                    clients = 0,
                    status = "ONLINE · WAITING FOR WIDGET"
                )
            )
            updateNotification("ws://127.0.0.1:$PORT · waiting for widget")

            captureThread = Thread({ runCaptureLoop(record, server) }, "CoplandAudioCapture").apply {
                start()
            }
            refreshCapture()
        } catch (e: Exception) {
            stopAll("ERROR: ${e.message ?: e.javaClass.simpleName}")
            stopSelf()
        }
    }

    private fun runCaptureLoop(record: AudioRecord, server: BridgeWebSocketServer) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val pcm = ShortArray(FFT_SIZE)
        val analyzer = AudioAnalyzer(sampleRate = SAMPLE_RATE, fftSize = FFT_SIZE, wavePoints = 64)
        var lastUiMs = 0L

        while (capturing.get()) {
            if (!captureWanted) {
                pauseUntilWanted(record, server, analyzer)
                continue
            }
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { record.startRecording() }
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { // refused: try again, but not in a hot loop
                    synchronized(gate) { if (capturing.get()) gate.wait(1000L) }
                    continue
                }
            }

            val read = record.read(pcm, 0, pcm.size)
            if (read <= 0) {
                if (read < 0) Thread.sleep(50L)
                continue
            }

            analyzer.process(pcm, read)
            liveRunning = true
            liveLevel = analyzer.lastLevel
            liveBass = analyzer.lastBass
            liveMid = analyzer.lastMid
            liveHigh = analyzer.lastHigh
            if (server.hasClients()) server.sendFrame(analyzer.toJson())

            val nowMs = System.currentTimeMillis()
            if (onStateChanged != null && nowMs - lastUiMs >= 90L) {
                lastUiMs = nowMs
                emitState(
                    BridgeState(
                        running = true,
                        clients = clientCount,
                        level = analyzer.lastLevel,
                        bass = analyzer.lastBass,
                        mid = analyzer.lastMid,
                        high = analyzer.lastHigh,
                        status = if (clientCount > 0) "LIVE · $clientCount CLIENT(S)" else "ONLINE · WAITING FOR WIDGET"
                    )
                )
            }
        }
    }

    /** Capture thread. Stops the recording (the permission stays) and sleeps until refreshCapture() wants it again. */
    private fun pauseUntilWanted(record: AudioRecord, server: BridgeWebSocketServer, analyzer: AudioAnalyzer) {
        runCatching { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() }
        analyzer.reset()
        clearLive()
        if (server.hasClients()) server.sendFrame(analyzer.toJson()) // the widget falls to zero instead of freezing
        emitState(BridgeState(running = true, clients = clientCount, status = "ONLINE · PAUSED (NO MUSIC OR SCREEN OFF)"))
        synchronized(gate) {
            while (!captureWanted && capturing.get()) gate.wait()
        }
    }

    private fun clearLive() {
        liveRunning = false
        liveLevel = 0f
        liveBass = 0f
        liveMid = 0f
        liveHigh = 0f
    }

    private fun stopAll(status: String) {
        synchronized(gate) {
            capturing.set(false)
            gate.notifyAll()
        }

        captureThread?.let { t ->
            if (t !== Thread.currentThread()) {
                runCatching { t.join(400) }
            }
        }
        captureThread = null

        audioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
            runCatching { rec.release() }
        }
        audioRecord = null

        mediaProjection?.let { proj ->
            runCatching { proj.unregisterCallback(projectionCallback) }
            runCatching { proj.stop() }
        }
        mediaProjection = null

        wsServer?.let { srv ->
            runCatching { srv.stop(300) }
        }
        wsServer = null
        clientCount = 0

        clearLive()

        emitState(BridgeState(running = false, clients = 0, status = status))
    }

    private fun emitState(state: BridgeState) {
        currentState = state
        mainHandler.post {
            onStateChanged?.invoke(state)
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Copland Audio Bridge",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Streams local audio FFT/waveform to 05-copland-clock.owl"
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AudioBridgeService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Copland Audio Bridge")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "STOP",
                    stopPending
                ).build()
            )
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    @Suppress("DEPRECATION")
    private fun Intent.extractDataIntent(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }
}
