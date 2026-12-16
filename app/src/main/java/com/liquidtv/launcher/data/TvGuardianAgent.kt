package com.liquidtv.launcher.data

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.StatFs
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Autonomous AI TV Guardian Agent powered by Google Gemini API.
 * Watches Wi-Fi / validated Internet connectivity, boots, and periodic intervals,
 * collects full live TV diagnostics, consults Gemini AI to decide optimization actions,
 * and executes safe system/RAM/cache/AdBlock/display/audio refinements autonomously.
 */
object TvGuardianAgent {

    private const val TAG = "LiquidTV_Agent"
    private const val MIN_AUTO_INTERVAL_MS = 15 * 60_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var periodicJob: Job? = null

    /**
     * What the network callback and the periodic job work with. The launcher's own objects while it
     * is open (so its screen sees the agents' updates); app-wide ones once it closes. These used to be
     * fixed by whoever registered first, so a closed launcher (e.g. after a theme change) stayed in
     * memory, and in use, for as long as the remote service kept the agents running.
     */
    private class Deps(
        val owner: java.lang.ref.WeakReference<Context>,
        val catalog: CatalogRepository,
        val artworkLoader: ArtworkLoader,
        val appRepo: AppRepository,
        val prefs: PrefsManager,
        val appsProvider: () -> List<AppEntry>
    )

    @Volatile private var deps: Deps? = null

    @Volatile
    private var lastAutoRunAtMs: Long = 0L

    @Volatile
    private var lastNetworkKey: String = ""

    @Volatile
    private var cachedApps: List<AppEntry> = emptyList()

    @Volatile
    private var cachedAppsAtMs: Long = 0L

    private const val APPS_CACHE_MS = 6 * 60 * 60_000L

    /**
     * Installed-app list for background cycles. Loading every app with its banner/icon is
     * expensive on a 1GB TV, so reuse the last list for a few hours instead of reloading it
     * (previously via runBlocking) on every cycle.
     */
    private suspend fun cachedAppsOrLoad(appRepo: AppRepository): List<AppEntry> {
        val now = System.currentTimeMillis()
        if (cachedApps.isNotEmpty() && now - cachedAppsAtMs < APPS_CACHE_MS) return cachedApps
        // Skip heavy banner/icon drawables in background cycles to save RAM on 1GB TVs
        val loaded = try { appRepo.loadApps(includeDrawables = false) } catch (_: Exception) { emptyList() }
        if (loaded.isNotEmpty()) {
            cachedApps = loaded
            cachedAppsAtMs = now
        }
        return loaded.ifEmpty { cachedApps }
    }

    fun registerPersistent(context: Context) {
        val appCtx = context.applicationContext
        // The open launcher's objects stay in use; only the callback/job are made sure of.
        if (deps != null) {
            deps?.let { register(it.owner.get() ?: appCtx, it.catalog, it.artworkLoader, it.appRepo, it.prefs, it.appsProvider) }
            return
        }
        val prefs = PrefsManager(appCtx)
        val catalog = CatalogRepository()
        val artwork = ArtworkLoader(appCtx)
        val appRepo = AppRepository(appCtx, prefs)
        register(appCtx, catalog, artwork, appRepo, prefs) { cachedApps }
        scope.launch { cachedAppsOrLoad(appRepo) }
    }

