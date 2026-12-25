package com.xenonlink360.app

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.text.InputType

class MainActivity : Activity() {

    private lateinit var settings: AppSettings
    private lateinit var root: LinearLayout

    private var receiver: AudioReceiver? = null
    private var receiverGeneration = 0
    private var receiverActive = false
    private var receiverState = "stopped"
    private var receiverMessage = "Start the receiver when the Xbox stream is ready."
    private var lastReceiverStats: ReceiverStats? = null

    private var statusTitleView: TextView? = null
    private var statusMessageView: TextView? = null
    private var startStopButton: TextView? = null
    private var statsView: TextView? = null

    private var dark = true

    private val serviceUpdates = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AudioPlaybackService.ACTION_UPDATE) return
            receiverState = intent.getStringExtra("state") ?: receiverState
            receiverMessage = intent.getStringExtra("message") ?: receiverMessage
            receiverActive = intent.getBooleanExtra("active", false)
            statusTitleView?.text = when (receiverState) {
                "connecting" -> "Connecting..."
                "connected" -> "Connected"
                "buffering" -> "Buffering"
                "playing" -> "Playing"
                "disconnected" -> "Disconnected"
                "error" -> "Connection error"
                "stopped" -> "Stopped"
                else -> receiverState.replaceFirstChar { it.uppercase() }
            }
            statusTitleView?.setTextColor(statusColor(receiverState))
            statusMessageView?.text = receiverMessage
            startStopButton?.text = if (receiverActive) "Stop receiver" else "Start receiver"
            val stats = ReceiverStats(receiverState,
                intent.getLongExtra("receivedBytes", 0L),
                intent.getIntExtra("bufferedMs", 0),
                intent.getLongExtra("droppedBytes", 0L),
                intent.getIntExtra("capacityMs", settings.networkBufferMs))
            lastReceiverStats = stats
            updateReceiverStats(stats)
        }
    }

    private val bg get() = if (dark) Color.rgb(15, 17, 22) else Color.rgb(245, 246, 249)
    private val panel get() = if (dark) Color.rgb(25, 29, 37) else Color.WHITE
    private val text get() = if (dark) Color.rgb(240, 242, 247) else Color.rgb(28, 32, 40)
    private val muted get() = if (dark) Color.rgb(155, 164, 180) else Color.rgb(105, 113, 126)
    private val accent = Color.rgb(65, 220, 35)
    private val accentForeground = Color.rgb(12, 20, 10)
    private val statusError = Color.rgb(255, 105, 97)

    private fun statusColor(state: String): Int = when (state) {
        "playing", "connected" -> accent
        "error" -> statusError
        else -> text
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore.load(this)
        receiverState = AudioPlaybackService.currentState
        receiverMessage = AudioPlaybackService.currentMessage
        receiverActive = AudioPlaybackService.active
        registerReceiver(serviceUpdates, IntentFilter(AudioPlaybackService.ACTION_UPDATE))
        applyTheme()
        showHome()
    }

    override fun onDestroy() {
        try { unregisterReceiver(serviceUpdates) } catch (_: Exception) { }
        // The foreground service owns playback; Activity destruction must not stop it.
        super.onDestroy()
    }

    private fun applyTheme() {
        val systemDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        dark = when (settings.darkMode) {
            "dark" -> true
            "light" -> false
            else -> systemDark
        }

        window.statusBarColor = bg
        window.navigationBarColor = bg

        window.decorView.systemUiVisibility =
            if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    private fun saveSettings() {
        SettingsStore.save(this, settings)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun makeRoot(): LinearLayout {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        return root
    }

    private fun textView(
        value: String,
        size: Float = 14f,
        color: Int = text,
        bold: Boolean = false
    ) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun card(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = GradientDrawable().apply {
                setColor(panel)
                cornerRadius = dp(16).toFloat()
            }
        }

    private fun addSpace(parent: LinearLayout, height: Int = 14) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun addHeader(title: String, subtitle: String? = null) {
        root.addView(textView(title, 25f, text, true))
        if (subtitle != null) {
            addSpace(root, 4)
            root.addView(textView(subtitle, 13f, muted))
        }
        addSpace(root, 20)
    }

    private fun addButton(
        parent: LinearLayout,
        label: String,
        onClick: () -> Unit
    ) {
        val button = TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(accentForeground)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { onClick() }
        }
        parent.addView(button, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun showHome() {
        applyTheme()
        makeRoot()

        addHeader("XenonLink360", "Xbox 360 audio receiver")

        val status = card()
        status.addView(textView("CONNECTION", 11f, muted, true))
        addSpace(status, 8)

        statusTitleView = textView(
            when (receiverState) {
                "connecting" -> "Connecting..."
                "connected" -> "Connected"
                "buffering" -> "Buffering"
                "playing" -> "Playing"
                "disconnected" -> "Disconnected"
                "error" -> "Connection error"
                "stopped" -> if (receiverActive) "Connecting..." else "Ready to connect"
                else -> receiverState.replaceFirstChar { it.uppercase() }
            },
            20f, text, true
        )
        statusTitleView?.setTextColor(statusColor(receiverState))
        status.addView(statusTitleView)

        addSpace(status, 5)
        status.addView(textView(
            "${settings.xboxHost}:${settings.xboxPort}",
            13f, muted
        ))

        addSpace(status, 10)
        statusMessageView = textView(
            receiverMessage,
            12f, muted
        )
        status.addView(statusMessageView)

        addSpace(status, 14)
        startStopButton = makeActionButton(
            if (receiverActive) "Stop receiver" else "Start receiver"
        ) {
            if (receiverActive) stopReceiver() else startReceiver()
        }
        status.addView(startStopButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(status)

        addSpace(root, 14)

        val audio = card()
        audio.addView(textView("INCOMING AUDIO", 11f, muted, true))
        addSpace(audio, 10)
        audio.addView(textView("48,000 Hz · Stereo · PCM 16-bit", 16f, text, true))
        addSpace(audio, 5)
        audio.addView(textView("1,536 kbps · 192 KB/s", 13f, muted))
        addSpace(audio, 10)
        audio.addView(textView(
            "This is the Xbox source format. These values are fixed by the Xbox sender.",
            12f, muted
        ))
        root.addView(audio)

        addSpace(root, 14)

        val live = card()
        live.addView(textView("LIVE RECEIVER STATS", 11f, muted, true))
        addSpace(live, 8)
        statsView = textView(
            "Received: 0 KB\nBuffer: 0 / ${settings.networkBufferMs} ms\nDropped: 0 bytes",
            13f, text
        )
        live.addView(statsView)
        lastReceiverStats?.let { updateReceiverStats(it) }
        root.addView(live)

        addSpace(root, 14)

        val config = card()
        config.addView(textView("CURRENT CONFIGURATION", 11f, muted, true))
        addSpace(config, 10)
        config.addView(textView("Preset: ${settings.preset.displayName()}", 15f, text, true))
        config.addView(textView(
            "Network buffer: ${settings.networkBufferMs} ms",
            13f, muted
        ))
        config.addView(textView(
            "Prebuffer: ${settings.prebufferMs} ms",
            13f, muted
        ))
        config.addView(textView(
            "Playback latency target: ${settings.playbackLatencyMs} ms",
            13f, muted
        ))
        if (receiverActive) {
            addSpace(config, 6)
            config.addView(textView(
                "Settings changed here apply to the next connection.",
                12f, muted
            ))
        }
        root.addView(config)

        addSpace(root, 16)
        addButton(root, "Settings") { showSettings() }

        val homeScroll = ScrollView(this)
        homeScroll.addView(root)
        setContentView(homeScroll)
    }

    private fun makeActionButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(accentForeground)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { onClick() }
        }

    private fun startReceiver() {
        if (receiverActive) return
        receiverActive = true
        receiverState = "connecting"
        receiverMessage = "Starting background audio receiver..."
        statusTitleView?.text = "Connecting..."
        statusTitleView?.setTextColor(statusColor(receiverState))
        statusMessageView?.text = receiverMessage
        startStopButton?.text = "Stop receiver"

        val intent = Intent(this, AudioPlaybackService::class.java).apply {
            action = AudioPlaybackService.ACTION_START
            putExtra(AudioPlaybackService.EXTRA_HOST, settings.xboxHost)
            putExtra(AudioPlaybackService.EXTRA_PORT, settings.xboxPort)
            putExtra(AudioPlaybackService.EXTRA_BUFFER, settings.networkBufferMs)
            putExtra(AudioPlaybackService.EXTRA_PREBUFFER, settings.prebufferMs)
            putExtra(AudioPlaybackService.EXTRA_LATENCY, settings.playbackLatencyMs)
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        } catch (e: Exception) {
            receiverActive = false
            receiverState = "error"
            receiverMessage = e.message ?: "Could not start playback service"
            statusTitleView?.text = "Connection error"
            statusMessageView?.text = receiverMessage
            startStopButton?.text = "Start receiver"
        }
    }

    private fun stopReceiver() {
        startService(Intent(this, AudioPlaybackService::class.java).apply {
            action = AudioPlaybackService.ACTION_STOP
        })
        receiverActive = false
        receiverState = "stopped"
        receiverMessage = "Receiver stopped."
        statusTitleView?.text = "Stopped"
        statusMessageView?.text = receiverMessage
        startStopButton?.text = "Start receiver"
    }

    private fun updateReceiverStats(stats: ReceiverStats) {
        statsView?.text = buildString {
            append("Received: ")
            append(String.format(java.util.Locale.US, "%.1f KB", stats.receivedBytes / 1024.0))
            append("\nBuffer: ")
            append(stats.bufferedMs)
            append(" / ")
            append(stats.bufferCapacityMs)
            append(" ms")
            append("\nDropped: ")
            append(stats.droppedBytes)
            append(" bytes")
        }
    }

    private fun showSettings() {
        applyTheme()
        makeRoot()

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        content.addView(textView("Settings", 25f, text, true))
        addSpace(content, 4)
        content.addView(textView("Customize your receiver", 13f, muted))
        addSpace(content, 20)

        addSection(content, "Appearance", "Interface theme")
        addChoice(content, "Dark mode", listOf("System", "Dark", "Light"),
            when (settings.darkMode) {
                "dark" -> "Dark"
                "light" -> "Light"
                else -> "System"
            }) { selected ->
            settings = settings.copy(
                darkMode = when (selected) {
                    "Dark" -> "dark"
                    "Light" -> "light"
                    else -> "system"
                }
            )
            saveSettings()
            recreate()
        }

        addSection(content, "Connection", "Xbox network settings")
        addTextSetting(content, "Xbox IP address", settings.xboxHost) {
            settings = settings.copy(xboxHost = it)
            saveSettings()
        }
        addNumberSetting(content, "TCP port", settings.xboxPort, 1, 65535) {
            settings = settings.copy(xboxPort = it)
            saveSettings()
        }

        // Automatic reconnection is not implemented yet; keep its saved
        // preference intact but do not expose a non-functional switch.

        addSection(content, "Audio source", "Format received from the Xbox")
        addInfo(content, "Sample rate", "48,000 Hz")
        addInfo(content, "Channels", "2 — Stereo")
        addInfo(content, "Sample format", "PCM signed 16-bit")
        addInfo(content, "Bitrate", "1,536 kbps (calculated)")
        addSpace(content, 6)
        content.addView(textView(
            "These are read-only because the Xbox currently sends a fixed format. We can add output conversion options later without misrepresenting the incoming stream.",
            12f, muted
        ))

        addSection(content, "Buffering", "Receiver buffering targets")
        addSeekSetting(content, "Network buffer", settings.networkBufferMs, 100, 5000, "ms") {
            settings = settings.copy(networkBufferMs = it)
            saveSettings()
        }
        addSeekSetting(content, "Prebuffer", settings.prebufferMs, 0, 2000, "ms") {
            settings = settings.copy(prebufferMs = it)
            saveSettings()
        }
        addSeekSetting(content, "Playback latency target", settings.playbackLatencyMs, 5, 200, "ms") {
            settings = settings.copy(playbackLatencyMs = it)
            saveSettings()
        }

        addSection(content, "Presets", "Choose a starting configuration")
        addChoice(content, "Configuration preset",
            listOf("Stable", "Balanced", "Low Latency", "Custom"),
            settings.preset.displayName()
        ) { selected ->
            settings = when (selected) {
                "Stable" -> settings.copy(
                    preset = "stable",
                    networkBufferMs = 1000,
                    prebufferMs = 200,
                    playbackLatencyMs = 30
                )
                "Balanced" -> settings.copy(
                    preset = "balanced",
                    networkBufferMs = 500,
                    prebufferMs = 100,
                    playbackLatencyMs = 10
                )
                "Low Latency" -> settings.copy(
                    preset = "low_latency",
                    networkBufferMs = 250,
                    prebufferMs = 50,
                    playbackLatencyMs = 5
                )
                else -> settings.copy(preset = "custom")
            }
            saveSettings()
            showSettings()
        }

        addSpace(content, 20)
        addButton(content, "Back to player") { showHome() }
        addSpace(content, 12)
        content.addView(textView(
            "Settings are saved automatically on this device.",
            12f, muted
        ))

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
    }

    private fun addSection(parent: LinearLayout, title: String, subtitle: String) {
        addSpace(parent, 22)
        parent.addView(textView(title, 18f, text, true))
        addSpace(parent, 3)
        parent.addView(textView(subtitle, 12f, muted))
        addSpace(parent, 12)
    }

    private fun addInfo(parent: LinearLayout, label: String, value: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        row.addView(textView(label, 14f, muted), LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(textView(value, 14f, text, true))
        parent.addView(row)
    }

    private fun addChoice(
        parent: LinearLayout,
        label: String,
        options: List<String>,
        current: String,
        onSelected: (String) -> Unit
    ) {
        parent.addView(textView(label, 14f, text, true))
        addSpace(parent, 7)

        val choice = TextView(this).apply {
            text = "$current  ▾"
            textSize = 14f
            setTextColor(this@MainActivity.text)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(13), dp(13), dp(13))
            background = GradientDrawable().apply {
                setColor(panel)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), muted)
            }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(label)
                    .setItems(options.toTypedArray()) { _, which ->
                        onSelected(options[which])
                    }
                    .show()
            }
        }
        parent.addView(choice)
        addSpace(parent, 12)
    }

    private fun addTextSetting(
        parent: LinearLayout,
        label: String,
        current: String,
        onSave: (String) -> Unit
    ) {
        parent.addView(textView(label, 14f, text, true))
        addSpace(parent, 6)

        val field = EditText(this).apply {
            setSingleLine(true)
            setText(current)
            textSize = 14f
            setTextColor(this@MainActivity.text)
            setHintTextColor(muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(panel)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), muted)
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val value = text.toString().trim()
                    if (value.isNotEmpty()) onSave(value)
                }
            }
        }
        parent.addView(field)
        addSpace(parent, 12)
    }

    private fun addNumberSetting(
        parent: LinearLayout,
        label: String,
        current: Int,
        min: Int,
        max: Int,
        onSave: (Int) -> Unit
    ) {
        parent.addView(textView(label, 14f, text, true))
        addSpace(parent, 6)

        val field = EditText(this).apply {
            setSingleLine(true)
            setText(current.toString())
            textSize = 14f
            setTextColor(this@MainActivity.text)
            inputType = InputType.TYPE_CLASS_NUMBER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(panel)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), muted)
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val value = text.toString().toIntOrNull()
                    if (value != null && value in min..max) onSave(value)
                    else setText(current.toString())
                }
            }
        }
        parent.addView(field)
        addSpace(parent, 12)
    }

    private fun addSeekSetting(
        parent: LinearLayout,
        label: String,
        current: Int,
        min: Int,
        max: Int,
        unit: String,
        onChanged: (Int) -> Unit
    ) {
        val valueText = textView("$current $unit", 13f, accent, true)
        parent.addView(textView(label, 14f, text, true))
        parent.addView(valueText)

        val seek = SeekBar(this).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(
                if (dark) Color.rgb(48, 53, 62) else Color.rgb(220, 224, 231))
            this.max = max - min
            progress = (current - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = progress + min
                    valueText.text = "$value $unit"
                    if (fromUser) onChanged(value)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        parent.addView(seek)
        addSpace(parent, 12)
    }

    private fun String.displayName(): String = when (this) {
        "stable" -> "Stable"
        "balanced" -> "Balanced"
        "low_latency" -> "Low Latency"
        else -> "Custom"
    }
}
