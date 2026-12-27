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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * First autonomous agent ('Jarvis'), the TV's guardian: on boot, on a new network and at regular
 * intervals he reads the TV's state and does safe upkeep by rule (memory, cache, Wi-Fi, ad-block,
 * animations). He asks Gemini only when that state is new to him, once a day to reflect, or when the
 * owner asks; then it is Friday's turn, and last come the jobs the two handed each other.
 */
object TvGuardianAgent {

    private const val TAG = "LiquidTV_Agent"
    private const val MIN_AUTO_INTERVAL_MS = 15 * 60_000L

    /** Allowance for timers that fire a moment early, so a 15-minute check isn't skipped to 30. */
    private const val TIMER_SLACK_MS = 30_000L

    /** After switching on, the home screen comes first; the agents look a minute and a half later. */
    private const val WAKE_CHECK_DELAY_MS = 90_000L
    /** The longest a check may keep a sleeping TV awake. */
    private const val STAY_AWAKE_MS = 3 * 60_000L

    /** One cycle at a time: two used to be able to mix up each other's proposals and jobs. */
    private val cycleLock = Mutex()
    /** Less than this is measuring noise, not freed memory. */
    private const val MIN_TRIM_GAIN_MB = 5

    @Volatile private var lastCycleEndMs = 0L
    @Volatile private var lastCycleSummary = ""

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var periodicJob: Job? = null
    private var wakeCheck: Job? = null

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
                    // Offline too, with the screen on: that is when the connection needs looking at.
                    if (d != null && (isInternetValidated(appCtx) || isScreenOn(appCtx))) {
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

    /** The TV was switched on or off: soon after it comes on, the agents look at it. */
    @Synchronized
    fun onScreen(context: Context, on: Boolean) {
        wakeCheck?.cancel()
        wakeCheck = null
        if (!on) return
        val appCtx = context.applicationContext
        wakeCheck = scope.launch {
            delay(WAKE_CHECK_DELAY_MS)
            // Wi-Fi can take a while to come back.
            for (i in 0 until 6) if (!isInternetValidated(appCtx)) delay(10_000L)
            val d = deps ?: return@launch
            if (isScreenOn(appCtx)) maybeRunAuto(appCtx, d.catalog, d.artworkLoader, d.appRepo, d.prefs, d.appsProvider, lastNetworkKey, TeamRules.WAKE_CHECK_GAP_MS)
        }
    }

    /** Keeps the TV from falling asleep in the middle of a check: one stood still for half an hour that way. */
    private fun stayAwake(context: Context): android.os.PowerManager.WakeLock? = try {
        (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)
            ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "LiquidTV:agents")
            ?.apply { setReferenceCounted(false); acquire(STAY_AWAKE_MS) }
    } catch (e: Exception) {
        Log.w(TAG, "Could not stay awake for the check: ${e.message}")
        null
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
        networkKey: String = "",
        gapMs: Long? = null
    ) {
        val now = System.currentTimeMillis()
        val isNewNetwork = networkKey.isNotBlank() && networkKey != lastNetworkKey
        val minWait = gapMs ?: when {
            // Phone hotspot / metered link: every cycle downloads catalog, wallpaper and Gemini
            // calls, so space cycles out even when the hotspot reconnects as a "new" network.
            DataSaver.isMetered(context) -> TeamRules.cycleIntervalMs(metered = true, screenOn = isScreenOn(context))
            isNewNetwork && isScreenOn(context) -> 30_000L
            else -> TeamRules.cycleIntervalMs(metered = false, screenOn = isScreenOn(context))
        }
        if (now - lastAutoRunAtMs < minWait - TIMER_SLACK_MS.coerceAtMost(minWait / 2) || cycleLock.isLocked) return
        lastAutoRunAtMs = now
        if (networkKey.isNotBlank()) lastNetworkKey = networkKey
        scope.launch {
            runOptimizationCycle(context, catalog, artworkLoader, appRepo, prefs, appsProvider().ifEmpty { cachedAppsOrLoad(appRepo) })
        }
    }