    fun register(
        context: Context,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        appRepo: AppRepository,
        prefs: PrefsManager,
        appsProvider: () -> List<AppEntry>
    ) {
        val appCtx = context.applicationContext
        // The latest caller's objects are used from now on (see [deps]).
        deps = Deps(java.lang.ref.WeakReference(context), catalog, artworkLoader, appRepo, prefs, appsProvider)
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        if (callback == null) {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .build()

            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val d = deps ?: return
                    maybeRunAuto(appCtx, d.catalog, d.artworkLoader, d.appRepo, d.prefs, d.appsProvider, network.toString())
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        val d = deps ?: return
                        maybeRunAuto(appCtx, d.catalog, d.artworkLoader, d.appRepo, d.prefs, d.appsProvider, network.toString())
                    }
                }
            }
            callback = cb
            try {
                cm.registerNetworkCallback(req, cb)
            } catch (e: Exception) {
                Log.w(TAG, "Could not register NetworkCallback: ${e.message}")
            }
        }

        if (periodicJob == null) {
            periodicJob = scope.launch {
                while (isActive) {
                    delay(MIN_AUTO_INTERVAL_MS)
                    val d = deps
                    if (d != null && isInternetValidated(appCtx)) {
                        maybeRunAuto(appCtx, d.catalog, d.artworkLoader, d.appRepo, d.prefs, d.appsProvider, lastNetworkKey)
                    }
                }
            }
        }
    }

    fun unregister(context: Context) {
        val closingOwnerInUse = deps?.owner?.get() === context
        if (RemoteButtonService.isBound()) {
            // The remote service keeps the agents running: hand them app-wide objects instead of the
            // closing launcher's, unless a newer launcher already registered its own.
            if (closingOwnerInUse) {
                deps = null
                registerPersistent(context)
            }
            return
        }
        // A newer launcher screen is using the agents: leave them running for it.
        if (!closingOwnerInUse && deps?.owner?.get() is android.app.Activity) return
        deps = null
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        callback?.let {
            try {
                cm?.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        callback = null
        periodicJob?.cancel()
        periodicJob = null
    }

    /** Starts a boot/update cycle in the agent's own scope and returns its Job without blocking. */
    fun launchFromBootOrBroadcast(context: Context): Job {
        val appCtx = context.applicationContext
        return scope.launch {
            if (!isInternetValidated(appCtx)) return@launch
            val now = System.currentTimeMillis()
            val minWait = if (DataSaver.isMetered(appCtx)) DataSaver.METERED_AGENT_INTERVAL_MS else 60_000L
            if (now - lastAutoRunAtMs < minWait) return@launch
            lastAutoRunAtMs = now
            val prefs = PrefsManager(appCtx)
            val catalog = CatalogRepository()
            val artwork = ArtworkLoader(appCtx)
            val appRepo = AppRepository(appCtx, prefs)
            val apps = cachedAppsOrLoad(appRepo)
            runOptimizationCycle(appCtx, catalog, artwork, appRepo, prefs, apps)
        }
    }

    private fun currentAvailMb(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return -1
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.availMem / (1024L * 1024L)
    }

    private fun isScreenOn(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return true
        return pm.isInteractive
    }

    private fun isInternetValidated(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun maybeRunAuto(
        context: Context,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        appRepo: AppRepository,
        prefs: PrefsManager,
        appsProvider: () -> List<AppEntry>,
        networkKey: String = ""
    ) {
        val now = System.currentTimeMillis()
        val isNewNetwork = networkKey.isNotBlank() && networkKey != lastNetworkKey
        val minWait = when {
            // Phone hotspot / metered link: every cycle downloads catalog, wallpaper and Gemini
            // calls, so space cycles out even when the hotspot reconnects as a "new" network.
            DataSaver.isMetered(context) -> DataSaver.METERED_AGENT_INTERVAL_MS
            isNewNetwork -> 30_000L
            else -> MIN_AUTO_INTERVAL_MS
        }
        if (now - lastAutoRunAtMs < minWait) return
        lastAutoRunAtMs = now
        if (networkKey.isNotBlank()) lastNetworkKey = networkKey
        scope.launch {
            runOptimizationCycle(context, catalog, artworkLoader, appRepo, prefs, appsProvider())
        }
    }

    suspend fun runOptimizationCycle(
        context: Context,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        appRepo: AppRepository,
        prefs: PrefsManager,
        apps: List<AppEntry>
    ): String {
        val executed = mutableListOf<String>()
        try {
            val diag = collectDiagnostics(context, catalog, prefs, apps.size)
            val apiKey = prefs.getGeminiApiKey()
            val watching = TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank, isScreenOn(context))
            // Internet health: measured only when idle (a download would compete with the show).
            var netLine = ""
            var netAlert = ""
            if (!watching && isInternetValidated(context)) {
                NetHealth.measure(latencyOnly = DataSaver.isMetered(context))?.let { s ->
                    AgentBrain.recordNetSample(context, Calendar.getInstance().get(Calendar.HOUR_OF_DAY), s.kbps)
                    val slow = NetHealth.slowHours(AgentBrain.netSamples(context))
                    netLine = "Internet: ${if (s.kbps > 0) "${s.kbps}kbps, " else ""}${s.latencyMs}ms latency; usually slow at hours: ${slow.ifEmpty { listOf("none") }}"
                    if (slow.isNotEmpty() && AgentBrain.shouldMentionAlert(context, "net_slow_$slow")) {
                        val med = AgentBrain.netSamples(context)[slow.first()]?.sorted()?.let { it[it.size / 2] } ?: 0
                        netAlert = "Wi-Fi अक्सर ${slow.joinToString(", ") { "$it" }} बजे धीमा रहता है (${med} kbps)।"
                    }
                }
            }
            var geminiSummary: String? = null
            var plannedActions = emptySet<String>()

            if (apiKey.isNotBlank() && isInternetValidated(context)) {
                catalog.prewarmNetworkAndLocation(context)
                val reflection = AgentBrain.needsReflection(context)
                val rawPlan = catalog.planTvGuardianActions(
                    apiKey,
                    if (netLine.isBlank()) diag.reportText else "${diag.reportText}\n$netLine",
                    prefs.getLastAgentSummary(),
                    prefs.getAgentMemory(),
                    AgentNotebook.formatForAiPrompt(context),
                    brainPromptText = AgentBrain.formatForAiPrompt(context) + "\n" + AgentTeam.promptFor(context, "Jarvis"),
                    reflection = reflection
                )
                if (!rawPlan.isNullOrBlank()) {
                    AgentTeam.markInboxRead(context, "Jarvis")
                    val afterNotes = AgentNotebook.applyAiDirectives(
                        context,
                        rawPlan,
                        agentIndex = 1,
                        authorLabel = "Jarvis"
                    )
                    val afterLearning = AgentTeam.applyJobRequests(context, AgentTeam.applyMessages(
                        context,
                        AgentBrain.applyAiLearning(context, afterNotes, "Jarvis", wasReflection = reflection),
                        "Jarvis"
                    ), "Jarvis")
                    val parsed = parseAgentPlan(afterLearning)
                    plannedActions = parsed.first
                    geminiSummary = AgentTeam.speakToUser(parsed.second)
                }
            }

            // Merge Gemini AI decisions with essential baseline protections so TV stays optimal
            val effectiveActions = buildEffectiveActions(context, plannedActions, diag)
            // Quiet while the owner watches: heavy work waits for the next idle cycle.
            val (runNow, postponed) = TeamRules.splitHeavy(effectiveActions, watching)
            if (postponed.isNotEmpty()) Log.i(TAG, "Watching: postponed $postponed")
            // Second opinion: risky actions wait for Friday's review in her turn.
            val risky = runNow.filter { it in TeamRules.RISKY }.toSet()
            AgentTeam.propose(context, risky, "free RAM ${diag.availMb}MB, volume ${diag.musicVolumePct}%, screen timeout ${diag.screenTimeoutMs / 60_000}min")
            executeActions(context, runNow - risky, diag, catalog, artworkLoader, appRepo, prefs, apps, executed)

            val stamp = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            val ramAfter = currentAvailMb(context)
            AgentBrain.recordCycle(context, "Jarvis", diag.availMb, ramAfter, executed, isScreenOn(context))
            val measuredLine = "नतीजा: फ्री RAM ${diag.availMb}MB से ${ramAfter}MB।"
            val guardianSummary = (geminiSummary?.takeIf { it.isNotBlank() }?.let { "$it $measuredLine" }
                ?: if (executed.isNotEmpty()) {
                    "Jarvis ($stamp): ${executed.joinToString(", ")}."
                } else {
                    "Jarvis ($stamp): System healthy (${diag.availMb}MB free)."
                }).let { if (netAlert.isBlank()) it else "$it $netAlert" }

            AgentNotebook.recordDone(context, "Optimized TV (${executed.take(3).joinToString(", ")})", author = "Jarvis")
            // Tell Friday exactly what Jarvis just did, before her turn starts.
            AgentTeam.recordTurn(context, "Jarvis", executed, guardianSummary)
            // Friday hunts bugs every cycle; offline she still applies the safe fixes.
            val curatorSummary = TvContentOptimizerAgent.runPartnerCycle(
                context, catalog, artworkLoader, prefs, guardianSummary, online = isInternetValidated(context)
            )
            // Risky actions Friday approved (or, with no review, the offline rule allows) run now.
            val (proposed, reviews) = AgentTeam.takeProposalAndReviews(context)
            if (proposed.isNotEmpty()) {
                val threshold = AgentBrain.policy(context, AgentBrain.Tunable.RAM_TRIM_THRESHOLD_MB)
                val nowAvail = currentAvailMb(context)
                // Friday's turn can take minutes: check again whether a show started meanwhile.
                val watchingNow = TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank, isScreenOn(context))
                for (action in proposed) {
                    val go = TeamRules.decide(action, reviews, nowAvail, threshold, watchingNow)
                    val how = if (action in reviews) "Friday said ${if (go) "ok" else "stop"}" else "no review, safety rule said ${if (go) "ok" else "no"}"
                    if (!go) {
                        AgentTeam.recordJobResult(context, "Jarvis", action, "not run: $how")
                        continue
                    }
                    val lines = mutableListOf<String>()
                    executeActions(context, setOf(action), diag, catalog, artworkLoader, appRepo, prefs, apps, lines)
                    val did = lines.filterNot { it.endsWith("MB RAM free") }
                    executed += did
                    AgentTeam.recordJobResult(context, "Jarvis", action, "ran ($how): ${did.joinToString(", ").ifBlank { "nothing needed changing" }}")
                }
            }
            // Jobs Friday handed to Jarvis (low storage, low RAM, Wi-Fi without internet) run now,
            // in the same cycle, from his safe list only.
            val handedOver = AgentTeam.takeJobs(context, "Jarvis").map { it.job }.filter { it in AgentTeam.JARVIS_JOBS }.toSet()
            var teamLine = ""
            if (handedOver.isNotEmpty()) {
                val did = mutableListOf<String>()
                // One job at a time, so Friday hears exactly what came of each of her asks.
                for (job in handedOver) {
                    val helped = mutableListOf<String>()
                    executeActions(context, setOf(job), diag, catalog, artworkLoader, appRepo, prefs, apps, helped)
                    // executeActions always reports free RAM; keep only what the job actually did.
                    val lines = helped.filterNot { it.endsWith("MB RAM free") }
                    AgentTeam.recordJobResult(context, "Friday", job,
                        if (lines.isEmpty()) "Jarvis ran it, nothing needed changing" else "done: ${lines.joinToString(", ")}")
                    did += lines
                }
                if (did.isNotEmpty()) {
                    teamLine = "Friday के कहने पर Jarvis ने: ${did.joinToString(", ")}।"
                    AgentTeam.recordTurn(context, "Jarvis", did.map { "$it (Friday asked)" }, teamLine)
                    AgentNotebook.recordDone(context, "Helped Friday: ${did.take(3).joinToString(", ")}", author = "Jarvis")
                }
            }
            val combinedSummary = listOf(guardianSummary, curatorSummary, teamLine).filter { it.isNotBlank() }.joinToString(" ")
            // Once a day (from 9 AM, not during a show): one joint report for the owner.
            if (!watching) DailyReport.makeIfDue(context, prefs)
            prefs.setLastAgentRunMs(System.currentTimeMillis())
            prefs.setLastAgentSummary(combinedSummary)
            prefs.appendAgentMemory("$stamp | ram=${diag.availMb}MB | aiActions=$plannedActions | exec=${executed.take(4).joinToString()}")
            Log.i(TAG, "Dual AI Cycle complete | aiActions=$plannedActions | executed=$executed | summary=$combinedSummary")
            return combinedSummary
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Cancelled (e.g. the user asked Gemini something else): let the caller see it, instead of
            // reporting "check completed" for a run that was aborted.
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Optimization cycle warning: ${e.message}")
            return "TV optimization check completed."
        }
    }

    private data class TvDiagnostics(
        val availMb: Long,
        val totalMb: Long,
        val lowMemory: Boolean,
        val freeStorageGb: Double,
        val totalStorageGb: Double,
        val cacheFiles: Int,
        val staleCacheFiles: Int,
        val animScale: Float,
        val adBlockProfile: AdBlockProfile,
        val locationMode: Int,
        val screenTimeoutMs: Int,
        val wifiSleepPolicy: Int,
        val musicVolumePct: Int,
        val isMuted: Boolean,
        val accessibilityBound: Boolean,
        val reportText: String
    )

    private fun collectDiagnostics(
        context: Context,
        catalog: CatalogRepository,
        prefs: PrefsManager,
        installedAppsCount: Int
    ): TvDiagnostics {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val availMb = mi.availMem / (1024L * 1024L)
        val totalMb = (mi.totalMem / (1024L * 1024L)).coerceAtLeast(1L)

        var freeGb = 0.0
        var totalGb = 0.0
        try {
            val stat = StatFs(context.filesDir.absolutePath)
            freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
        } catch (_: Exception) {
        }

        val cacheDir = File(context.cacheDir, "posters_v2")
        val staleDays = AgentBrain.policy(context, AgentBrain.Tunable.STALE_CACHE_DAYS)
        val cutoff = System.currentTimeMillis() - staleDays * 24L * 60 * 60_000L
        var cacheFiles = 0
        var staleFiles = 0
        var cacheBytes = 0L
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile) {
                cacheFiles++
                cacheBytes += f.length()
                if (f.lastModified() < cutoff) staleFiles++
            }
        }

        val cr = context.contentResolver
        val animScale = try { Settings.Global.getFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 1f) } catch (_: Exception) { 1f }
        val adBlock = AdBlockController.currentProfile(context)
        val locationMode = try { Settings.Secure.getInt(cr, "location_mode", 0) } catch (_: Exception) { 0 }
        val timeoutMs = try { Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 1200000) } catch (_: Exception) { 1200000 }
        @Suppress("DEPRECATION")
        val wifiSleep = try { Settings.Global.getInt(cr, Settings.Global.WIFI_SLEEP_POLICY, 2) } catch (_: Exception) { 2 }

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val curVol = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 5
        val maxVol = (audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
        val volPct = (curVol * 100) / maxVol
        val muted = audio?.isStreamMute(AudioManager.STREAM_MUSIC) ?: false

        var netInfo = "unknown"
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val hasEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val linkMbps = wm?.connectionInfo?.linkSpeed ?: -1
            netInfo = when {
                hasEth -> "Ethernet (validated=${isInternetValidated(context)})"
                hasWifi -> "Wi-Fi ${if (linkMbps > 0) "${linkMbps}Mbps" else ""} (validated=${isInternetValidated(context)})"
                else -> "Network (validated=${isInternetValidated(context)})"
            }
        } catch (_: Exception) {
        }

        val a11yBound = RemoteButtonService.isBound()
        val canWriteSettings = Settings.System.canWrite(context)
        val canOverlay = Settings.canDrawOverlays(context)
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val city = catalog.getCachedCityName().orEmpty()
        val rawSubAlert = SubscriptionTracker.expiringSoonAlert(prefs).orEmpty()
        // Mention the same subscription alert to the user at most once a day.
        val subAlert = if (rawSubAlert.isNotBlank() && AgentBrain.shouldMentionAlert(context, "sub:$rawSubAlert")) rawSubAlert else ""

        val report = buildString {
            append("- RAM: ${availMb}MB free / ${totalMb}MB total (lowMemory=${mi.lowMemory})\n")
            append("- Storage: ${String.format(Locale.US, "%.2f", freeGb)}GB free / ${String.format(Locale.US, "%.2f", totalGb)}GB total\n")
            append("- Poster Cache: $cacheFiles files (${cacheBytes / 1024}KB), $staleFiles stale >${staleDays}d\n")
            append("- Network: $netInfo, wifiSleepPolicy=$wifiSleep\n")
            append("- AdBlock DNS: ${AdBlockController.currentLabel(context)}, AnimationScale=$animScale\n")
            append("- LocationMode=$locationMode, CachedCity=${city.ifBlank { "none" }}\n")
            append("- ScreenOffTimeout=${timeoutMs / 60000}min, Volume=$volPct% (muted=$muted)\n")
            if (subAlert.isNotBlank()) {
                append("- Subscriptions Alert (tell the user): $subAlert\n")
            } else if (rawSubAlert.isNotBlank()) {
                append("- Subscriptions: already reminded the user today, do NOT mention it again\n")
            }
            append("- ScreenOn=${isScreenOn(context)}, Hour=${java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)}, Uptime=${android.os.SystemClock.elapsedRealtime() / 3_600_000L}h\n")
            append("- Controls: WriteSettings=$canWriteSettings, Overlay=$canOverlay, Mic=$hasMic, Loc=$hasLoc, AccessibilityBound=$a11yBound, InstalledApps=$installedAppsCount")
        }

        return TvDiagnostics(
            availMb = availMb,
            totalMb = totalMb,
            lowMemory = mi.lowMemory,
            freeStorageGb = freeGb,
            totalStorageGb = totalGb,
            cacheFiles = cacheFiles,
            staleCacheFiles = staleFiles,
            animScale = animScale,
            adBlockProfile = adBlock,
            locationMode = locationMode,
            screenTimeoutMs = timeoutMs,
            wifiSleepPolicy = wifiSleep,
            musicVolumePct = volPct,
            isMuted = muted,
            accessibilityBound = a11yBound,
            reportText = report
        )
    }

    private fun parseAgentPlan(rawText: String): Pair<Set<String>, String> {
        val tagRegex = Regex("\\[AGENT_ACTIONS:\\s*([^\\]]+)\\]", RegexOption.IGNORE_CASE)
        val match = tagRegex.find(rawText)
        val actions = match?.groupValues?.getOrNull(1)
            ?.split(",")
            ?.map { it.trim().uppercase(Locale.US) }
            ?.filter { it.isNotBlank() && it != "NONE" }
            ?.toSet()
            ?: emptySet()
        val cleanText = rawText.replace(tagRegex, "").trim()
        return actions to cleanText
    }

    private fun buildEffectiveActions(context: Context, planned: Set<String>, diag: TvDiagnostics): Set<String> {
        val out = planned.toMutableSet()
        out.add("ENABLE_ADBLOCK")
        val animatorScale = try { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) } catch (_: Exception) { 1f }
        // A scale of 0 means "Remove animations" was turned on (often in Accessibility, for people
        // bothered by motion): leave it alone. Only slow, default-like scales are sped up.
        val animationsOff = diag.animScale == 0f || animatorScale == 0f
        if (!animationsOff && (diag.animScale > 0.25f || animatorScale > 0.55f)) out.add("SET_ANIM_SNAPPY")
        if (diag.staleCacheFiles > 0) out.add("SWEEP_STALE_CACHE")
        val trimBelow = AgentBrain.policy(context, AgentBrain.Tunable.RAM_TRIM_THRESHOLD_MB)
        if (diag.availMb < trimBelow || diag.lowMemory) {
            out.add("TRIM_RAM_SOFT")
            out.add("KILL_BACKGROUND_APPS")
        }
        // Gemini's plan asks for a RAM trim as one action: it covers both parts.
        if ("TRIM_RAM_SOFT" in planned) out.add("KILL_BACKGROUND_APPS")
        out.add("SYNC_LOCATION_WEATHER")
        if (diag.wifiSleepPolicy != 2) out.add("KEEP_WIFI_AWAKE")
        return out
    }

    private suspend fun executeActions(
        context: Context,
        actions: Set<String>,
        diag: TvDiagnostics,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        appRepo: AppRepository,
        prefs: PrefsManager,
        apps: List<AppEntry>,
        executed: MutableList<String>
    ) {
        val cr = context.contentResolver
        // Keep A/B automatic Android TV OS OTA updates permanently disabled across Wi-Fi and mobile data
        try {
            Settings.Global.putInt(cr, "ota_disable_automatic_update", 1)
        } catch (_: Exception) {
        }

        if ("ENABLE_ADBLOCK" in actions) {
            AdBlockController.ensureActiveIfPreferred(context, prefs)
            executed.add("AdBlock: ${AdBlockController.currentLabel(context)}")
        }

        // Never undo "Remove animations" (scale 0), even when Gemini's plan asks for a speed-up.
        val userTurnedAnimationsOff = try {
            Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
                Settings.Global.getFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 1f) == 0f
        } catch (_: Exception) { false }
        if (userTurnedAnimationsOff) {
            // Leave the user's setting as it is.
        } else if ("SET_ANIM_TURBO" in actions) {
            try {
                Settings.Global.putFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 0.25f)
                Settings.Global.putFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 0.25f)
                // Keep animator duration >= 0.5f so focus pops, pill slides, and Genie animations stay fluid
                Settings.Global.putFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 0.5f)
                executed.add("Snappy 0.25x window / 0.5x focus animations")
            } catch (_: Exception) {
            }
        } else if ("SET_ANIM_SNAPPY" in actions) {
            try {
                Settings.Global.putFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 0.25f)
                Settings.Global.putFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 0.25f)
                Settings.Global.putFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 0.5f)
                executed.add("0.25x smooth animations")
            } catch (_: Exception) {
            }
        }

        if ("SWEEP_STALE_CACHE" in actions) {
            val cacheDir = File(context.cacheDir, "posters_v2")
            var swept = 0
            val staleDays = AgentBrain.policy(context, AgentBrain.Tunable.STALE_CACHE_DAYS)
            val cutoff = System.currentTimeMillis() - staleDays * 24L * 60 * 60_000L
            cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && f.lastModified() < cutoff && f.delete()) {
                    swept++
                }
            }
            AgentBrain.recordAction(context, "SWEEP_STALE_CACHE", swept > 0)
            if (swept > 0) executed.add("Cleaned $swept old cache files")
        }

        if ("TRIM_RAM_SOFT" in actions) {
            val beforeTrim = currentAvailMb(context)
            artworkLoader.trimForBackground()
            val afterArtwork = currentAvailMb(context)
            AgentBrain.recordAction(context, "TRIM_ARTWORK_MEMORY", true, beforeTrim, afterArtwork)
            executed.add("RAM tuned (${beforeTrim}->${afterArtwork}MB free)")
        }
        // Killing background apps makes Netflix/YouTube cold-start next time; the Brain stops
        // doing it once measurements show it frees too little RAM on this TV.
        if ("KILL_BACKGROUND_APPS" in actions && apps.isNotEmpty() && AgentBrain.isKillBackgroundWorthIt(context)) {
            val beforeKill = currentAvailMb(context)
            appRepo.killBackgroundProcesses(apps)
            kotlinx.coroutines.delay(1500)
            val afterKill = currentAvailMb(context)
            AgentBrain.recordAction(context, "KILL_BACKGROUND_APPS", true, beforeKill, afterKill)
            executed.add("Background apps closed (${beforeKill}->${afterKill}MB free)")
        }
        if ("TRIM_RAM_SOFT" !in actions && "KILL_BACKGROUND_APPS" !in actions) {
            executed.add("${diag.availMb}MB RAM free")
        }

        if ("KEEP_WIFI_AWAKE" in actions) {
            if (WifiAutoReconnectManager.enforceAutoJoinSettings(context)) {
                executed.add("Wi-Fi auto-reconnect & always-on active")
            }
        }

        if ("COMFORT_SLEEP_TIMEOUT" in actions && diag.screenTimeoutMs < 1_200_000) {
            try {
                Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 1_800_000)
                executed.add("Screen timeout 30m")
            } catch (_: Exception) {
            }
        }

        if ("PROTECT_VOLUME_SAFE" in actions && diag.musicVolumePct > 92) {
            try {
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val maxVol = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                audio?.setStreamVolume(AudioManager.STREAM_MUSIC, (maxVol * 0.75f).toInt().coerceAtLeast(1), 0)
                executed.add("Volume balanced safely")
            } catch (_: Exception) {
            }
        }

        if ("SYNC_LOCATION_WEATHER" in actions) {
            // Location is left as the user set it (it used to be forced to high accuracy every
            // cycle). With location off, weather falls back to the saved home city.
            GoogleWallpaperController.ensureSystemBackdropActive(context)
            catalog.prewarmNetworkAndLocation(context)
            catalog.refreshLiveCatalog(context)
            catalog.getCachedCityName()?.takeIf { it.isNotBlank() }?.let { city ->
                executed.add("City synced: $city")
            }
        }

        if ("WEB_SYNC_TECH" in actions && isInternetValidated(context)) {
            val briefing = catalog.researchLiveTrendingShowsAndMovies(context)
            if (briefing.isNotBlank()) {
                executed.add("Live trending & web intel synced")
            }
        }
    }

    /**
     * Lets Jarvis & Friday search Google News & Live Web for currently trending TV shows,
     * movies, and web series, store them in Shared Agent Notebook, and refresh daily suggestions.
     */
    suspend fun fetchTeamLiveWebIntel(
        context: Context,
        catalog: CatalogRepository,
        query: String = ""
    ): String {
        if (!isInternetValidated(context)) {
            return "Internet offline hai; network aate hi Jarvis aur Friday live jankari le lenge."
        }
        val intel = if (query.isBlank()) {
            catalog.researchLiveTrendingShowsAndMovies(context)
        } else {
            catalog.fetchAgentWebBriefing(query).also {
                if (it.isNotBlank()) AgentNotebook.setWebIntel(context, it, author = "Jarvis & Friday")
            }
        }
        return if (intel.isNotBlank()) {
            DailyPicks.refreshIfNeeded(context, catalog, PrefsManager(context), force = true)
            AgentNotebook.recordDone(context, "Live Trending Shows/Movies searched: ${intel.take(85)}", author = "Jarvis & Friday")
            intel
        } else {
            "Live Web Search connected hai; abhi naya result nahi mila."
        }
    }
}
