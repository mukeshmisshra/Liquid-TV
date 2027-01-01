package com.liquidtv.launcher.data

import android.content.Context
import android.content.SharedPreferences
import com.liquidtv.launcher.ui.ThemePreset

enum class DefaultAppRole(val key: String, val displayLabel: String, val fallbackPkg: String) {
    MUSIC("default_app_music", "Default Music App", "com.google.android.youtube.tv"),
    PLAYBACK("default_app_playback", "Default Playback App", ""),
    TRAILER("default_app_trailer", "Default Trailer App", "com.google.android.youtube.tv"),
    BROWSER("default_app_browser", "Default Browser App", "com.tcl.browser"),
    FILES("default_app_files", "Default File Manager", "nextapp.fx")
}

/** The pins in the order [shown] on screen. Pins of apps that are not installed now stay, behind them: nobody sees those. */
internal fun pinOrder(saved: List<String>, shown: List<String>): List<String> = shown + (saved - shown.toSet())

class PrefsManager(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("liquidtv_prefs", Context.MODE_PRIVATE)

    fun getPinnedPackages(): List<String> {
        val raw = prefs.getString(KEY_PINNED_APPS, null)
        // Never saved → the starter set. Saved empty (the user un-pinned everything) → stays empty;
        // a blank value used to bring all seven defaults back.
        return if (raw == null) {
            listOf(
                "com.netflix.ninja",
                "in.startv.hotstar",
                "com.amazon.amazonvideo.livingroom",
                "org.smarttube.beta",
                "com.sonyliv",
                "app.netmirror.newtv",
                "org.videolan.vlc"
            )
        } else {
            raw.split(",").filter { it.isNotBlank() }
        }
    }

    /** True once the user changed the pins (even to none). */
    fun hasSavedPins(): Boolean = prefs.contains(KEY_PINNED_APPS)

    fun togglePinnedPackage(pkg: String): Boolean {
        val list = getPinnedPackages().toMutableList()
        val added = if (list.contains(pkg)) {
            list.remove(pkg)
            false
        } else {
            list.add(pkg)
            true
        }
        prefs.edit().putString(KEY_PINNED_APPS, list.joinToString(",")).apply()
        return added
    }

    fun savePinOrder(shown: List<String>) {
        prefs.edit().putString(KEY_PINNED_APPS, pinOrder(getPinnedPackages(), shown).joinToString(",")).apply()
    }

    fun getWatchlistIds(): List<String> {
        val raw = prefs.getString(KEY_WATCHLIST_IDS, null)
        return if (raw == null) {
            listOf("dark", "severance", "interstellar")
        } else {
            raw.split(",").filter { it.isNotBlank() }
        }
    }

    fun isInWatchlist(id: String): Boolean = getWatchlistIds().contains(id)

    fun toggleWatchlist(id: String): Boolean {
        val list = getWatchlistIds().toMutableList()
        val added = if (list.contains(id)) {
            list.remove(id)
            false
        } else {
            list.add(0, id)
            true
        }
        prefs.edit().putString(KEY_WATCHLIST_IDS, list.joinToString(",")).apply()
        return added
    }

    fun getThemePreset(): ThemePreset {
        val rawId = prefs.getInt(KEY_THEME_PRESET, -1)
        if (rawId >= 0) {
            return ThemePreset.values().firstOrNull { it.id == rawId } ?: ThemePreset.JET_BLACK
        }
        return if (isJetBlackTheme()) ThemePreset.JET_BLACK else ThemePreset.LIGHT
    }

    fun setThemePreset(preset: ThemePreset) {
        prefs.edit()
            .putInt(KEY_THEME_PRESET, preset.id)
            .putBoolean(KEY_JET_BLACK_THEME, preset != ThemePreset.LIGHT)
            .apply()
    }

    fun isJetBlackTheme(): Boolean = prefs.getBoolean(KEY_JET_BLACK_THEME, true)

    fun setJetBlackTheme(jetBlack: Boolean) {
        setThemePreset(if (jetBlack) ThemePreset.JET_BLACK else ThemePreset.LIGHT)
    }

    /** The "Set up this TV" screen was shown once (it opens by itself only the first time). */
    fun isSetupSeen(): Boolean = prefs.getBoolean("setup_seen", false)

    fun setSetupSeen() {
        prefs.edit().putBoolean("setup_seen", true).apply()
    }

    /** The owner's Gemini key. On disk it is locked with the TV's own keystore ([SecretBox]). */
    fun getGeminiApiKey(): String = synchronized(KEY_LOCK) { readGeminiApiKey() }

    private fun readGeminiApiKey(): String {
        openedKey?.let { return it }
        val locked = prefs.getString(KEY_GEMINI_LOCKED, "").orEmpty()
        if (locked.isNotEmpty()) {
            // Not remembered when it fails: the keystore can be busy just after the TV starts.
            return SecretBox.open(locked)?.also { openedKey = it }.orEmpty()
        }
        // Saved by an older version as plain text: lock it now.
        val plain = prefs.getString(KEY_GEMINI_KEY, "").orEmpty()
        if (plain.isNotEmpty()) writeGeminiApiKey(plain)
        return plain
    }

    /** False only when the TV's keystore does not work and the key had to stay as it was. */
    fun setGeminiApiKey(key: String): Boolean = synchronized(KEY_LOCK) { writeGeminiApiKey(key) }

    private fun writeGeminiApiKey(key: String): Boolean {
        val clean = key.trim()
        openedKey = clean
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_GEMINI_LOCKED).remove(KEY_GEMINI_KEY).apply()
            return true
        }
        // Opened again before the plain copy goes, so a faulty keystore can never lose the key.
        val locked = SecretBox.lock(clean)?.takeIf { SecretBox.open(it) == clean }
        if (locked == null) {
            prefs.edit().putString(KEY_GEMINI_KEY, clean).remove(KEY_GEMINI_LOCKED).apply()
            return false
        }
        prefs.edit().putString(KEY_GEMINI_LOCKED, locked).remove(KEY_GEMINI_KEY).apply()
        return true
    }

    fun getRecentGeminiQueries(): List<String> {
        val raw = prefs.getString(KEY_GEMINI_RECENT, "") ?: ""
        return raw.split("||").filter { it.isNotBlank() && !SecretBox.looksLikeApiKey(it) }.take(3)
    }

    /** Where the owner was in the launcher ([UiState]). */
    fun getUiState(): UiState? = UiState.fromJson(prefs.getString(KEY_UI_STATE, null))

    fun setUiState(state: UiState?) {
        prefs.edit().apply { if (state == null) remove(KEY_UI_STATE) else putString(KEY_UI_STATE, state.toJson()) }.apply()
    }

    /** Hindi / All India / India + World on the Live TV page. */
    fun getLiveScope(): LiveScope = LiveScope.values().firstOrNull { it.name == prefs.getString(KEY_LIVE_SCOPE, null) } ?: LiveScope.HINDI

    fun setLiveScope(scope: LiveScope) = prefs.edit().putString(KEY_LIVE_SCOPE, scope.name).apply()

    private fun channelKeys(key: String): List<String> = prefs.getString(key, "").orEmpty().split('\n').filter { it.isNotBlank() }

    fun getKeptChannels(): List<String> = channelKeys(KEY_LIVE_KEPT)

    fun getRecentChannels(): List<String> = channelKeys(KEY_LIVE_RECENT)

    fun isKeptChannel(c: LiveChannel): Boolean = MyChannels.key(c) in getKeptChannels()

    /** True when the channel is kept now. */
    fun toggleKeptChannel(c: LiveChannel): Boolean {
        val key = MyChannels.key(c)
        val next = MyChannels.toggled(getKeptChannels(), key)
        prefs.edit().putString(KEY_LIVE_KEPT, next.joinToString("\n")).apply()
        return key in next
    }

    fun addRecentChannel(c: LiveChannel) =
        prefs.edit().putString(KEY_LIVE_RECENT, MyChannels.played(getRecentChannels(), MyChannels.key(c)).joinToString("\n")).apply()

    fun addRecentGeminiQuery(query: String) {
        val clean = query.trim()
        if (clean.length < 2 || SecretBox.looksLikeApiKey(clean)) return
        val next = (listOf(clean) + getRecentGeminiQueries().filterNot { it.equals(clean, ignoreCase = true) }).take(3)
        prefs.edit().putString(KEY_GEMINI_RECENT, next.joinToString("||")).apply()
    }

    /** Ad blocking on or off, as picked in LiquidTV; null while nobody has picked. */
    fun adBlockChoice(): Boolean? = if (prefs.contains(KEY_ADBLOCK_ENABLED)) prefs.getBoolean(KEY_ADBLOCK_ENABLED, false) else null

    fun setAdBlockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_ENABLED, enabled).apply()
    }

    fun getAdBlockHostname(): String =
        prefs.getString(KEY_ADBLOCK_HOST, AdBlockProfile.HAGEZI_PRO_PLUS.hostname)
            ?: AdBlockProfile.HAGEZI_PRO_PLUS.hostname

    fun setAdBlockHostname(hostname: String) {
        prefs.edit().putString(KEY_ADBLOCK_HOST, hostname.trim()).apply()
    }

    fun getGeminiVoiceName(): String = prefs.getString(KEY_GEMINI_VOICE_NAME, "") ?: ""

    fun setGeminiVoiceName(name: String) {
        prefs.edit().putString(KEY_GEMINI_VOICE_NAME, name.trim()).apply()
    }

    fun getGeminiVoicePreset(): String = prefs.getString(KEY_GEMINI_VOICE_PRESET, "hi_female") ?: "hi_female"

    fun setGeminiVoicePreset(preset: String) {
        prefs.edit().putString(KEY_GEMINI_VOICE_PRESET, preset).apply()
    }

    fun getGeminiSpeechRate(): Float = prefs.getFloat(KEY_GEMINI_SPEECH_RATE, 1.0f)

    fun setGeminiSpeechRate(rate: Float) {
        prefs.edit().putFloat(KEY_GEMINI_SPEECH_RATE, rate.coerceIn(0.75f, 1.35f)).apply()
    }

    fun getDefaultAppPackage(role: DefaultAppRole): String {
        val raw = prefs.getString(role.key, null)
        return if (raw.isNullOrBlank()) role.fallbackPkg else raw.trim()
    }

    fun setDefaultAppPackage(role: DefaultAppRole, packageName: String) {
        prefs.edit().putString(role.key, packageName.trim()).apply()
    }

    fun clearDefaultAppPackage(role: DefaultAppRole) {
        prefs.edit().remove(role.key).apply()
    }

    fun clearAllDefaultApps() {
        val ed = prefs.edit()
        DefaultAppRole.values().forEach { ed.remove(it.key) }
        ed.apply()
    }

    fun getLastAgentSummary(): String = prefs.getString(KEY_AGENT_SUMMARY, "") ?: ""

    fun setLastAgentSummary(summary: String) {
        prefs.edit().putString(KEY_AGENT_SUMMARY, summary).apply()
    }

    fun getLastAgentRunMs(): Long = prefs.getLong(KEY_AGENT_RUN_MS, 0L)

    fun setLastAgentRunMs(ms: Long) {
        prefs.edit().putLong(KEY_AGENT_RUN_MS, ms).apply()
    }

    fun getKnownWifiSsids(): List<String> {
        val raw = prefs.getString(KEY_KNOWN_WIFI_SSIDS, null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i).trim().takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun recordKnownWifiSsid(rawSsid: String) {
        val clean = rawSsid.trim().removePrefix("\"").removeSuffix("\"").trim()
        if (clean.isBlank() || clean.equals("<unknown ssid>", ignoreCase = true) || clean.equals("0x", ignoreCase = true)) {
            return
        }
        val list = getKnownWifiSsids().toMutableList()
        list.removeAll { it.equals(clean, ignoreCase = false) }
        list.add(0, clean)
        val trimmed = list.take(16)
        val arr = org.json.JSONArray()
        trimmed.forEach { arr.put(it) }
        prefs.edit().putString(KEY_KNOWN_WIFI_SSIDS, arr.toString()).apply()
    }

    fun isGoogleWallpaperSeeded(): Boolean = prefs.getBoolean(KEY_GOOGLE_WALLPAPER_SEEDED, false)

    fun markGoogleWallpaperSeeded() {
        prefs.edit().putBoolean(KEY_GOOGLE_WALLPAPER_SEEDED, true).apply()
    }

    fun getAgentMemory(): List<String> {
        val raw = prefs.getString(KEY_AGENT_MEMORY, null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun appendAgentMemory(entry: String) {
        val clean = entry.trim()
        if (clean.isBlank()) return
        val list = getAgentMemory().toMutableList()
        list.add(clean)
        val trimmed = list.takeLast(5)
        val arr = org.json.JSONArray()
        trimmed.forEach { arr.put(it) }
        prefs.edit().putString(KEY_AGENT_MEMORY, arr.toString()).apply()
    }

    fun getSubscriptionExpiries(): Map<String, Long> {
        val raw = prefs.getString(KEY_SUB_EXPIRIES, null) ?: return emptyMap()
        return try {
            val obj = org.json.JSONObject(raw)
            val map = linkedMapOf<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, 0L)
                if (v > 0L) map[k] = v
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun setSubscriptionExpiry(serviceId: String, expiryMs: Long?) {
        val map = getSubscriptionExpiries().toMutableMap()
        if (expiryMs == null || expiryMs <= 0L) {
            map.remove(serviceId)
        } else {
            map[serviceId] = expiryMs
        }
        val obj = org.json.JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString(KEY_SUB_EXPIRIES, obj.toString()).apply()
    }

    companion object {
        private const val KEY_PINNED_APPS = "pinned_apps"
        private const val KEY_WATCHLIST_IDS = "watchlist_ids"
        private const val KEY_THEME_PRESET = "theme_preset"
        private const val KEY_JET_BLACK_THEME = "jet_black_theme"
        /** The key opened once per start; every part of the app has its own PrefsManager. */
        private val KEY_LOCK = Any()
        @Volatile private var openedKey: String? = null
        private const val KEY_GEMINI_KEY = "gemini_api_key"
        private const val KEY_GEMINI_LOCKED = "gemini_api_key_locked"
        private const val KEY_UI_STATE = "ui_state"
        private const val KEY_LIVE_SCOPE = "live_scope"
        private const val KEY_LIVE_KEPT = "live_kept"
        private const val KEY_LIVE_RECENT = "live_recent"
        private const val KEY_GEMINI_RECENT = "gemini_recent_queries"
        private const val KEY_ADBLOCK_ENABLED = "adblock_enabled"
        private const val KEY_ADBLOCK_HOST = "adblock_hostname"
        private const val KEY_GEMINI_VOICE_NAME = "gemini_voice_name"
        private const val KEY_GEMINI_VOICE_PRESET = "gemini_voice_preset"
        private const val KEY_GEMINI_SPEECH_RATE = "gemini_speech_rate"
        private const val KEY_AGENT_SUMMARY = "tv_agent_last_summary"
        private const val KEY_AGENT_RUN_MS = "tv_agent_last_run_ms"
        private const val KEY_KNOWN_WIFI_SSIDS = "known_wifi_ssids"
        private const val KEY_GOOGLE_WALLPAPER_SEEDED = "google_wallpaper_seeded_v1"
        private const val KEY_AGENT_MEMORY = "tv_agent_memory_trail"
        private const val KEY_SUB_EXPIRIES = "ott_subscription_expiries"
    }
}
