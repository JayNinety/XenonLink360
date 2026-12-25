package com.xenonlink360.app

import android.content.Context

data class AppSettings(
    val preset: String = "balanced",
    val darkMode: String = "system",

    val xboxHost: String = "192.168.0.159",
    val xboxPort: Int = 36000,
    val autoReconnect: Boolean = true,

    val sampleRate: Int = 48000,
    val channels: Int = 2,
    val sampleFormat: String = "PCM_16",

    val networkBufferMs: Int = 500,
    val prebufferMs: Int = 100,
    val playbackLatencyMs: Int = 10
) {
    val bitrateKbps: Int
        get() = sampleRate * channels * 16 / 1000
}

object SettingsStore {
    private const val FILE_NAME = "xbox_audio_settings"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): AppSettings {
        val p = prefs(context)
        val oldPreset = p.getString("preset", null)
        val migratedPreset = when (oldPreset) {
            null -> "balanced"
            "low_latency" -> "balanced"
            "balanced" -> "stable"
            "stable" -> "custom"
            else -> oldPreset
        }
        if (oldPreset != migratedPreset) {
            p.edit().putString("preset", migratedPreset).apply()
        }

        return AppSettings(
            preset = migratedPreset,
            darkMode = p.getString("darkMode", "system") ?: "system",

            xboxHost = p.getString("xboxHost", "192.168.0.159") ?: "192.168.0.159",
            xboxPort = p.getInt("xboxPort", 36000),
            autoReconnect = p.getBoolean("autoReconnect", true),

            sampleRate = p.getInt("sampleRate", 48000),
            channels = p.getInt("channels", 2),
            sampleFormat = p.getString("sampleFormat", "PCM_16") ?: "PCM_16",

            networkBufferMs = p.getInt("networkBufferMs", 500),
            prebufferMs = p.getInt("prebufferMs", 100),
            playbackLatencyMs = p.getInt("playbackLatencyMs", 10)
        )
    }

    fun save(context: Context, settings: AppSettings) {
        prefs(context).edit()
            .putString("preset", settings.preset)
            .putString("darkMode", settings.darkMode)
            .putString("xboxHost", settings.xboxHost)
            .putInt("xboxPort", settings.xboxPort)
            .putBoolean("autoReconnect", settings.autoReconnect)
            .putInt("sampleRate", settings.sampleRate)
            .putInt("channels", settings.channels)
            .putString("sampleFormat", settings.sampleFormat)
            .putInt("networkBufferMs", settings.networkBufferMs)
            .putInt("prebufferMs", settings.prebufferMs)
            .putInt("playbackLatencyMs", settings.playbackLatencyMs)
            .apply()
    }
}
