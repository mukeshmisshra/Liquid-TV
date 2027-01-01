package com.liquidtv.launcher.data

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.UnknownHostException

enum class AdBlockProfile(
    val id: String,
    val label: String,
    val hostname: String,
    val shortBadge: String
) {
    HAGEZI_PRO_PLUS(
        id = "hagezi_pro_plus",
        label = "Standard",
        hostname = "x-hagezi-proplus.freedns.controld.com",
        shortBadge = "🛡 AdBlock"
    ),
    HAGEZI_ULTIMATE(
        id = "hagezi_ultimate",
        label = "Strict",
        hostname = "x-hagezi-ultimate.freedns.controld.com",
        shortBadge = "🛡 Max Ads"
    ),
    ADGUARD(
        id = "adguard",
        label = "AdGuard",
        hostname = "dns.adguard-dns.com",
        shortBadge = "🛡 AdGuard"
    ),
    OFF(
        id = "off",
        label = "Paused",
        hostname = "",
        shortBadge = "⚠ Ads Off"
    ),

    /** A Private DNS host that isn't one of the presets above (set in TV settings or by adb). */
    CUSTOM(
        id = "custom",
        label = "Custom",
        hostname = "",
        shortBadge = "🛡 Custom DNS"
    );

    companion object {
        fun fromHostname(hostname: String?): AdBlockProfile {
            val clean = hostname?.trim()?.lowercase().orEmpty()
            return values().firstOrNull { it.hostname.isNotEmpty() && it.hostname == clean }
                ?: if (clean.isEmpty()) OFF else CUSTOM
        }
    }
}

data class AdBlockTestResult(
    val blockedCount: Int,
    val totalTested: Int,
    val internetOk: Boolean
) {
    val allBlocked: Boolean get() = internetOk && blockedCount == totalTested
}

/**
 * Manages system-wide Android Private DNS ad-blocking integration and live DNS verification.
 */
object AdBlockController {

    private val TEST_AD_HOSTS = listOf(
        "doubleclick.net",
        "pagead2.googlesyndication.com",
        "googleads.g.doubleclick.net",
        "ads.youtube.com",
        "s0.2mdn.net",
        "googleadservices.com",
        "tpc.googlesyndication.com",
        "app-measurement.com"
    )

    fun currentProfile(context: Context): AdBlockProfile {
        val mode = Settings.Global.getString(context.contentResolver, "private_dns_mode")
        if (mode != "hostname") return AdBlockProfile.OFF
        val host = Settings.Global.getString(context.contentResolver, "private_dns_specifier")
        return AdBlockProfile.fromHostname(host)
    }

    /** What to call the active DNS: the preset's name, or the real hostname for a custom one. */
    fun currentLabel(context: Context): String {
        val profile = currentProfile(context)
        if (profile != AdBlockProfile.CUSTOM) return profile.label
        val host = Settings.Global.getString(context.contentResolver, "private_dns_specifier")?.trim().orEmpty()
        return if (host.isEmpty()) profile.label else "Private DNS: $host"
    }

    fun applyProfile(context: Context, prefs: PrefsManager, profile: AdBlockProfile): Boolean {
        return try {
            if (profile == AdBlockProfile.OFF) {
                prefs.setAdBlockEnabled(false)
                Settings.Global.putString(context.contentResolver, "private_dns_mode", "opportunistic")
            } else {
                prefs.setAdBlockEnabled(true)
                prefs.setAdBlockHostname(profile.hostname)
                Settings.Global.putString(context.contentResolver, "private_dns_specifier", profile.hostname)
                Settings.Global.putString(context.contentResolver, "private_dns_mode", "hostname")
            }
            hardenPrivacyFlags(context)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Whether ad blocking is to be kept on. It sends the name of every site the TV opens to the resolver, so it is
     * never switched on unasked. [choice] is what was picked in LiquidTV. Without one, a preset that is on already
     * counts as picked: up to 1.7.8 LiquidTV switched it on by itself.
     */
    fun isWanted(choice: Boolean?, mode: String?, host: String?): Boolean =
        choice ?: (mode == "hostname" && AdBlockProfile.fromHostname(host) !in setOf(AdBlockProfile.OFF, AdBlockProfile.CUSTOM))

    fun ensureActiveIfPreferred(context: Context, prefs: PrefsManager) {
        val currentMode = Settings.Global.getString(context.contentResolver, "private_dns_mode")
        val currentHost = Settings.Global.getString(context.contentResolver, "private_dns_specifier")
        val choice = prefs.adBlockChoice()
        if (!isWanted(choice, currentMode, currentHost)) return
        if (choice == null) {
            prefs.setAdBlockHostname(AdBlockProfile.fromHostname(currentHost).hostname)
            prefs.setAdBlockEnabled(true)
        }
        hardenPrivacyFlags(context)
        val targetHost = prefs.getAdBlockHostname()
        if (currentMode != "hostname" || currentHost.isNullOrBlank()) {
            try {
                Settings.Global.putString(context.contentResolver, "private_dns_specifier", targetHost)
                Settings.Global.putString(context.contentResolver, "private_dns_mode", "hostname")
            } catch (_: Exception) {
            }
        }
    }

    private fun hardenPrivacyFlags(context: Context) {
        try {
            Settings.Secure.putInt(context.contentResolver, "limit_ad_tracking", 1)
            Settings.Global.putInt(context.contentResolver, "send_action_app_error", 0)
        } catch (_: Exception) {
        }
    }

    suspend fun verifyLiveBlocking(): AdBlockTestResult = withContext(Dispatchers.IO) {
        val internetOk = try {
            InetAddress.getByName("google.com").hostAddress?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        }
        var blocked = 0
        for (host in TEST_AD_HOSTS) {
            val isBlocked = try {
                val addrs = InetAddress.getAllByName(host)
                addrs.isEmpty() || addrs.all { it.isLoopbackAddress || it.isAnyLocalAddress }
            } catch (_: UnknownHostException) {
                true
            } catch (_: Exception) {
                false
            }
            if (isBlocked) blocked++
        }
        AdBlockTestResult(blockedCount = blocked, totalTested = TEST_AD_HOSTS.size, internetOk = internetOk)
    }
}
