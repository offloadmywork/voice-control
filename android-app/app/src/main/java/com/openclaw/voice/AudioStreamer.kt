package com.openclaw.voice

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.*
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer

class AudioStreamer(
    private val serverUrl: String,
    private val listener: AudioStreamerListener
) {
    companion object {
        private const val TAG = "AudioStreamer"
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_SIZE_MS = 100
    }

    interface AudioStreamerListener {
        fun onConnected()
        fun onDisconnected()
        fun onStatusUpdate(status: String, message: String)
        fun onTranscription(text: String)
        fun onResponse(text: String)
        fun onResponseAudioStart()
        fun onResponseAudioEnd()
        fun onError(error: String)
        fun onAudioLevel(level: Int, chunks: Int)
        fun onWakeScore(score: Float, threshold: Float, rms: Float, maxSeen: Float, word: String)
        fun onServerLogs(logs: List<String>)
    }

    private var webSocket: WebSocketClient? = null
    private var audioRecord: AudioRecord? = null
    private var isStreaming = false
    private var isConnected = false
    private var streamJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    var chunkCount: Int = 0
        private set
    
    // Local audio buffer for playback testing (last 3 seconds)
    private val localAudioBuffer = mutableListOf<Short>()
    private val maxLocalSamples = SAMPLE_RATE * 3  // 3 seconds

    fun connect() {
        try {
            val uri = URI(serverUrl)
            
            webSocket = object : WebSocketClient(uri) {
                override fun onOpen(handshakedata: ServerHandshake?) {
                    Log.i(TAG, "WebSocket connected")
                    isConnected = true
                    listener.onConnected()
                }

                override fun onMessage(message: String?) {
                    message?.let { handleMessage(it) }
                }

                override fun onMessage(bytes: ByteBuffer?) {
                    bytes?.let {
                        playAudio(it.array())
                    }
                }

                override fun onClose(code: Int, reason: String?, remote: Boolean) {
                    Log.i(TAG, "WebSocket closed: code=$code reason=$reason remote=$remote")
                    isConnected = false
                    stopStreaming()
                    listener.onDisconnected()
                }

                override fun onError(ex: Exception?) {
                    Log.e(TAG, "WebSocket error", ex)
                    listener.onError(ex?.message ?: "Connection error")
                }
            }
            
            webSocket?.connectionLostTimeout = 10
            webSocket?.connect()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to connect", e)
            listener.onError("Failed to connect: ${e.message}")
        }
    }

    fun isConnected(): Boolean = isConnected

    private fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            when (json.optString("type")) {
                "status" -> {
                    val status = json.optString("status")
                    val msg = json.optString("message")
                    listener.onStatusUpdate(status, msg)
                }
                "transcription" -> {
                    listener.onTranscription(json.optString("text"))
                }
                "response" -> {
                    listener.onResponse(json.optString("text"))
                }
                "audio_level" -> {
                    val level = json.optInt("level", 0)
                    val chunks = json.optInt("chunks", 0)
                    listener.onAudioLevel(level, chunks)
                }
                "wake_score" -> {
                    val score = json.optDouble("score", 0.0).toFloat()
                    val threshold = json.optDouble("threshold", 0.5).toFloat()
                    val rms = json.optDouble("rms", 0.0).toFloat()
                    val maxSeen = json.optDouble("max_seen", 0.0).toFloat()
                    val word = json.optString("word", "none")
                    listener.onWakeScore(score, threshold, rms, maxSeen, word)
                }
                "logs" -> {
                    val logsArray = json.optJSONArray("logs") ?: JSONArray()
                    val logs = mutableListOf<String>()
                    for (i in 0 until logsArray.length()) {
                        logs.add(logsArray.optString(i))
                    }
                    listener.onServerLogs(logs)
                }
                "pong" -> {
                    Log.d(TAG, "Pong received")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing message: $message", e)
        }
    }

    fun requestServerLogs() {
        try {
            webSocket?.send(JSONObject().apply {
                put("type", "get_logs")
            }.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting logs", e)
        }
    }

    fun requestPlayback(seconds: Int) {
        try {
            webSocket?.send(JSONObject().apply {
                put("type", "playback")
                put("seconds", seconds)
            }.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting playback", e)
        }
    }

    fun playLocalAudio() {
        scope.launch {
            try {
                val samples: ShortArray
                synchronized(localAudioBuffer) {
                    samples = localAudioBuffer.toShortArray()
                }
                
                if (samples.isEmpty()) {
                    Log.w(TAG, "No local audio to play")
                    return@launch
                }
                
                Log.i(TAG, "Playing ${samples.size} local samples (${samples.size.toFloat() / SAMPLE_RATE}s)")
                
                val bufferSize = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                
                val audioTrack = AudioTrack.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(bufferSize, samples.size * 2))
                    .build()
                
                audioTrack.play()
                listener.onResponseAudioStart()
                audioTrack.write(samples, 0, samples.size)
                
                // Wait for playback
                delay((samples.size * 1000L / SAMPLE_RATE) + 100)
                
                audioTrack.stop()
                audioTrack.release()
                listener.onResponseAudioEnd()
            } catch (e: Exception) {
                Log.e(TAG, "Error playing local audio", e)
                listener.onResponseAudioEnd()
            }
        }
    }

    private fun startStreaming() {
        if (isStreaming) return
        
        val bufferSize = maxOf(
            AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT),
            SAMPLE_RATE * 2 * CHUNK_SIZE_MS / 1000
        )
        
        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )
        } catch (e: SecurityException) {
            listener.onError("Microphone permission not granted")
            return
        }
        
        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            listener.onError("Failed to initialize AudioRecord")
            return
        }
        
        isStreaming = true
        chunkCount = 0
        audioRecord?.startRecording()
        
        streamJob = scope.launch {
            val chunkSamples = SAMPLE_RATE * CHUNK_SIZE_MS / 1000
            val buffer = ShortArray(chunkSamples)
            
            while (isActive && isStreaming) {
                val read = audioRecord?.read(buffer, 0, chunkSamples) ?: -1
                
                if (read > 0) {
                    chunkCount++
                    
                    // Store locally for playback testing
                    synchronized(localAudioBuffer) {
                        for (i in 0 until read) {
                            localAudioBuffer.add(buffer[i])
                        }
                        // Keep only last 3 seconds
                        while (localAudioBuffer.size > maxLocalSamples) {
                            localAudioBuffer.removeAt(0)
                        }
                    }
                    
                    val byteBuffer = ByteBuffer.allocate(read * 2)
                    byteBuffer.order(java.nio.ByteOrder.LITTLE_ENDIAN)  // Ensure correct byte order
                    byteBuffer.asShortBuffer().put(buffer, 0, read)
                    
                    try {
                        webSocket?.send(byteBuffer.array())
                    } catch (e: Exception) {
                        Log.e(TAG, "Error sending audio", e)
                    }
                }
            }
        }
        
        Log.i(TAG, "Audio streaming started")
    }

    fun startPushToTalk() {
        if (!isConnected) return
        try {
            webSocket?.send(JSONObject().apply {
                put("type", "ptt_start")
            }.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error sending ptt_start", e)
        }
        startStreaming()
    }

    private fun stopStreaming() {
        isStreaming = false
        streamJob?.cancel()
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping audio", e)
        }
        audioRecord = null
        Log.i(TAG, "Audio streaming stopped")
    }

    fun stopPushToTalk() {
        stopStreaming()
        try {
            webSocket?.send(JSONObject().apply {
                put("type", "ptt_end")
            }.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error sending ptt_end", e)
        }
    }

    private fun playAudio(audioData: ByteArray) {
        scope.launch {
            try {
                val bufferSize = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                
                val audioTrack = AudioTrack.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(bufferSize, audioData.size))
                    .build()
                
                audioTrack.play()
                listener.onResponseAudioStart()
                audioTrack.write(audioData, 0, audioData.size)
                
                delay((audioData.size * 1000L / (SAMPLE_RATE * 2)))
                
                audioTrack.stop()
                audioTrack.release()
                listener.onResponseAudioEnd()
            } catch (e: Exception) {
                Log.e(TAG, "Error playing audio", e)
                listener.onResponseAudioEnd()
            }
        }
    }

    fun disconnect() {
        stopStreaming()
        isConnected = false
        webSocket?.close()
        webSocket = null
    }

    fun destroy() {
        disconnect()
        scope.cancel()
    }
}