    /**
     * One full turn of both agents; returns what they have to say. [ownerAsked]: started by the owner
     * (voice or the notes sheet), so both think with Gemini and answer in full.
     */
    suspend fun runOptimizationCycle(
        context: Context,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        appRepo: AppRepository,
        prefs: PrefsManager,
        apps: List<AppEntry>,
        ownerAsked: Boolean = false
    ): String {
        val waited = cycleLock.isLocked
        return cycleLock.withLock {
            // The cycle this one waited for has just looked at everything: its answer is current.
            if (waited && System.currentTimeMillis() - lastCycleEndMs in 0..60_000L) return@withLock lastCycleSummary
            if (ownerAsked) lastAutoRunAtMs = System.currentTimeMillis()
            val awake = stayAwake(context)
            try {
                runCycle(context, catalog, artworkLoader, appRepo, prefs, apps, ownerAsked).also {
                    lastCycleSummary = it
                    lastCycleEndMs = System.currentTimeMillis()
                }
            } finally {
                AgentStore.flush()
                awake?.release()
            }
        }
    }

    private suspend fun runCycle(
        context: Context,
        catalog: CatalogRepository,
        artworkLoader: ArtworkLoader,
        appRepo: AppRepository,
        prefs: PrefsManager,
        apps: List<AppEntry>,
        ownerAsked: Boolean
    ): String = withContext(Dispatchers.IO) {
        val executed = mutableListOf<String>()
        try {
            TrustRecord.recountOnce(context)
            TrustRecord.add(context)
            // First a look at their own earlier changes: taken back if the TV got worse after them.
            SelfCheck.review(context).forEach { AgentNotebook.recordDone(context, it, author = "Jarvis") }
            val diag = collectDiagnostics(context, catalog, apps.size)
            val usedSinceYesterday = AgentBrain.recordStorage(context, (diag.freeStorageGb * 1024).toLong())
            val apiKey = prefs.getGeminiApiKey()
            val online = isInternetValidated(context)
            val metered = DataSaver.isMetered(context)
            val watching = TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank, isScreenOn(context))
            // Internet health: measured only when idle (a download would compete with the show), once an hour.
            var netLine = ""
            var netSample: NetHealth.Sample? = null
            if (!watching && online && AgentBrain.netCheckDue(context)) {
                NetHealth.measure(latencyOnly = metered)?.let { s ->
                    netSample = s
                    AgentBrain.recordNetSample(context, Calendar.getInstance().get(Calendar.HOUR_OF_DAY), s.kbps)
                    netLine = "\n- Internet now: ${if (s.kbps > 0) "${s.kbps}kbps, " else ""}${s.latencyMs}ms latency"
                }
            }
            val slowHours = NetHealth.slowHours(AgentBrain.netSamples(context))
            learnNormal(context, diag, watching, netSample, usedSinceYesterday)
            var geminiSummary: String? = null
            var plannedActions = emptySet<String>()

            // Ask Gemini only about a state that is new to Jarvis, for the daily reflection, or for the owner.
            val reflection = AgentBrain.needsReflection(context)
            val state = notableState(context, diag, slowHours)
            if (apiKey.isNotBlank() && online &&
                AgentBrain.shouldAskGemini(context, "Jarvis", state, ownerAsked, reflection, metered)
            ) {
                val rawPlan = catalog.planTvGuardianActions(
                    apiKey,
                    diag.reportText + netLine + "\n- Hours when the internet is usually slow: ${slowHours.ifEmpty { listOf("none") }.joinToString(", ")}" +
                        subscriptionLine(context, prefs, ownerAsked),
                    prefs.getLastAgentSummary(),
                    prefs.getAgentMemory(),
                    AgentNotebook.formatForAiPrompt(context),
                    brainPromptText = AgentBrain.formatForAiPrompt(context) + "\n" + AgentTeam.promptFor(context, "Jarvis"),
                    reflection = reflection
                )
                AgentBrain.recordGeminiCall(context, "Jarvis", state, answered = !rawPlan.isNullOrBlank())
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
            val effectiveActions = buildEffectiveActions(context, plannedActions, diag, ownerAsked)
            // Quiet while the owner watches: heavy work waits for the next idle cycle.
            val (runNow, postponed) = TeamRules.splitHeavy(effectiveActions, watching)
            if (postponed.isNotEmpty()) Log.i(TAG, "Watching: postponed $postponed")
            // Second opinion: risky actions wait for Friday's review in her turn.
            val risky = runNow.filter { it in TeamRules.RISKY }.toSet()
            AgentTeam.propose(context, risky, "free RAM ${diag.availMb}MB, volume ${diag.musicVolumePct}%, screen timeout ${diag.screenTimeoutMs / 60_000}min")
            executeActions(context, runNow - risky, diag, catalog, artworkLoader, appRepo, prefs, apps, executed)
            // What was already tried in this cycle, for the second look at its end.
            val ran = (runNow - risky).toMutableSet()

            val stamp = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            val guardianSummary = listOfNotNull(
                geminiSummary?.takeIf { it.isNotBlank() }
                    ?: "TV में अभी ${currentAvailMb(context)}MB memory और ${String.format(Locale.US, "%.1f", diag.freeStorageGb)}GB storage खाली है।",
                slowHoursLine(context, slowHours).takeIf { ownerAsked && it.isNotBlank() }
            ).joinToString(" ")
            // Tell Friday exactly what Jarvis just did, before her turn starts.
            AgentTeam.recordTurn(context, "Jarvis", executed, guardianSummary)
            // Friday hunts bugs every cycle; offline she still applies the safe fixes.
            val curatorSummary = TvContentOptimizerAgent.runPartnerCycle(
                context, catalog, prefs, guardianSummary, online = isInternetValidated(context), ownerAsked = ownerAsked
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
                    // Things the owner notices are theirs to allow, until they have said yes three times.
                    val topic = OWNERS_CALL[action]
                    if (topic != null) {
                        val needed = if (action == "PROTECT_VOLUME_SAFE") isTooLoud(context) else diag.screenTimeoutMs < 1_200_000
                        val next = Consent.next(context, topic)
                        if (!needed || next == Consent.Next.LEAVE) {
                            AgentTeam.recordJobResult(context, "Jarvis", action, if (needed) "not run: the owner said no to this" else "not needed")
                            continue
                        }
                        if (next == Consent.Next.ASK) {
                            askOwner(context, action, topic, diag) { scope.launch { executeActions(context, setOf(action), diag, catalog, artworkLoader, appRepo, prefs, apps, mutableListOf()) } }
                            AgentTeam.recordJobResult(context, "Jarvis", action, "the owner is being asked")
                            continue
                        }
                    }
                    val lines = mutableListOf<String>()
                    executeActions(context, setOf(action), diag, catalog, artworkLoader, appRepo, prefs, apps, lines)
                    ran += action
                    val did = TeamRules.realWork(lines)
                    executed += did
                    AgentTeam.recordJobResult(context, "Jarvis", action, "ran ($how): ${did.joinToString(", ").ifBlank { "nothing needed changing" }}")
                }
            }
            // Jobs Friday handed to Jarvis (low storage, low RAM, Wi-Fi without internet) run now,
            // in the same cycle, from his safe list only.
            val jobs = AgentTeam.takeJobs(context, "Jarvis").filter { it.job in AgentTeam.JARVIS_JOBS }
            val handedOver = jobs.map { it.job }.toSet()
            val helped = mutableListOf<String>()
            // One job at a time, so Friday hears exactly what came of each of her asks.
            for (job in handedOver) {
                if (job in TeamRules.HEAVY && TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank, isScreenOn(context))) {
                    AgentTeam.recordJobResult(context, "Friday", job, "not run: the owner is watching something")
                    continue
                }
                ran += job
                val lines = mutableListOf<String>()
                executeActions(context, setOf(job), diag, catalog, artworkLoader, appRepo, prefs, apps, lines)
                val did = TeamRules.realWork(lines)
                AgentTeam.recordJobResult(context, "Friday", job,
                    if (did.isEmpty()) "Jarvis ran it, nothing needed changing" else "done: ${did.joinToString(", ")}")
                helped += did
                // An experiment on something unusual; it can only be the cure when it changed something.
                jobs.filter { it.job == job }.forEach { j ->
                    Normal.Measure.values().firstOrNull { j.why.startsWith("${it.bugId}:") }?.let { Normal.tried(context, it, job, changed = did.isNotEmpty()) }
                }
            }
            if (helped.isNotEmpty()) {
                AgentTeam.recordTurn(context, "Jarvis", helped.map { "$it (Friday asked)" }, "Did what Friday asked: ${helped.joinToString(", ")}")
                AgentNotebook.recordDone(context, "Helped Friday: ${helped.take(3).joinToString(", ")}", author = "Jarvis")
            }

