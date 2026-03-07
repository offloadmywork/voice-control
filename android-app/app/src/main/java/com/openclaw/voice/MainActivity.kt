package com.openclaw.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.RenderMode
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_MIC = 1001
        private const val REQ_NOTIFICATIONS = 1002
        private const val DEFAULT_SERVER = "ws://10.0.0.4:8765"
        private const val UPDATE_URL = AppUpdater.UPDATE_URL
        private const val VERSION = "1.9.8"
        private const val DEFAULT_AVATAR_BASE = "http://10.0.0.4:8011/tools/avatar_pipeline_out/staging_assets"
    }

    private lateinit var statusText: TextView
    private lateinit var transcriptionText: TextView
    private lateinit var responseText: TextView
    private lateinit var serverInput: EditText
    private lateinit var connectButton: Button
    private lateinit var updateButton: Button
    private lateinit var logsButton: Button
    private lateinit var playbackButton: Button
    private lateinit var localPlayButton: Button
    private lateinit var statusIndicator: View
    private lateinit var audioLevelBar: ProgressBar
    private lateinit var debugText: TextView
    private lateinit var versionText: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var avatarLabBaseInput: EditText
    private lateinit var avatarLabReloadButton: Button
    private lateinit var avatarModeSpinner: Spinner
    private lateinit var avatarStateSpinner: Spinner
    private lateinit var avatarPartSpinner: Spinner
    private lateinit var avatarLayerSpinner: Spinner
    private lateinit var avatarLabPreview: LottieAnimationView
    private lateinit var avatarLabStatusText: TextView
    private var avatarModes = listOf<String>()
    private var avatarStateLabels = listOf<String>()
    private var avatarPartLabels = listOf<String>()
    private val avatarLayerEntries = mutableListOf<LayerLabEntry>()
    private var avatarLayerLabels = listOf<String>()
    private var lastLayerManifestBase = ""

    private data class LayerLabEntry(
        val id: Int,
        val name: String,
        val file: String,
    )

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var hasStatusReceiver = false
    private var hasLogsReceiver = false
    private var showingLogs = false
    private val localLogs = mutableListOf<String>()

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != VoiceForegroundService.ACTION_STATUS) return
            val status = intent.getStringExtra(VoiceForegroundService.EXTRA_STATUS) ?: return
            val message = intent.getStringExtra(VoiceForegroundService.EXTRA_MESSAGE) ?: ""
            updateStatus(status, message)
            addLog("Status: $status - $message")
        }
    }

    private val logsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != VoiceForegroundService.ACTION_LOGS) return
            val logs = intent.getStringArrayListExtra(VoiceForegroundService.EXTRA_LOGS) ?: arrayListOf()
            logs.forEach { log ->
                val line = "[SERVER] $log"
                if (!localLogs.contains(line)) localLogs.add(line)
            }
            while (localLogs.size > 120) localLogs.removeAt(0)
            updateLogView()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        statusText = findViewById(R.id.statusText)
        transcriptionText = findViewById(R.id.transcriptionText)
        responseText = findViewById(R.id.responseText)
        serverInput = findViewById(R.id.serverInput)
        connectButton = findViewById(R.id.connectButton)
        updateButton = findViewById(R.id.updateButton)
        logsButton = findViewById(R.id.logsButton)
        playbackButton = findViewById(R.id.playbackButton)
        localPlayButton = findViewById(R.id.localPlayButton)
        statusIndicator = findViewById(R.id.statusIndicator)
        audioLevelBar = findViewById(R.id.audioLevelBar)
        debugText = findViewById(R.id.debugText)
        versionText = findViewById(R.id.versionText)
        logView = findViewById(R.id.logView)
        logScroll = findViewById(R.id.logScroll)
        avatarLabBaseInput = findViewById(R.id.avatarLabBaseInput)
        avatarLabReloadButton = findViewById(R.id.avatarLabReloadButton)
        avatarModeSpinner = findViewById(R.id.avatarModeSpinner)
        avatarStateSpinner = findViewById(R.id.avatarStateSpinner)
        avatarPartSpinner = findViewById(R.id.avatarPartSpinner)
        avatarLayerSpinner = findViewById(R.id.avatarLayerSpinner)
        avatarLabPreview = findViewById(R.id.avatarLabPreview)
        avatarLabStatusText = findViewById(R.id.avatarLabStatusText)

        versionText.text = "v$VERSION"
        serverInput.setText(VoicePrefs.getServerUrl(this).ifBlank { DEFAULT_SERVER })
        avatarLabBaseInput.setText(deriveAvatarBaseFromServer(serverInput.text.toString().trim()))
        setupAvatarLab()

        connectButton.setOnClickListener {
            if (VoicePrefs.isServiceEnabled(this)) {
                VoiceForegroundService.stop(this)
                updateUiForState(false)
                addLog("Service stopped")
            } else {
                startServiceFlow()
            }
        }

        logsButton.text = "Logs"
        logsButton.setOnClickListener { toggleLogs() }

        localPlayButton.text = "Play Local"
        localPlayButton.setOnClickListener {
            if (!VoicePrefs.isServiceEnabled(this)) {
                addLog("Service not running")
                return@setOnClickListener
            }
            addLog("Play local buffer requested")
            sendServiceCommand(VoiceForegroundService.ACTION_CMD_PLAY_LOCAL)
        }

        playbackButton.text = "Play Server"
        playbackButton.setOnClickListener {
            if (!VoicePrefs.isServiceEnabled(this)) {
                addLog("Service not running")
                return@setOnClickListener
            }
            addLog("Play server buffer requested")
            sendServiceCommand(VoiceForegroundService.ACTION_CMD_PLAY_SERVER)
        }

        updateButton.setOnClickListener { checkForUpdate() }

        logScroll.visibility = View.GONE
        transcriptionText.text = "Overlay mode active. Use bubble to talk."
        responseText.text = ""
        audioLevelBar.progress = 0

        addLog("App started v$VERSION")
        refreshStatus()
    }

    override fun onStart() {
        super.onStart()
        registerReceivers()
    }

    override fun onStop() {
        unregisterReceivers()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun registerReceivers() {
        if (!hasStatusReceiver) {
            val statusFilter = IntentFilter(VoiceForegroundService.ACTION_STATUS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(statusReceiver, statusFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(statusReceiver, statusFilter)
            }
            hasStatusReceiver = true
        }

        if (!hasLogsReceiver) {
            val logsFilter = IntentFilter(VoiceForegroundService.ACTION_LOGS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(logsReceiver, logsFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(logsReceiver, logsFilter)
            }
            hasLogsReceiver = true
        }
    }

    private fun unregisterReceivers() {
        if (hasStatusReceiver) {
            unregisterReceiver(statusReceiver)
            hasStatusReceiver = false
        }
        if (hasLogsReceiver) {
            unregisterReceiver(logsReceiver)
            hasLogsReceiver = false
        }
    }

    private fun toggleLogs() {
        showingLogs = !showingLogs
        logScroll.visibility = if (showingLogs) View.VISIBLE else View.GONE
        logsButton.text = if (showingLogs) "Hide Logs" else "Logs"
        if (showingLogs && VoicePrefs.isServiceEnabled(this)) {
            sendServiceCommand(VoiceForegroundService.ACTION_CMD_FETCH_LOGS)
        }
    }

    private fun sendServiceCommand(action: String) {
        val intent = Intent(this, VoiceForegroundService::class.java).apply { this.action = action }
        startService(intent)
    }

    private fun addLog(msg: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        localLogs.add("[$timestamp] $msg")
        while (localLogs.size > 120) localLogs.removeAt(0)
        updateLogView()
    }

    private fun updateLogView() {
        runOnUiThread {
            logView.text = localLogs.takeLast(60).joinToString("\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun refreshStatus() {
        val running = VoicePrefs.isServiceEnabled(this)
        updateUiForState(running)

        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(this)
        val notify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        debugText.text = "Mic:${if (mic) "OK" else "NO"} Overlay:${if (overlay) "OK" else "NO"} Notify:${if (notify) "OK" else "NO"}"
    }

    private fun startServiceFlow() {
        val serverUrl = serverInput.text.toString().trim()
        if (serverUrl.isBlank()) {
            updateStatus("error", "Server URL is required")
            return
        }

        VoicePrefs.setServerUrl(this, serverUrl)

        if (!hasMicPermission()) {
            requestMicrophonePermission()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission()
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }

        VoiceForegroundService.start(this, serverUrl)
        addLog("Service started")
        updateUiForState(true)
    }

    private fun setupAvatarLab() {
        avatarModes = listOf("state", "part", "layer")
        avatarStateLabels = listOf(
            "idle",
            "listening",
            "processing",
            "speaking",
            "error",
            "flair",
        )
        avatarPartLabels = listOf(
            "character",
            "face",
            "mouth",
            "eye",
            "pupil",
            "eyelid",
            "eyebrow",
            "cheek",
            "hair",
            "torso",
            "arm",
            "highlight",
        )

        val modeAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            avatarModes
        )
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        avatarModeSpinner.adapter = modeAdapter

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            avatarStateLabels
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        avatarStateSpinner.adapter = adapter

        val partAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            avatarPartLabels
        )
        partAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        avatarPartSpinner.adapter = partAdapter

        avatarLabPreview.setRenderMode(RenderMode.AUTOMATIC)

        avatarLabReloadButton.setOnClickListener {
            loadAvatarLabPreview(force = true)
        }

        avatarModeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val mode = avatarModes.getOrElse(position) { "state" }
                avatarStateSpinner.visibility = if (mode == "state") View.VISIBLE else View.GONE
                avatarPartSpinner.visibility = if (mode == "part") View.VISIBLE else View.GONE
                avatarLayerSpinner.visibility = if (mode == "layer") View.VISIBLE else View.GONE
                if (mode == "layer") {
                    maybeLoadLayerManifest()
                }
                loadAvatarLabPreview(force = true)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        avatarStateSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                loadAvatarLabPreview(force = true)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        avatarPartSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                loadAvatarLabPreview(force = true)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        avatarLayerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                loadAvatarLabPreview(force = true)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        serverInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (avatarLabBaseInput.text.isNullOrBlank()) {
                    avatarLabBaseInput.setText(deriveAvatarBaseFromServer(s?.toString().orEmpty()))
                }
            }
        })

        loadAvatarLabPreview(force = false)
    }

    private fun deriveAvatarBaseFromServer(serverUrl: String): String {
        if (serverUrl.isBlank()) return DEFAULT_AVATAR_BASE
        return try {
            val normalized = serverUrl
                .replace("ws://", "http://")
                .replace("wss://", "https://")
            val uri = Uri.parse(normalized)
            val host = uri.host ?: return DEFAULT_AVATAR_BASE
            val scheme = uri.scheme ?: "http"
            "$scheme://$host:8011/tools/avatar_pipeline_out/staging_assets"
        } catch (_: Exception) {
            DEFAULT_AVATAR_BASE
        }
    }

    private fun stateToFile(state: String): String {
        return when (state.lowercase(Locale.US)) {
            "idle" -> "avatar_idle_loop.json"
            "listening" -> "avatar_listening_loop.json"
            "processing" -> "avatar_processing_loop.json"
            "speaking" -> "avatar_speaking_loop.json"
            "error" -> "avatar_error_once.json"
            "flair" -> "avatar_flair_once.json"
            else -> "avatar_idle_loop.json"
        }
    }

    private fun partToFile(part: String): String {
        return if (part.lowercase(Locale.US) == "character") {
            "avatar_character_only_source.json"
        } else if (part.lowercase(Locale.US) == "mouth") {
            "avatar_part_mouth_talk.json"
        } else {
            "avatar_part_${part.lowercase(Locale.US)}_source.json"
        }
    }

    private fun maybeLoadLayerManifest() {
        val base = avatarLabBaseInput.text.toString().trim().removeSuffix("/")
        if (base.isBlank()) return
        if (base == lastLayerManifestBase && avatarLayerEntries.isNotEmpty()) return

        val manifestUrl = "$base/avatar_layers_manifest.json"
        avatarLabStatusText.text = "Avatar Lab: loading layer manifest..."
        scope.launch(Dispatchers.IO) {
            try {
                val json = URL(manifestUrl).readText()
                val root = JSONObject(json)
                val arr = root.optJSONArray("layers")
                val entries = mutableListOf<LayerLabEntry>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optInt("id", -1)
                        val name = obj.optString("name", "")
                        val file = obj.optString("file", "")
                        if (id >= 0 && file.isNotBlank()) {
                            entries.add(LayerLabEntry(id = id, name = name, file = file))
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    avatarLayerEntries.clear()
                    avatarLayerEntries.addAll(entries)
                    avatarLayerLabels = avatarLayerEntries.map { "${it.id} | ${it.name}" }
                    val adapter = ArrayAdapter(
                        this@MainActivity,
                        android.R.layout.simple_spinner_item,
                        avatarLayerLabels.ifEmpty { listOf("No layers") }
                    )
                    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    avatarLayerSpinner.adapter = adapter
                    lastLayerManifestBase = base
                    avatarLabStatusText.text = "Avatar Lab: loaded ${avatarLayerEntries.size} layers"
                    loadAvatarLabPreview(force = true)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    avatarLabStatusText.text = "Avatar Lab layer manifest error: ${e.message ?: "unknown"}"
                }
            }
        }
    }

    private fun loadAvatarLabPreview(force: Boolean) {
        val selectedMode = avatarModeSpinner.selectedItem?.toString()?.trim().orEmpty().ifBlank { "state" }
        val state = avatarStateSpinner.selectedItem?.toString()?.trim().orEmpty().ifBlank { "idle" }
        val part = avatarPartSpinner.selectedItem?.toString()?.trim().orEmpty().ifBlank { "character" }
        val base = avatarLabBaseInput.text.toString().trim().removeSuffix("/")
        val file = when (selectedMode) {
            "part" -> partToFile(part)
            "layer" -> {
                val pos = avatarLayerSpinner.selectedItemPosition
                avatarLayerEntries.getOrNull(pos)?.file.orEmpty()
            }
            else -> stateToFile(state)
        }

        if (selectedMode == "layer" && file.isBlank()) {
            avatarLabStatusText.text = "Avatar Lab: no layer selected"
            return
        }

        val source = if (base.startsWith("http://") || base.startsWith("https://")) {
            "$base/$file"
        } else {
            file
        }

        avatarLabPreview.cancelAnimation()
        avatarLabPreview.setFailureListener { ex ->
            avatarLabStatusText.text = "Avatar Lab error: ${ex.message ?: "unknown"}"
        }

        if (source.startsWith("http://") || source.startsWith("https://")) {
            val cacheBust = "${source}${if ('?' in source) '&' else '?'}t=${System.currentTimeMillis()}"
            avatarLabPreview.setAnimationFromUrl(cacheBust)
        } else {
            avatarLabPreview.setAnimation(source)
        }

        val oneshot = selectedMode == "state" && (state == "error" || state == "flair")
        avatarLabPreview.repeatCount = if (oneshot) 0 else com.airbnb.lottie.LottieDrawable.INFINITE
        avatarLabPreview.playAnimation()
        val loadStatus = if (force) "reloaded" else "loaded"
        val layerRef = if (selectedMode == "layer") {
            val pos = avatarLayerSpinner.selectedItemPosition
            avatarLayerEntries.getOrNull(pos)?.let { " | layer ${it.id}: ${it.name}" } ?: ""
        } else ""
        avatarLabStatusText.text = "Avatar Lab $loadStatus [$selectedMode]: $source$layerRef"
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestMicrophonePermission() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
    }

    private fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)

        AlertDialog.Builder(this)
            .setTitle("Overlay permission required")
            .setMessage("Enable 'Display over other apps', then return and press Start Service again.")
            .setPositiveButton("OK", null)
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startServiceFlow()
            return
        }

        when (requestCode) {
            REQ_MIC -> updateStatus("error", "Microphone permission denied")
            REQ_NOTIFICATIONS -> updateStatus("error", "Notification permission denied")
        }
    }

    private fun updateUiForState(running: Boolean) {
        if (running) {
            connectButton.text = "Stop Service"
            updateStatus("connected", "Service running: hold the floating bubble to talk")
        } else {
            connectButton.text = "Start Service"
            updateStatus("disconnected", "Service stopped")
        }
    }

    private fun updateStatus(status: String, message: String) {
        statusText.text = message
        val color = when (status) {
            "listening" -> 0xFF4CAF50.toInt()
            "processing" -> 0xFFFFC107.toInt()
            "idle", "connected" -> 0xFF2196F3.toInt()
            "speaking" -> 0xFF8B5CF6.toInt()
            "flair" -> 0xFFF97316.toInt()
            "error" -> 0xFFF44336.toInt()
            else -> 0xFF9E9E9E.toInt()
        }
        statusIndicator.setBackgroundColor(color)
    }

    private fun checkForUpdate() {
        AppUpdater.download(
            context = this,
            scope = scope,
            onStart = {
                updateButton.isEnabled = false
                updateButton.text = "Downloading..."
            },
            onDone = {
                updateButton.isEnabled = true
                updateButton.text = "Update"
            },
            onError = { e ->
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Update Failed")
                    .setMessage("Error: ${e.message}")
                    .setPositiveButton("OK", null)
                    .show()
                updateButton.isEnabled = true
                updateButton.text = "Update"
            }
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
