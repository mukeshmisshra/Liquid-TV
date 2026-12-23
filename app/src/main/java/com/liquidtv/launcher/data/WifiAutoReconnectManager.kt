package com.liquidtv.launcher.data

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.liquidtv.launcher.RemoteButtonService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Continuous Autonomous Wi-Fi Auto-Reconnect Watchdog:
 * 1. Keeps OS auto-join flags healthy (wifi_wakeup_enabled=1, wifi_scan_always_enabled=1,
 *    wifi_scan_throttle_enabled=0, wifi_sleep_policy=2, auto_wifi=1).
 * 2. Records every previously connected Wi-Fi SSID cleanly in priority order.
 * 3. Watches Wi-Fi ON/OFF transitions, screen wake, and disconnects to trigger immediate
 *    unthrottled scans so Android's SavedNetworkNominator joins saved networks right away
 *    instead of stalling on MediaTek empty-scan backoff (40s-320s).
 * 4. If Wi-Fi remains enabled & disconnected for >25s while a previously connected SSID is
 *    available in scan results on the Launcher screen, triggers safe Accessibility selection.
 */
object WifiAutoReconnectManager {

    private const val TAG = "LiquidTV_Wifi"
    private const val DISCONNECTED_POLL_MS = 10_000L
    private const val CONNECTED_POLL_MS = 30_000L
    /** At most one scan/reconnect nudge per this window. */
    private const val NUDGE_COOLDOWN_MS = 30_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var started = false
    private var receiverRegistered = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var watchdogJob: Job? = null

    @Volatile
    private var isLauncherForeground = false

    @Volatile
    private var disconnectedWithCandidateSinceMs = 0L

    @Volatile
    private var lastNudgeMs = 0L

    @Volatile
    private var statusListener: ((connectedSsid: String?, availableKnownSsid: String?, wifiEnabled: Boolean) -> Unit)? = null

    fun setLauncherForeground(foreground: Boolean) {
        isLauncherForeground = foreground
    }

    fun setStatusListener(listener: ((connectedSsid: String?, availableKnownSsid: String?, wifiEnabled: Boolean) -> Unit)?) {
        statusListener = listener
    }

