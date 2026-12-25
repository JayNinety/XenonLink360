package com.xenonlink360.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class AudioPlaybackService : Service(), AudioReceiver.Listener {
    companion object {
        const val ACTION_START = "com.xenonlink360.app.START"
        const val ACTION_STOP = "com.xenonlink360.app.STOP"
        const val ACTION_UPDATE = "com.xenonlink360.app.UPDATE"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_BUFFER = "networkBufferMs"
        const val EXTRA_PREBUFFER = "prebufferMs"
        const val EXTRA_LATENCY = "playbackLatencyMs"
        private const val CHANNEL = "xbox_audio_playback"
        private const val NOTIFICATION_ID = 36000

        @Volatile var currentState = "stopped"
            private set
        @Volatile var currentMessage = "Start the receiver when the Xbox stream is ready."
            private set
        @Volatile var active = false
            private set
    }

    private var receiver: AudioReceiver? = null
    private var session: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var receivedBytes = 0L
    private var bufferedMs = 0
    private var droppedBytes = 0L
    private var capacityMs = 0

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "XenonLink360 playback",
                NotificationManager.IMPORTANCE_LOW)
            channel.description = "XenonLink360 receiver status and controls"
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
        session = MediaSession(this, "XenonLink360").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onStop() { stopPlayback() }
            })
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "XenonLink360")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Xbox 360 Audio")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Wireless Audio Streaming")
            .build())
        isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopPlayback()
            ACTION_START -> if (receiver == null) {
                // Android requires foreground promotion immediately after service start.
                startForeground(NOTIFICATION_ID, notification())
                startPlayback(intent)
            }
        }
        return START_NOT_STICKY
    }

    private fun startPlayback(intent: Intent) {
        val host = intent.getStringExtra(EXTRA_HOST) ?: "192.168.0.159"
        val port = intent.getIntExtra(EXTRA_PORT, 36000)
        val buffer = intent.getIntExtra(EXTRA_BUFFER, 500)
        val prebuffer = intent.getIntExtra(EXTRA_PREBUFFER, 100)
        val latency = intent.getIntExtra(EXTRA_LATENCY, 10)

        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "AudioRelay:Playback").apply {
                setReferenceCounted(false)
                acquire(12L * 60L * 60L * 1000L)
            }
        } catch (_: Exception) { }

        active = true
        publishState("connecting", "Connecting to $host:$port")
        receiver = AudioReceiver(applicationContext, host, port, buffer, prebuffer,
            latency, this).also { it.start() }
        refreshNotification()
    }

    private fun stopPlayback() {
        active = false
        receiver?.stop()
        receiver = null
        releaseWakeLock()
        publishState("stopped", "Receiver stopped.")
        stopForeground(true)
        stopSelf()
    }

    private fun releaseWakeLock() {
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
        wakeLock = null
    }

    override fun onStateChanged(state: String, message: String) {
        if (state == "disconnected" || state == "error") active = false
        publishState(state, message)
        val playback = when (state) {
            "playing" -> PlaybackState.STATE_PLAYING
            "buffering", "connecting", "connected" -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_STOPPED
        }
        session?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_STOP)
            .setState(playback, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
        refreshNotification()
        if (state == "disconnected" || state == "error") {
            receiver = null
            releaseWakeLock()
            stopForeground(true)
            stopSelf()
        }
    }

    override fun onStats(stats: ReceiverStats) {
        receivedBytes = stats.receivedBytes
        bufferedMs = stats.bufferedMs
        droppedBytes = stats.droppedBytes
        capacityMs = stats.bufferCapacityMs
        sendUpdate()
    }

    private fun publishState(value: String, message: String) {
        currentState = value
        currentMessage = message
        sendUpdate()
    }

    private fun sendUpdate() {
        sendBroadcast(Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra("state", currentState)
            putExtra("message", currentMessage)
            putExtra("active", active)
            putExtra("receivedBytes", receivedBytes)
            putExtra("bufferedMs", bufferedMs)
            putExtra("droppedBytes", droppedBytes)
            putExtra("capacityMs", capacityMs)
        })
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java), flags)
        val stopIntent = Intent(this, AudioPlaybackService::class.java).apply {
            action = ACTION_STOP
        }
        val stop = PendingIntent.getService(this, 2, stopIntent, flags)
        val action = Notification.Action.Builder(R.drawable.ic_stop,
            "Stop", stop).build()
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher))
            .setContentTitle("XenonLink360")
            .setContentText(notificationStatus())
            .setColor(android.graphics.Color.rgb(65, 220, 35))
            .setContentIntent(open)
            .setOngoing(active)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action)
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0))
            .build()
    }

    private fun notificationStatus(): String = when (currentState) {
        "connecting" -> "Connecting to Xbox 360…"
        "connected" -> "Connected · Waiting for audio"
        "buffering" -> "Connected · Buffering audio"
        "playing" -> "Connected · Playing audio"
        "disconnected" -> "Disconnected"
        "error" -> currentMessage.ifBlank { "Connection error" }
        else -> currentMessage
    }

    private fun refreshNotification() {
        if (active) try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, notification())
        } catch (_: Exception) { }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        active = false
        receiver?.stop()
        receiver = null
        releaseWakeLock()
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }
}