            // Did it do any good? What is still wrong gets the next way of putting it right, now.
            if (!TeamRules.isWatching(com.liquidtv.launcher.MediaWatchService.playbackRank, isScreenOn(context))) {
                executed += secondLook(context, ran) { action ->
                    mutableListOf<String>().also { executeActions(context, setOf(action), diag, catalog, artworkLoader, appRepo, prefs, apps, it) }
                }
            }

            // Only what really changed goes into the notebook: a routine note per cycle used to push
            // the real ones out, and told the owner the TV was cleaned when nothing had been done.
            val real = TeamRules.realWork(executed)
            if (real.isNotEmpty()) AgentNotebook.recordDone(context, "Optimized TV (${real.take(4).joinToString(", ")})", author = "Jarvis")
            TrustRecord.add(context, TrustRecord.What.FIXED, (real + helped).size)
            // Measured once everything ran, including the approved actions and Friday's jobs.
            val ramAfter = currentAvailMb(context)
            AgentBrain.recordCycle(context, "Jarvis", diag.availMb, ramAfter, real + helped, isScreenOn(context))
            val measuredLine = if ((real + helped).any { "MB free)" in it } && ramAfter - diag.availMb >= 10)
                "खाली memory ${diag.availMb}MB से ${ramAfter}MB हो गई।" else ""
            val combinedSummary = listOf(guardianSummary, curatorSummary, measuredLine).filter { it.isNotBlank() }.joinToString(" ")
            // Once a day (from 9 AM, not during a show): one joint report for the owner.
            if (!watching) DailyReport.makeIfDue(context, prefs)
            prefs.setLastAgentRunMs(System.currentTimeMillis())
            prefs.setLastAgentSummary(combinedSummary)
            // The last five cycles in which something happened, not the last five quiet ones.
            if (geminiSummary != null || real.isNotEmpty()) {
                prefs.appendAgentMemory("$stamp | ram=${diag.availMb}MB | aiActions=$plannedActions | exec=${real.take(4).joinToString()}")
            }
            Log.i(TAG, "Cycle complete | state=[$state] askedGemini=${geminiSummary != null} | aiActions=$plannedActions | did=${real + helped} | $combinedSummary")
            combinedSummary
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Cancelled (e.g. the user asked Gemini something else): let the caller see it, instead of
            // reporting "check completed" for a run that was aborted.
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Optimization cycle warning: ${e.message}")
            "TV की जाँच पूरी नहीं हो पाई।"
        }
    }

    /** Approved by Friday, but only the owner can say whether they want them. */
    private val OWNERS_CALL = mapOf("PROTECT_VOLUME_SAFE" to Consent.Topic.LOWER_VOLUME, "COMFORT_SLEEP_TIMEOUT" to Consent.Topic.LONGER_SCREEN_TIME)

    private fun askOwner(context: Context, action: String, topic: Consent.Topic, diag: TvDiagnostics, onYes: () -> Unit) {
        val text = if (action == "PROTECT_VOLUME_SAFE") "आवाज़ ${diag.musicVolumePct}% पर है, जो speakers और कानों के लिए बहुत तेज़ है। 75% कर दें?"
            else "TV बिना बटन दबाए ${diag.screenTimeoutMs / 60_000} मिनट में बंद हो जाता है। इसे 30 मिनट कर दें?"
        val stillTrue = { action != "PROTECT_VOLUME_SAFE" || isTooLoud(context) }
        com.liquidtv.launcher.Notices.ask(context, topic, text, stillTrue = stillTrue, onYes = onYes)
    }

    /** The files the launcher can fetch again. The film lists and the wallpaper stay: without them the home screen comes up empty. */
    private fun ownCacheFiles(context: Context) = context.cacheDir.walkBottomUp()
        .filter { it.isFile && !it.name.startsWith("discover_") && !it.name.startsWith("google_tv_backdrop") }.toList()

    /**
     * Every poster has to come down again afterwards, so at most once a day, only where it gives a
     * useful amount back, and not once it has failed three times: on a TV that is simply full this
     * used to empty the poster cache at every check, for nothing.
     */
    private fun mayClearOwnCache(context: Context): Boolean {
        val key = "STORAGE:CLEAR_OWN_CACHE"
        return AgentBrain.recentRuns(context, key, 24 * 3600_000L) == 0 && AgentBrain.failsInARow(context, key) < 3 &&
            ownCacheFiles(context).sumOf { it.length() } >= 15L * 1024 * 1024
    }

    /** How loud the TV is right now: the reading at the start of a check can be minutes old by the time it is acted on. */
    private fun isTooLoud(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return !audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max > 92
    }

    /** This check's readings go into what is normal for this TV; what ended is learned from. */
    private suspend fun learnNormal(context: Context, diag: TvDiagnostics, watching: Boolean, net: NetHealth.Sample?, usedSinceYesterday: Long?) {
        val now = System.currentTimeMillis()
        val r = mutableMapOf<Normal.Measure, Double>()
        // Memory and pace are compared like with like: the home screen, with nothing playing.
        if (!watching && isLauncherInFront(context)) {
            r[Normal.Measure.FREE_RAM] = diag.availMb.toDouble()
            r[Normal.Measure.LATENESS] = TvSenses.lateness()
        }
        net?.let { s ->
            r[Normal.Measure.LATENCY] = s.latencyMs.toDouble()
            if (s.kbps > 0) r[Normal.Measure.SPEED] = s.kbps.toDouble()
        }
        usedSinceYesterday?.let { r[Normal.Measure.STORAGE_USED] = it.toDouble() }
        if (isScreenOn(context)) r[Normal.Measure.APP_TROUBLE] = AppWatch.troubleSince(context, now - 24 * 3600_000L).toDouble()
        val step = Normal.observe(context, r, now) { TvSenses.recentChanges(context, now) }
        step.closed.forEach { o ->
            Log.i(TAG, "Back to normal: ${o.describe()}")
            Normal.lesson(o)?.let {
                AgentBrain.learn(context, it, "Friday")
                TrustRecord.add(context, TrustRecord.What.FIXED)
            }
        }
        step.open.forEach { Log.i(TAG, "Unusual (${it.seen}x): ${it.describe()}") }
    }

    /**
     * Memory, storage and internet looked at once more after the cycle's work. What is still short
     * gets its next way, one after the other, each judged by measuring again; only when none is left
     * is the owner told, with what they can do.
     */
    private suspend fun secondLook(context: Context, ran: Set<String>, act: suspend (String) -> List<String>): List<String> {
        val did = mutableListOf<String>()
        suspend fun reach(goal: String, ways: List<String>, reached: suspend () -> Boolean): Boolean {
            val left = TeamRules.possible(ways, TvSenses.canCloseApps) - ran
            val out = Ways.climb(left.map { n -> Ways.Way(n) { TeamRules.realWork(act(n)).joinToString(", ").ifBlank { null } } },
                failsInARow = { AgentBrain.failsInARow(context, "$goal:$it") },
                onResult = { n, ok -> AgentBrain.recordAction(context, "$goal:$n", ok) },
                reached = reached)
            did += out.did
            if (out.tried.isNotEmpty()) Log.i(TAG, "Second look, $goal: tried ${out.tried}, solved by ${out.solvedBy}")
            return out.solvedBy != null || reached()
        }
        val wantMb = AgentBrain.policy(context, AgentBrain.Tunable.RAM_TRIM_THRESHOLD_MB)
        if (isScreenOn(context) && !reach("RAM", listOf("TRIM_RAM_SOFT", "KILL_BACKGROUND_APPS", "DROP_OWN_CACHES")) { TvSenses.freeMemoryMb(context) >= wantMb }) {
            val mb = TvSenses.freeMemoryMb(context)
            // A little under the mark is this TV's everyday life; well under it is worth a word.
            if (mb < wantMb * 6 / 10) AppWatch.slowest(AppWatch.all(context), System.currentTimeMillis())?.let { (app, _) ->
                val name = AppWatch.label(context, app.pkg)
                com.liquidtv.launcher.Notices.tell(context, "ram", "TV की memory बहुत कम बची है। सबसे ज़्यादा असर $name का है, काम न हो तो उसे हटा दें।", com.liquidtv.launcher.Notices.Level.SOON)
            }
        }
        if (!reach("STORAGE", listOfNotNull("SWEEP_STALE_CACHE", "CLEAR_OWN_CACHE".takeIf { mayClearOwnCache(context) }, "FREE_APP_CACHES")) { TvSenses.freeStorageMb(context) >= BugHunter.LOW_STORAGE_MB }) {
            val big = TvSenses.biggestApps(context, 2).joinToString(", ") { "${it.first} (${it.second} MB)" }
            com.liquidtv.launcher.Notices.tell(context, "storage", "TV में सिर्फ़ ${TvSenses.freeStorageMb(context)} MB जगह बची है। जो app काम का न हो उसे हटा दें।${if (big.isBlank()) "" else " सबसे बड़े: $big।"}",
                com.liquidtv.launcher.Notices.Level.SOON, showMs = 14_000L)
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (isScreenOn(context) && cm?.activeNetwork != null && !reach("INTERNET", listOf("RECHECK_INTERNET", "KEEP_WIFI_AWAKE")) { TvSenses.isOnline(context) }) {
            com.liquidtv.launcher.Notices.tell(context, "offline", "Wi-Fi जुड़ा है पर internet नहीं आ रहा। Router को एक बार बंद करके चालू करें।", com.liquidtv.launcher.Notices.Level.SOON, showMs = 14_000L)
        }
        return did
    }

    /** What is worth a thought right now, by name; blank when all is well. */
    private fun notableState(context: Context, diag: TvDiagnostics, slowHours: List<Int>): String = buildList {
        if (diag.lowMemory || diag.availMb < AgentBrain.policy(context, AgentBrain.Tunable.RAM_TRIM_THRESHOLD_MB)) add("low_ram")
        if (diag.freeStorageGb * 1024 < BugHunter.LOW_STORAGE_MB || AgentBrain.storageDaysLeft(context, BugHunter.LOW_STORAGE_MB) != null) add("storage")
        if (slowHours.isNotEmpty()) add("slow_internet")
        if (diag.musicVolumePct > 92 && !diag.isMuted) add("loud")
        if (AgentTeam.hasMail(context, "Jarvis")) add("mail")
    }.joinToString("+")

    /** A plan's subscription reminder is only heard when the owner asked, so only then is it used up for the day. */
    private fun subscriptionLine(context: Context, prefs: PrefsManager, ownerAsked: Boolean): String {
        val alert = SubscriptionTracker.expiringSoonAlert(prefs).orEmpty()
        return when {
            alert.isBlank() -> ""
            ownerAsked && AgentBrain.shouldMentionAlert(context, "sub:$alert") -> "\n- Subscriptions Alert (tell the user): $alert"
            else -> "\n- Subscriptions: the owner sees the reminder in the daily report, do NOT mention it"
        }
    }

    private fun slowHoursLine(context: Context, slowHours: List<Int>): String {
        if (slowHours.isEmpty()) return ""
        val med = AgentBrain.netSamples(context)[slowHours.first()]?.sorted()?.let { it[it.size / 2] } ?: 0
        return "Internet अक्सर ${slowHours.joinToString(", ")} बजे धीमा रहता है ($med kbps)।"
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

        val cached = cachedPictures(context)
        val cacheFiles = cached.size
        val cacheBytes = cached.sumOf { it.length() }
        val staleFiles = stalePictures(context, (freeGb * 1024).toLong()).size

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
        val report = buildString {
            append("- RAM: ${availMb}MB free / ${totalMb}MB total (lowMemory=${mi.lowMemory})\n")
            append("- Storage: ${String.format(Locale.US, "%.2f", freeGb)}GB free / ${String.format(Locale.US, "%.2f", totalGb)}GB total\n")
            append("- Poster Cache: $cacheFiles files (${cacheBytes / 1024}KB), $staleFiles stale >${staleCacheDays(context, (freeGb * 1024).toLong())}d\n")
            append("- Network: $netInfo, wifiSleepPolicy=$wifiSleep\n")
            append("- AdBlock DNS: ${AdBlockController.currentLabel(context)}, AnimationScale=$animScale\n")
            append("- LocationMode=$locationMode, CachedCity=${city.ifBlank { "none" }}\n")
            append("- ScreenOffTimeout=${timeoutMs / 60000}min, Volume=$volPct% (muted=$muted)\n")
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

    /** Posters older than this go. When storage runs short, a day is long enough: they can be loaded again. */
    private fun staleCacheDays(context: Context, freeMb: Long): Int =
        if (freeMb < BugHunter.LOW_STORAGE_MB || AgentBrain.storageDaysLeft(context, BugHunter.LOW_STORAGE_MB) != null) 1
        else AgentBrain.policy(context, AgentBrain.Tunable.STALE_CACHE_DAYS)

    private const val POSTERS = "posters_v2"
    private const val LOGOS = "live_logos"

    /** Posters and channel logos saved on the TV. */
    private fun cachedPictures(context: Context, folders: List<String> = listOf(POSTERS, LOGOS)): List<File> =
        folders.flatMap { File(context.cacheDir, it).listFiles().orEmpty().toList() }.filter { it.isFile }

    /** The ones old enough to go. A channel's logo hardly ever changes, so it stays a month unless storage is short. */
    private fun stalePictures(context: Context, freeMb: Long): List<File> {
        val days = staleCacheDays(context, freeMb)
        fun olderThan(d: Int) = System.currentTimeMillis() - d * 24L * 60 * 60_000L
        return cachedPictures(context, listOf(POSTERS)).filter { it.lastModified() < olderThan(days) } +
            cachedPictures(context, listOf(LOGOS)).filter { it.lastModified() < olderThan(if (days <= 1) days else maxOf(days, 30)) }
    }

    /** The launcher is on screen: its posters are in use, so emptying their cache only makes them reload. */
    private fun isLauncherInFront(context: Context): Boolean =
        isScreenOn(context) && com.liquidtv.launcher.AutoPictureMode.screenApp.let { it == null || it == context.packageName }

    private fun parseAgentPlan(rawText: String): Pair<Set<String>, String> {
        val tagRegex = Regex("\\[AGENT_ACTIONS:\\s*([^\\]]+)\\]", RegexOption.IGNORE_CASE)
        val match = tagRegex.find(rawText)
        // Only what its instructions offer: a web page quoted in the answer can't have Jarvis empty the cache.
        val actions = TeamRules.plannedActions(match?.groupValues?.getOrNull(1).orEmpty())
        val cleanText = rawText.replace(tagRegex, "").trim()
        return actions to cleanText
    }

    private fun buildEffectiveActions(context: Context, planned: Set<String>, diag: TvDiagnostics, ownerAsked: Boolean): Set<String> {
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
        if (!TvSenses.canCloseApps) out.remove("KILL_BACKGROUND_APPS")
        // City and weather are for a screen someone may look at.
        if (isScreenOn(context) || ownerAsked) out.add("SYNC_LOCATION_WEATHER")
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
            val before = AdBlockController.currentProfile(context)
            AdBlockController.ensureActiveIfPreferred(context, prefs)
            val label = AdBlockController.currentLabel(context)
            executed.add(if (AdBlockController.currentProfile(context) != before) "AdBlock turned back on: $label" else "AdBlock: $label")
        }

        // Never undo "Remove animations" (scale 0), even when Gemini's plan asks for a speed-up.
        val userTurnedAnimationsOff = try {
            Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
                Settings.Global.getFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 1f) == 0f
        } catch (_: Exception) { false }
        if (userTurnedAnimationsOff) {
            // Leave the user's setting as it is.
        } else if ("SET_ANIM_SNAPPY" in actions) {
            // The animator stays at 0.5 so focus pops and pill slides look smooth.
            val scales = mapOf(Settings.Global.WINDOW_ANIMATION_SCALE to "0.25", Settings.Global.TRANSITION_ANIMATION_SCALE to "0.25", Settings.Global.ANIMATOR_DURATION_SCALE to "0.5")
            if (SelfCheck.put(context, "SET_ANIM_SNAPPY", SelfCheck.Table.GLOBAL, scales)) executed.add("0.25x smooth animations")
        }

        if ("SWEEP_STALE_CACHE" in actions) {
            var swept = 0
            var sweptBytes = 0L
            stalePictures(context, (diag.freeStorageGb * 1024).toLong()).forEach { f ->
                val size = f.length()
                if (f.delete()) {
                    swept++
                    sweptBytes += size
                }
            }
            AgentBrain.recordAction(context, "SWEEP_STALE_CACHE", swept > 0)
            if (swept > 0) executed.add("Cleaned $swept old cache files (${sweptBytes / (1024 * 1024)}MB)")
        }

        if ("TRIM_RAM_SOFT" in actions && !isLauncherInFront(context) && AgentBrain.isWorthIt(context, "TRIM_ARTWORK_MEMORY", MIN_TRIM_GAIN_MB)) {
            val beforeTrim = currentAvailMb(context)
            artworkLoader.trimForBackground()
            // The freed pictures go back to the TV only when the garbage collector runs.
            Runtime.getRuntime().gc()
            delay(500)
            val afterArtwork = currentAvailMb(context)
            AgentBrain.recordAction(context, "TRIM_ARTWORK_MEMORY", afterArtwork > beforeTrim, beforeTrim, afterArtwork)
            if (afterArtwork - beforeTrim >= MIN_TRIM_GAIN_MB) executed.add("RAM tuned (${beforeTrim}->${afterArtwork}MB free)")
        }
        // Killing background apps makes Netflix/YouTube cold-start next time; the Brain stops
        // doing it once measurements show it frees too little RAM on this TV.
        if ("KILL_BACKGROUND_APPS" in actions && TvSenses.canCloseApps && apps.isNotEmpty() &&
            AgentBrain.isWorthIt(context, "KILL_BACKGROUND_APPS", AgentBrain.policy(context, AgentBrain.Tunable.KILL_BG_MIN_GAIN_MB))
        ) {
            val beforeKill = currentAvailMb(context)
            appRepo.killBackgroundProcesses(apps, gentle = true)
            delay(1500)
            val afterKill = currentAvailMb(context)
            AgentBrain.recordAction(context, "KILL_BACKGROUND_APPS", afterKill > beforeKill, beforeKill, afterKill)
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

        if ("COMFORT_SLEEP_TIMEOUT" in actions && diag.screenTimeoutMs < 1_200_000 &&
            SelfCheck.put(context, "COMFORT_SLEEP_TIMEOUT", SelfCheck.Table.SYSTEM, mapOf(Settings.System.SCREEN_OFF_TIMEOUT to "1800000"))
        ) executed.add("Screen timeout 30m")

        if ("DROP_OWN_CACHES" in actions) {
            val before = currentAvailMb(context)
            LiveTvRepository.trimMemory()
            if (!isLauncherInFront(context)) artworkLoader.trimForBackground() else artworkLoader.trimToHalf()
            Runtime.getRuntime().gc()
            delay(500)
            val after = currentAvailMb(context)
            if (after - before >= MIN_TRIM_GAIN_MB) executed.add("RAM tuned (${before}->${after}MB free)")
        }
        if ("CLEAR_OWN_CACHE" in actions) {
            // Everything LiquidTV can load again, not only what is old.
            val files = ownCacheFiles(context)
            val bytes = files.sumOf { it.length() }
            val n = files.count { it.delete() }
            if (n > 0) executed.add("Cleaned $n old cache files (${bytes / (1024 * 1024)}MB)")
        }
        if ("FREE_APP_CACHES" in actions) {
            val mb = TvSenses.freeAppCaches(context, BugHunter.LOW_STORAGE_MB * 13 / 10)
            if (mb > 0) executed.add("Cleared other apps' cache files (${mb}MB)")
        }
        if ("RECHECK_INTERNET" in actions && !isInternetValidated(context) && TvSenses.recheckInternet(context)) executed.add("Internet back after a new check")

        if ("PROTECT_VOLUME_SAFE" in actions && isTooLoud(context)) {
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
            // Shows and wallpaper are Friday's: both agents used to refresh them in every cycle.
            catalog.prewarmNetworkAndLocation(context)
            catalog.getCachedCityName()?.takeIf { it.isNotBlank() }?.let { city ->
                executed.add("City synced: $city")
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
            AgentNotebook.recordDone(context, "Live Trending Shows/Movies searched: ${intel.take(85)}", author = "Jarvis & Friday")
            intel
        } else {
            "Live Web Search connected hai; abhi naya result nahi mila."
        }
    }
}