    @Synchronized
    fun start(context: Context) {
        val appCtx = context.applicationContext
        enforceAutoJoinSettings(appCtx)
        recordCurrentWifiIfConnected(appCtx)

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(wifiReceiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    appCtx.registerReceiver(wifiReceiver, filter)
                }
                receiverRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register Wi-Fi receiver: ${e.message}")
            }
        }

        if (networkCallback == null) {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        disconnectedWithCandidateSinceMs = 0L
                        recordCurrentWifiIfConnected(appCtx)
                        notifyStatus(appCtx)
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        val ssid = extractSsid(caps, appCtx)
                        if (!ssid.isNullOrBlank()) {
                            PrefsManager(appCtx).recordKnownWifiSsid(ssid)
                        }
                        disconnectedWithCandidateSinceMs = 0L
                        notifyStatus(appCtx)
                    }

                    override fun onLost(network: Network) {
                        Log.i(TAG, "Wi-Fi transport lost — scheduling immediate reconnect scan burst")
                        notifyStatus(appCtx)
                        triggerScanBurst(appCtx)
                    }
                }
                networkCallback = cb
                try {
                    cm.registerNetworkCallback(req, cb)
                } catch (e: Exception) {
                    Log.w(TAG, "NetworkCallback error: ${e.message}")
                }
            }
        }

        if (watchdogJob == null) {
            watchdogJob = scope.launch {
                while (isActive) {
                    val waitMs = try {
                        runCheckCycle(appCtx)
                    } catch (e: Exception) {
                        Log.w(TAG, "Watchdog check warning: ${e.message}")
                        DISCONNECTED_POLL_MS
                    }
                    delay(waitMs)
                }
            }
        }
        started = true
        notifyStatus(appCtx)
    }

    private val AUTO_JOIN = mapOf(
        "wifi_scan_always_enabled" to 1,
        "wifi_wakeup_enabled" to 1,
        "wifi_sleep_policy" to 2,
        "wifi_scan_throttle_enabled" to 0,
        "auto_wifi" to 1,
        "wifi_networks_available_notification_on" to 1
    )

    /**
     * Puts right the Wi-Fi settings that are not as they should be; true only when one had to be
     * changed. It used to rewrite all of them and say yes every time, which the agents counted as a repair.
     */
    fun enforceAutoJoinSettings(context: Context): Boolean {
        val cr = context.contentResolver
        return try {
            val wrong = AUTO_JOIN.filter { (k, v) -> Settings.Global.getInt(cr, k, Int.MIN_VALUE) != v }
            wrong.forEach { (k, v) -> Settings.Global.putInt(cr, k, v) }
            wrong.isNotEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Could not update Wi-Fi global flags: ${e.message}")
            false
        }
    }

    fun checkAndReconnectNow(context: Context): String {
        val appCtx = context.applicationContext
        enforceAutoJoinSettings(appCtx)
        val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return "Wi-Fi service unavailable"
        if (!wm.isWifiEnabled) {
            return "Wi-Fi is currently turned off (Wi-Fi Auto-Wakeup is enabled)."
        }
        val currentSsid = getConnectedSsid(appCtx)
        if (!currentSsid.isNullOrBlank()) {
            PrefsManager(appCtx).recordKnownWifiSsid(currentSsid)
            return "Connected to $currentSsid (auto-reconnect protection active)."
        }
        if (osIsJoining(wm)) {
            return "Connecting to saved Wi-Fi..."
        }
        nudge(wm, reconnect = true, ignoreCooldown = true)
        val best = findBestAvailableKnownSsid(appCtx, wm)
        return if (best != null) {
            "Scanning and connecting to saved Wi-Fi: ${best.first} (${best.second} dBm)"
        } else {
            "Scanning for saved Wi-Fi networks..."
        }
    }

    /**
     * True while Android itself is joining a network: authenticating, handshaking, or
     * waiting for its IP address (COMPLETED but not yet the active network). A scan or
     * reconnect() at that moment takes the radio off channel and the DHCP request times
     * out (CMD_IP_CONFIGURATION_LOST), so the join fails and starts over — on 22 Dec the
     * TV failed three joins in a row this way and had to be connected by hand.
     */
    @Suppress("DEPRECATION")
    private fun osIsJoining(wm: WifiManager): Boolean {
        return when (wm.connectionInfo?.supplicantState) {
            SupplicantState.AUTHENTICATING,
            SupplicantState.ASSOCIATING,
            SupplicantState.ASSOCIATED,
            SupplicantState.FOUR_WAY_HANDSHAKE,
            SupplicantState.GROUP_HANDSHAKE,
            SupplicantState.COMPLETED -> true
            else -> false
        }
    }

    /**
     * Scans (and optionally asks for a reconnect) only when Android is idle and not more
     * often than [NUDGE_COOLDOWN_MS]. Android's own auto-join picks the network; this
     * only wakes it from a long empty-scan backoff.
     */
    @Suppress("DEPRECATION")
    private fun nudge(wm: WifiManager, reconnect: Boolean, ignoreCooldown: Boolean = false): Boolean {
        if (osIsJoining(wm)) return false
        val now = SystemClock.elapsedRealtime()
        if (!ignoreCooldown && lastNudgeMs != 0L && now - lastNudgeMs < NUDGE_COOLDOWN_MS) return false
        lastNudgeMs = now
        try {
            wm.startScan()
        } catch (_: Exception) {
        }
        if (reconnect) {
            try {
                wm.reconnect()
            } catch (_: Exception) {
            }
        }
        return true
    }

    private fun runCheckCycle(context: Context): Long {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return CONNECTED_POLL_MS
        if (!wm.isWifiEnabled) {
            disconnectedWithCandidateSinceMs = 0L
            enforceAutoJoinSettings(context)
            notifyStatus(context)
            return 20_000L
        }

        val connectedSsid = getConnectedSsid(context)
        if (!connectedSsid.isNullOrBlank()) {
            PrefsManager(context).recordKnownWifiSsid(connectedSsid)
            disconnectedWithCandidateSinceMs = 0L
            notifyStatus(context)
            return CONNECTED_POLL_MS
        }

        // Wi-Fi is ON but not the active network. If Android is already joining, leave it
        // alone until it finishes or gives up.
        if (osIsJoining(wm)) {
            notifyStatus(context)
            return DISCONNECTED_POLL_MS
        }
        enforceAutoJoinSettings(context)

        val best = findBestAvailableKnownSsid(context, wm)
        if (best != null) {
            val now = System.currentTimeMillis()
            if (disconnectedWithCandidateSinceMs == 0L) {
                disconnectedWithCandidateSinceMs = now
            }
            if (nudge(wm, reconnect = true)) {
                Log.i(TAG, "Wi-Fi ON & idle — saved network '${best.first}' available (${best.second} dBm); nudged reconnect")
            }
            // No automatic clicking through TV Settings any more: driving the Settings Wi-Fi
            // screen via Accessibility crashed com.android.tv.settings (WifiConnectionActivity
            // ClassCastException, 10 Dec). The OS auto-join plus scan/reconnect nudges suffice.
        } else {
            disconnectedWithCandidateSinceMs = 0L
            nudge(wm, reconnect = false)
        }
        notifyStatus(context)
        return DISCONNECTED_POLL_MS
    }

    private fun triggerScanBurst(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            enforceAutoJoinSettings(appCtx)
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return@launch
            for (delayMs in listOf(800L, 3500L, 8000L)) {
                delay(delayMs)
                if (!wm.isWifiEnabled || getConnectedSsid(appCtx) != null) break
                nudge(wm, reconnect = true)
            }
        }
    }

    private fun recordCurrentWifiIfConnected(context: Context) {
        val ssid = getConnectedSsid(context)
        if (!ssid.isNullOrBlank()) {
            PrefsManager(context).recordKnownWifiSsid(ssid)
        }
    }

    fun getConnectedSsid(context: Context): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val active = cm?.activeNetwork
        val caps = if (active != null) cm.getNetworkCapabilities(active) else null
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            extractSsid(caps, context)?.let { return it }
        }
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            // Confirm via WifiManager in case network is still associating
            return null
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun extractSsid(caps: NetworkCapabilities, context: Context): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = caps.transportInfo as? WifiInfo
            val raw = info?.ssid?.trim()?.removePrefix("\"")?.removeSuffix("\"")?.trim()
            if (!raw.isNullOrBlank() && !raw.equals("<unknown ssid>", ignoreCase = true)) {
                return raw
            }
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        val raw = wm.connectionInfo?.ssid?.trim()?.removePrefix("\"")?.removeSuffix("\"")?.trim()
        return raw?.takeIf { it.isNotBlank() && !it.equals("<unknown ssid>", ignoreCase = true) }
    }

    private fun findBestAvailableKnownSsid(context: Context, wm: WifiManager): Pair<String, Int>? {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return null
        val known = PrefsManager(context).getKnownWifiSsids()
        if (known.isEmpty()) return null
        val knownLower = known.mapIndexed { idx, s -> s to idx }.toMap()
        return try {
            @Suppress("DEPRECATION")
            val results = wm.scanResults ?: return null
            results
                .asSequence()
                .mapNotNull { sr ->
                    @Suppress("DEPRECATION")
                    val ssid = sr.SSID?.trim().orEmpty()
                    if (ssid.isBlank() || !knownLower.containsKey(ssid)) null
                    else Triple(ssid, sr.level, knownLower[ssid] ?: 99)
                }
                .sortedWith(compareBy<Triple<String, Int, Int>> { it.third }.thenByDescending { it.second })
                .firstOrNull()
                ?.let { it.first to it.second }
        } catch (_: Exception) {
            null
        }
    }

    private fun notifyStatus(context: Context) {
        val listener = statusListener ?: return
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val enabled = wm?.isWifiEnabled == true
        val connected = if (enabled) getConnectedSsid(context) else null
        val best = if (enabled && connected == null && wm != null) findBestAvailableKnownSsid(context, wm)?.first else null
        listener.invoke(connected, best, enabled)
    }

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)
                    if (state == WifiManager.WIFI_STATE_ENABLED) {
                        Log.i(TAG, "Wi-Fi turned ON — forcing auto-join settings & immediate scan burst")
                        triggerScanBurst(context)
                    }
                    notifyStatus(context)
                }
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> {
                    scope.launch {
                        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return@launch
                        if (wm.isWifiEnabled && getConnectedSsid(context) == null) {
                            val best = findBestAvailableKnownSsid(context, wm)
                            // No reconnect() here: Android runs its own network selection on
                            // every scan result, and reconnect() forces another scan, which
                            // looped scan -> reconnect -> scan and broke DHCP mid-join.
                            if (best != null) {
                                Log.i(TAG, "Scan available: saved Wi-Fi '${best.first}' seen (${best.second} dBm)")
                            }
                        }
                        notifyStatus(context)
                    }
                }
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                    recordCurrentWifiIfConnected(context)
                    notifyStatus(context)
                }
                Intent.ACTION_SCREEN_ON -> {
                    scope.launch { runCheckCycle(context.applicationContext) }
                }
            }
        }
    }
}
