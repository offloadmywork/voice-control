package com.openclaw.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.openclaw.voice.avatar.AvatarController
import com.openclaw.voice.avatar.AvatarOverlayView
import com.openclaw.voice.avatar.AvatarState

class VoiceForegroundService : Service(), AudioStreamer.AudioStreamerListener {
    companion object {
        private const val TAG = "VoiceService"
        private const val CHANNEL_ID = "voice_service_channel"
        private const val NOTIFICATION_ID = 1101

        const val ACTION_START = "com.openclaw.voice.START"
        const val ACTION_STOP = "com.openclaw.voice.STOP"
        const val ACTION_CMD_PLAY_LOCAL = "com.openclaw.voice.CMD_PLAY_LOCAL"
        const val ACTION_CMD_PLAY_SERVER = "com.openclaw.voice.CMD_PLAY_SERVER"
        const val ACTION_CMD_FETCH_LOGS = "com.openclaw.voice.CMD_FETCH_LOGS"
        const val ACTION_STATUS = "com.openclaw.voice.STATUS_UPDATE"
        const val ACTION_LOGS = "com.openclaw.voice.LOGS_UPDATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_LOGS = "logs"

        fun start(context: Context, serverUrl: String) {
            VoicePrefs.setServerUrl(context, serverUrl)
            val intent = Intent(context, VoiceForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, VoiceForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private var audioStreamer: AudioStreamer? = null
    private var isConnected = false
    private var isPttActive = false

    private var windowManager: WindowManager? = null
    private var overlayView: AvatarOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var avatarController: AvatarController? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                VoicePrefs.setServiceEnabled(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CMD_PLAY_LOCAL -> {
                audioStreamer?.playLocalAudio()
                return START_STICKY
            }
            ACTION_CMD_PLAY_SERVER -> {
                audioStreamer?.requestPlayback(3)
                return START_STICKY
            }
            ACTION_CMD_FETCH_LOGS -> {
                audioStreamer?.requestServerLogs()
                return START_STICKY
            }
            ACTION_START, null -> {
                VoicePrefs.setServiceEnabled(this, true)
                startAsForegroundService("Connecting")
                connectStreamerIfNeeded()
                maybeShowOverlay()
                onAvatarEvent("onConnected", AvatarState.IDLE, "Connecting to voice server...")
                return START_STICKY
            }
            else -> return START_STICKY
        }
    }

    override fun onDestroy() {
        stopPushToTalk()
        avatarController?.stopAutoMotion()
        removeOverlay()
        audioStreamer?.destroy()
        audioStreamer = null
        publishStatus("disconnected", "Service stopped")
        super.onDestroy()
    }

    private fun startAsForegroundService(contentText: String) {
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val stopIntent = Intent(this, VoiceForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java)
        val openPendingIntent = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("OpenClaw Voice Avatar")
            .setContentText(contentText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Voice Service",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Persistent voice overlay service"
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun connectStreamerIfNeeded() {
        if (audioStreamer != null) return

        val serverUrl = VoicePrefs.getServerUrl(this)
        audioStreamer = AudioStreamer(serverUrl, this)
        audioStreamer?.connect()
    }

    private fun maybeShowOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission missing; service remains active without avatar")
            return
        }
        if (overlayView != null) return

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 48
            y = 220
        }

        val avatarView = AvatarOverlayView(this)
        overlayView = avatarView
        windowManager?.addView(avatarView, overlayParams)

        avatarController = AvatarController(
            context = this,
            onPttStart = { startPushToTalk() },
            onPttEnd = { stopPushToTalk() },
            onOpenApp = { openMainApp() }
        ).also {
            it.bind(
                container = avatarView,
                windowManager = windowManager!!,
                layoutParams = overlayParams!!
            )
            it.setState(AvatarState.IDLE, "init")
        }
    }

    private fun removeOverlay() {
        try {
            overlayView?.let { windowManager?.removeView(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove overlay", e)
        } finally {
            overlayView = null
            overlayParams = null
            windowManager = null
            avatarController = null
        }
    }

    private fun startPushToTalk() {
        if (!isConnected || isPttActive) {
            if (!isConnected) {
                onAvatarEvent("onError", AvatarState.ERROR, "Not connected to server")
            }
            return
        }
        isPttActive = true
        audioStreamer?.startPushToTalk()
        onAvatarEvent("onPTTStart", AvatarState.LISTENING, "Recording... release to send")
    }

    private fun stopPushToTalk() {
        if (!isPttActive) return
        isPttActive = false
        audioStreamer?.stopPushToTalk()
        onAvatarEvent("onPTTEnd", AvatarState.PROCESSING, "Processing...")
    }

    override fun onConnected() {
        isConnected = true
        onAvatarEvent("onConnected", AvatarState.IDLE, "Connected: hold avatar core to talk")
        Log.i(TAG, "Connected to voice server")
    }

    override fun onDisconnected() {
        isConnected = false
        isPttActive = false
        onAvatarEvent("onError", AvatarState.ERROR, "Disconnected from server")
        Log.i(TAG, "Disconnected from voice server")
    }

    override fun onStatusUpdate(status: String, message: String) {
        val mappedState = when (status) {
            "listening" -> AvatarState.LISTENING
            "processing" -> AvatarState.PROCESSING
            "error" -> AvatarState.ERROR
            else -> AvatarState.IDLE
        }
        val event = when (mappedState) {
            AvatarState.LISTENING -> "onPTTStart"
            AvatarState.PROCESSING -> "onProcessing"
            AvatarState.ERROR -> "onError"
            else -> "onConnected"
        }
        onAvatarEvent(event, mappedState, message)
        Log.i(TAG, "Status: $status | $message")
    }

    override fun onTranscription(text: String) {
        Log.i(TAG, "Transcription: $text")
    }

    override fun onResponse(text: String) {
        // Response text received; speaking visuals are tied to audio callbacks.
        Log.i(TAG, "Response: $text")
    }

    override fun onResponseAudioStart() {
        onAvatarEvent("onResponseStart", AvatarState.SPEAKING, "Speaking")
    }

    override fun onResponseAudioEnd() {
        onAvatarEvent("onResponseEnd", AvatarState.IDLE, "Idle")
    }

    override fun onError(error: String) {
        onAvatarEvent("onError", AvatarState.ERROR, error)
        Log.e(TAG, "Service error: $error")
    }

    override fun onAudioLevel(level: Int, chunks: Int) {
        // no-op in service mode
    }

    override fun onWakeScore(score: Float, threshold: Float, rms: Float, maxSeen: Float, word: String) {
        // no-op in push-to-talk service mode
    }

    override fun onServerLogs(logs: List<String>) {
        val intent = Intent(ACTION_LOGS).apply {
            setPackage(packageName)
            putStringArrayListExtra(EXTRA_LOGS, ArrayList(logs))
        }
        sendBroadcast(intent)
    }

    private fun onAvatarEvent(event: String, state: AvatarState, message: String) {
        avatarController?.setState(state, event)
        publishStatus(state.name.lowercase(), message)
        updateNotification(
            when (state) {
                AvatarState.LISTENING -> "Listening"
                AvatarState.PROCESSING -> "Processing"
                AvatarState.SPEAKING -> "Speaking"
                AvatarState.ERROR -> "Error"
                AvatarState.FLAIR -> "Idle"
                AvatarState.IDLE -> "Idle"
            }
        )
    }

    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
    }

    private fun publishStatus(status: String, message: String) {
        val intent = Intent(ACTION_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_MESSAGE, message)
        }
        sendBroadcast(intent)
    }
}
