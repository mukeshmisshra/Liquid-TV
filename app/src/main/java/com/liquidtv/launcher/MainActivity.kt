package com.liquidtv.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.liquidtv.launcher.data.AdBlockController
import com.liquidtv.launcher.data.DailyReport
import com.liquidtv.launcher.data.AdBlockProfile
import com.liquidtv.launcher.data.AdBlockTestResult
import com.liquidtv.launcher.data.AgentBrain
import com.liquidtv.launcher.data.AgentNotebook
import com.liquidtv.launcher.data.AppCategory
import com.liquidtv.launcher.data.AppEntry
import com.liquidtv.launcher.data.AppRepository
import com.liquidtv.launcher.data.ArtworkLoader
import com.liquidtv.launcher.data.CatalogRepository
import com.liquidtv.launcher.data.DailyPicks
import com.liquidtv.launcher.data.PlayLinks
import com.liquidtv.launcher.data.DataSaver
import com.liquidtv.launcher.data.DefaultAppRole
import com.liquidtv.launcher.data.GenreBucket
import com.liquidtv.launcher.data.GoogleWallpaperController
import com.liquidtv.launcher.data.LiveChannel
import com.liquidtv.launcher.data.LiveFilter
import com.liquidtv.launcher.data.LiveScope
import com.liquidtv.launcher.data.LiveTvRepository
import com.liquidtv.launcher.data.MediaItem
import com.liquidtv.launcher.data.Platform
import com.liquidtv.launcher.data.OwnerReport
import com.liquidtv.launcher.data.PlatformAccess
import com.liquidtv.launcher.data.PrefsManager
import com.liquidtv.launcher.data.TasteProfile
import com.liquidtv.launcher.data.SubscriptionTracker
import com.liquidtv.launcher.data.TrackedSubscription
import com.liquidtv.launcher.data.TvGuardianAgent
import com.liquidtv.launcher.data.WifiAutoReconnectManager
import com.liquidtv.launcher.data.YouTubeAdSkip
import com.liquidtv.launcher.ui.AppTileAdapter
import com.liquidtv.launcher.ui.GeminiOverlay
import com.liquidtv.launcher.ui.GeminiSparkleView
import com.liquidtv.launcher.ui.GenieOverlayView
import com.liquidtv.launcher.ui.LiveChannelAdapter
import com.liquidtv.launcher.ui.LiquidBackdropView
import com.liquidtv.launcher.ui.LiquidTheme
import com.liquidtv.launcher.ui.MediaCardAdapter
import com.liquidtv.launcher.ui.ThemePreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : android.app.Activity() {

    private enum class Tab(val label: String) {
        FOR_YOU("For You"),
        TRENDING("Trending"),
        APPS("Apps"),
        LIVE("Live TV")
    }

    private enum class TrendingFilter(val label: String) {
        ALL("All"),
        SERIES("TV Series"),
        MOVIES("Movies"),
        INDIAN("Indian Picks"),
        NETFLIX("Netflix"),
        PRIME("Prime"),
        HOTSTAR("JioHotstar")
    }

    private data class SpotlightStage(
        val poster: ImageView,
        val platformPill: TextView,
        val matchPill: TextView,
        val title: TextView,
        val meta: TextView,
        val synopsis: TextView,
        val playBtn: TextView,
        val trailerBtn: TextView,
        val watchlistBtn: TextView,
        var currentItem: MediaItem? = null,
        var artJob: Job? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val clockHandler = Handler(Looper.getMainLooper())
    private val appleEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private lateinit var prefs: PrefsManager
    private lateinit var catalog: CatalogRepository
    private lateinit var artworkLoader: ArtworkLoader
    private lateinit var appRepo: AppRepository

    private lateinit var rootFrame: FrameLayout
    private lateinit var mainCol: LinearLayout
    private lateinit var backdropView: LiquidBackdropView
    private lateinit var genieOverlay: GenieOverlayView

    // Sliding Liquid Glass Top Nav
    private val tabButtons = mutableMapOf<Tab, TextView>()
    private lateinit var slidingTabPill: View
    private var activeTab = Tab.FOR_YOU

    // Top bar status
    private lateinit var themeBtn: TextView
    private lateinit var clockText: TextView
    private lateinit var ramPill: TextView
    private lateinit var cinemaBtn: TextView
    private lateinit var adBlockPill: TextView
    private lateinit var statusChip: TextView
    private lateinit var subscriptionsPill: TextView
    private var lastCatalogDayKey: String = ""
    private var lastAdBlockResult: AdBlockTestResult? = null
    private lateinit var geminiMiniOrb: GeminiSparkleView
    private var overlayReturnFocus: View? = null

    // Pages
    private lateinit var forYouPage: ScrollView
    private lateinit var trendingPage: ScrollView
    private lateinit var appsPage: LinearLayout
    private lateinit var livePage: LinearLayout
    private val liveFilterButtons = mutableMapOf<LiveFilter, TextView>()
    private var activeLiveFilter = LiveFilter.ALL
    /** Hindi / All India / India + World: which channels every Live TV filter looks at. */
    private var activeLiveScope = LiveScope.HINDI
    private lateinit var liveScopeButton: TextView
    private lateinit var slidingLivePill: View
    private lateinit var liveAdapter: LiveChannelAdapter
    private lateinit var liveGrid: RecyclerView
    private lateinit var liveStatusLabel: TextView
    private lateinit var liveHintLabel: TextView
    private var liveLoadJob: Job? = null
    private var livePlayJob: Job? = null
    private var liveLoading = false
    /** The Live TV search shown in the grid, or null when a filter is shown. */
    private var liveSearchQuery: String? = null
    private lateinit var liveSearchButton: TextView
    private lateinit var uninstallAppsButton: TextView

    // Hero & Trending Spotlight widgets
    private lateinit var heroStage: SpotlightStage
    private lateinit var trendingStage: SpotlightStage

    // For You Adapters
    private lateinit var dockAdapter: AppTileAdapter
    private lateinit var watchlistSection: LinearLayout
    private lateinit var watchlistAdapter: MediaCardAdapter
    private lateinit var picksSection: LinearLayout
    private lateinit var picksAdapter: MediaCardAdapter
    private var picksShownInHero = false
    private var isDuplicateInstance = false
    private var greetingText: TextView? = null
    private lateinit var recentSection: LinearLayout
    private lateinit var recentAdapter: MediaCardAdapter
    private var lastUserHeroMs = 0L
    private var heroCardView: View? = null
    private var trendingCardView: View? = null
    private var heroRotateIdx = 0
    private val heroRotateHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val heroRotateTick = object : Runnable {
        override fun run() {
            rotateHeroIfIdle()
            heroRotateHandler.postDelayed(this, HERO_ROTATE_MS)
        }
    }
    private var lastTopPickId: String? = null
    private var picksJob: kotlinx.coroutines.Job? = null
    /** One pool of poster cards for every poster row: rows hand cards to each other instead of each keeping its own. */
    private val posterPool = RecyclerView.RecycledViewPool().apply {
        setMaxRecycledViews(MediaCardAdapter.VIEW_TYPE_POSTER, 16)
    }
    /** The pages besides For You are built the first time their tab opens. */
    private lateinit var pageHost: FrameLayout
    private var lastResumeChecksMs = 0L

    // Trending Adapters & Filter
    private lateinit var trendingMoviesAdapter: MediaCardAdapter
    private lateinit var trendingSeriesAdapter: MediaCardAdapter
    private lateinit var trendingSciFiAdapter: MediaCardAdapter
    private lateinit var trendingActionAdapter: MediaCardAdapter
    private lateinit var trendingPlatformAdapter: MediaCardAdapter
    private val trendingFilterButtons = mutableMapOf<TrendingFilter, TextView>()
    private lateinit var slidingTrendingPill: View
    private var activeTrendingFilter = TrendingFilter.ALL
    private lateinit var trendingSeriesSection: LinearLayout
    private lateinit var trendingMoviesSection: LinearLayout
    private lateinit var trendingSciFiSection: LinearLayout
    private lateinit var trendingActionSection: LinearLayout
    private lateinit var trendingPlatformSection: LinearLayout

    // Dynamic Apps Page
    private lateinit var appsGridAdapter: AppTileAdapter
    private lateinit var appsHintLabel: TextView
    private lateinit var appsEmptyLabel: TextView
    private val appCatButtons = mutableMapOf<AppCategory, TextView>()
    private lateinit var slidingCatPill: View
    private var activeAppCategory = AppCategory.ALL
    private var pendingAppsRefresh = false

    private lateinit var geminiOverlay: GeminiOverlay
    private lateinit var appActionOverlay: FrameLayout
    private lateinit var standbyOverlay: FrameLayout
    private lateinit var standbyContent: LinearLayout
    private lateinit var standbyTimeText: TextView
    private lateinit var standbyDateText: TextView
    private lateinit var standbyStatusText: TextView
    private var sleepRemainingSec: Int = 0
    /** When the sleep timer ends (SystemClock.elapsedRealtime); 0 = no timer. */
    private var sleepDeadlineElapsed: Long = 0L
    /** The timer ended while another app was in front and the TV didn't sleep: show the dark sleep screen on return. */
    private var pendingSleepScreen = false
    private val tabSwitchHandler = Handler(Looper.getMainLooper())
    private lateinit var topBar: FrameLayout
    private lateinit var wifiBtn: TextView
    private lateinit var ramBoostBtn: TextView
    private var ramBoostRunning = false
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val undoHandler = Handler(Looper.getMainLooper())
    private var pendingUndo: PendingUndo? = null
    private var notesSheetOpen = false
    private var launcherResumed = false
    private var launcherPausedAtMs = 0L

    /**
     * Shared Undo for one-press actions that hide or complete something (hero "Watched", Notes
     * "Mark done"): the button turns into "Undo (5)"; the action runs when the countdown ends,
     * when another undoable action starts, when its sheet closes or the launcher is left.
     */
    private inner class PendingUndo(val btn: TextView, val restoreLabel: String, val commit: () -> Unit) {
        var secondsLeft = UNDO_SECONDS
        val tick: Runnable = object : Runnable {
            override fun run() {
                if (pendingUndo !== this@PendingUndo) return
                secondsLeft -= 1
                if (secondsLeft <= 0) commitPendingUndo() else {
                    btn.text = label()
                    undoHandler.postDelayed(this, 1000L)
                }
            }
        }
        fun label() = "↶  Undo  ($secondsLeft)"
    }

    private fun armUndo(btn: TextView, restoreLabel: String, commit: () -> Unit) {
        commitPendingUndo()
        val pu = PendingUndo(btn, restoreLabel, commit)
        pendingUndo = pu
        btn.text = pu.label()
        undoHandler.postDelayed(pu.tick, 1000L)
    }

    private fun isUndoArmedOn(btn: View) = pendingUndo?.btn === btn

    private fun commitPendingUndo() {
        val pu = pendingUndo ?: return
        pendingUndo = null
        undoHandler.removeCallbacks(pu.tick)
        pu.btn.text = pu.restoreLabel
        pu.commit()
    }

    private fun cancelPendingUndo() {
        val pu = pendingUndo ?: return
        pendingUndo = null
        undoHandler.removeCallbacks(pu.tick)
        pu.btn.text = pu.restoreLabel
    }
    private var pendingTab: Tab? = null
    private var sleepDimmed: Boolean = false
    private var sleepDriftTick: Int = 0
    private var allApps: List<AppEntry> = emptyList()

    /** The Boost button doubles as a RAM gauge: re-read free memory every few seconds. */
    private val ramGaugeTick = object : Runnable {
        override fun run() {
            refreshRamGauge()
            clockHandler.postDelayed(this, RAM_GAUGE_INTERVAL_MS)
        }
    }
    private var ramGaugeFill: android.graphics.drawable.ClipDrawable? = null
    private var ramGaugeTrack: GradientDrawable? = null
    private var ramGaugeLevel = -1
    private val ramPulseHandler = Handler(Looper.getMainLooper())
    private val ramPulseTick = object : Runnable {
        override fun run() {
            if (!::ramBoostBtn.isInitialized || ramGaugeLevel != RAM_LEVEL_FULL) return
            val btn = ramBoostBtn
            btn.animate().alpha(0.4f).setDuration(450L).withEndAction {
                btn.animate().alpha(1f).setDuration(450L).start()
            }.start()
            ramPulseHandler.postDelayed(this, RAM_PULSE_EVERY_MS)
        }
    }

    private val clockTick = object : Runnable {
        override fun run() {
            updateClockUi()
            ramPill.text = appRepo.freeMemorySummary().substringBefore(" free")
            refreshNetworkIcon()
            refreshStatusChip()
            val todayKey = catalog.currentDayKey()
            if (lastCatalogDayKey.isNotBlank() && todayKey != lastCatalogDayKey) {
                lastCatalogDayKey = todayKey
                scope.launch {
                    val catalogUpdated = catalog.refreshLiveCatalog(this@MainActivity)
                    val latestChanged = com.liquidtv.launcher.data.LatestRelease.refresh(this@MainActivity, catalog.ownItems)
                    if (catalogUpdated || latestChanged > 0) {
                        DailyPicks.invalidateCache()
                        refreshPersonalizedData()
                        updateHero(personalHero())
                        updateTrendingSpotlight(catalog.getTrendingSpotlight())
                    }
                }
            }
            checkMemoryPressure()
            val msToNextMin = 60_000L - (System.currentTimeMillis() % 60_000L)
            clockHandler.postDelayed(this, msToNextMin.coerceAtLeast(1000L))
        }
    }

    private val sleepTick = object : Runnable {
        override fun run() {
            if (sleepDeadlineElapsed <= 0L) return
            // From the deadline, not by counting ticks, so a busy main thread doesn't stretch it.
            val leftMs = sleepDeadlineElapsed - android.os.SystemClock.elapsedRealtime()
            sleepRemainingSec = ((leftMs + 999) / 1000).toInt().coerceAtLeast(0)
            if (sleepRemainingSec <= 0) {
                triggerSleepTimeout()
            } else {
                updateClockUi()
                clockHandler.postDelayed(this, 1000L)
            }
        }
    }

    /** Rotating a full-size wallpaper every 3 min is costly on a metered hotspot. */
    private fun wallpaperRotateDelayMs(): Long =
        if (DataSaver.isMetered(this)) DataSaver.METERED_WALLPAPER_ROTATE_MS else 180_000L

    private val wallpaperRotateTick = object : Runnable {
        override fun run() {
            if (LiquidTheme.preset == ThemePreset.GOOGLE_WALLPAPER) {
                loadGoogleWallpaper(advanceNext = true)
                clockHandler.postDelayed(this, wallpaperRotateDelayMs())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.liquidtv.launcher.data.BugHunter.installCrashRecorder(this)
        // Only one launcher copy may live: a second copy (e.g. opened via a non-HOME intent) would
        // double timers/agents and RAM. Hand off to the existing home screen instead.
        val live = liveInstance?.get()
        if (live != null && live !== this && !live.isFinishing && !live.isDestroyed &&
            intent?.hasCategory(Intent.CATEGORY_HOME) != true
        ) {
            isDuplicateInstance = true
            try {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
            finish()
            return
        }
        liveInstance = java.lang.ref.WeakReference(this)

        prefs = PrefsManager(this)
        TasteProfile.init(this)
        if (!prefs.isGoogleWallpaperSeeded()) {
            prefs.markGoogleWallpaperSeeded()
            prefs.setThemePreset(ThemePreset.GOOGLE_WALLPAPER)
        }
        GoogleWallpaperController.ensureSystemBackdropActive(this)
        LiquidTheme.preset = prefs.getThemePreset()
        catalog = CatalogRepository()
        lastCatalogDayKey = catalog.currentDayKey()
        artworkLoader = ArtworkLoader(this)
        appRepo = AppRepository(this, prefs)

        buildRootUi(savedInstanceState)
        savedInstanceState?.getLong("sleep_deadline", 0L)
            ?.takeIf { it > android.os.SystemClock.elapsedRealtime() }
            ?.let {
                sleepDeadlineElapsed = it
                clockHandler.post(sleepTick)
            }
        setContentView(rootFrame)
        catalog.bindContext(this)

        loadApps()
        refreshPersonalizedData()
        updateHero(personalHero())
        updateTrendingSpotlight(catalog.getTrendingSpotlight())

        TvGuardianAgent.register(this, catalog, artworkLoader, appRepo, prefs) { allApps }
        try {
            (getSystemService(android.content.Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps).registerCallback(launcherAppsCallback)
        } catch (_: Exception) {
        }
        WifiAutoReconnectManager.start(this)
        // The start-up fetches run one after another, not side by side: on a 1 GB TV parallel
        // downloads competed for memory and the link while the first screen was being drawn.
        // A step that fails doesn't stop the ones after it.
        scope.launch {
            startupStep(Unit) { catalog.prewarmNetworkAndLocation(this@MainActivity) }
            // Platform charts first and shown at once, as before; the longer research comes after.
            if (startupStep(false) { catalog.refreshPlatformTrending(this@MainActivity) }) {
                DailyPicks.invalidateCache()
                refreshPersonalizedData()
                updateHero(personalHero())
                updateTrendingSpotlight(catalog.getTrendingSpotlight())
            }
            startupStep(Unit) { catalog.researchLiveTrendingShowsAndMovies(this@MainActivity) }
            val catalogUpdated = startupStep(false) { catalog.refreshLiveCatalog(this@MainActivity) }
            val latestChanged = startupStep(0) {
                com.liquidtv.launcher.data.LatestRelease.refresh(this@MainActivity, catalog.ownItems)
            }
            if (catalogUpdated || latestChanged > 0) {
                DailyPicks.invalidateCache()
                refreshPersonalizedData()
                updateTrendingSpotlight(catalog.getTrendingSpotlight())
            }
            updateHero(personalHero())
            startupStep(Unit) { catalog.prewarmTrailerIds() }
        }

        if (isVoiceTriggerIntent(intent)) {
            rootFrame.post { openGemini() }
        }
    }

    /** One start-up fetch: its result, or [fallback] if it failed (cancellation still stops the chain). */
    private suspend fun <T> startupStep(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("LiquidTV", "Start-up step failed: ${e.message}")
        fallback
    }

    override fun onNewIntent(intent: Intent?) {
        // HOME pressed while the launcher is already showing (not returning from another app).
        // Android pauses the launcher just before delivering the HOME intent, so "paused a moment
        // ago" counts as showing; coming back from an app, the pause was long before.
        val alreadyShowing = launcherResumed || System.currentTimeMillis() - launcherPausedAtMs < 1500L
        super.onNewIntent(intent)
        setIntent(intent)
        if (isVoiceTriggerIntent(intent)) {
            rootFrame.post { openGemini() }
        } else if (alreadyShowing && intent?.hasCategory(Intent.CATEGORY_HOME) == true && ::mainCol.isInitialized) {
            rootFrame.post { goHomeTop() }
        }
    }

    private fun isVoiceTriggerIntent(intent: Intent?): Boolean {
        val act = intent?.action ?: return false
        return act == Intent.ACTION_VOICE_COMMAND ||
            act == Intent.ACTION_ASSIST ||
            act == "android.speech.action.WEB_SEARCH" ||
            act == Intent.ACTION_SEARCH_LONG_PRESS ||
            act == RemoteButtonService.ACTION_OPEN_GEMINI
    }

    /** The first time a new daily report is seen: one toast (details in the Jarvis & Friday notes). */
    private fun showNewDailyReport() {
        val (text, at) = DailyReport.read(this)
        val p = getSharedPreferences("daily_report_ui", MODE_PRIVATE)
        if (text.isBlank() || at <= p.getLong("seen_at", 0L)) return
        p.edit().putLong("seen_at", at).apply()
        Toast.makeText(this, "Jarvis & Friday: ${text.lineSequence().take(2).joinToString(" ")}", Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        launcherResumed = true
        greetingText?.text = greetingLine()
        reviveRemoteServiceIfDead()
        // A new TV (no full control yet): open "Set up this TV" once, by itself.
        if (!prefs.isSetupSeen() && !com.liquidtv.launcher.data.SelfSetup.hasFullControl(this)) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        showNewDailyReport()
        scope.launch {
            val w = catalog.fetchShortWeather(this@MainActivity)
            if (w != null) greetingText?.text = "${greetingLine()}   •   $w"
        }
        heroRotateHandler.removeCallbacks(heroRotateTick)
        heroRotateHandler.postDelayed(heroRotateTick, HERO_ROTATE_MS)
        WifiAutoReconnectManager.setLauncherForeground(true)
        registerNetworkCallback()
        refreshNetworkIcon()
        clockHandler.removeCallbacks(clockTick)
        clockHandler.post(clockTick)
        clockHandler.removeCallbacks(ramGaugeTick)
        clockHandler.post(ramGaugeTick)
        clockHandler.removeCallbacks(wallpaperRotateTick)
        if (LiquidTheme.preset == ThemePreset.GOOGLE_WALLPAPER) {
            if (!backdropView.hasWallpaper()) {
                loadGoogleWallpaper(advanceNext = false)
            }
            clockHandler.postDelayed(wallpaperRotateTick, wallpaperRotateDelayMs())
        }
        // Wi-Fi auto-join and ad-block settings: re-applied at most every few minutes, not on
        // every return to Home (each pass reads and writes system settings).
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (lastResumeChecksMs == 0L || nowMs - lastResumeChecksMs >= RESUME_CHECKS_INTERVAL_MS) {
            lastResumeChecksMs = nowMs
            scope.launch(Dispatchers.IO) {
                WifiAutoReconnectManager.enforceAutoJoinSettings(this@MainActivity)
                AdBlockController.ensureActiveIfPreferred(this@MainActivity, prefs)
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    refreshAdBlockStatus()
                }
            }
        }
        updateCinemaPill()
        refreshSubscriptionsUi()
        if (allApps.isEmpty() || pendingAppsRefresh) {
            pendingAppsRefresh = false
            loadApps()
        }
        if (pendingSleepScreen) {
            pendingSleepScreen = false
            rootFrame.post { showSleepScreen() }
        }
        if (genieOverlay.hasPendingReturn()) {
            rootFrame.post { genieOverlay.animateReturnFromApp(mainCol) }
        }
    }

    // Any remote press counts as activity: hero auto-rotation waits until the user is idle.
    override fun onUserInteraction() {
        super.onUserInteraction()
        lastUserHeroMs = System.currentTimeMillis()
    }

    override fun onPause() {
        launcherResumed = false
        launcherPausedAtMs = System.currentTimeMillis()
        heroRotateHandler.removeCallbacks(heroRotateTick)
        WifiAutoReconnectManager.setLauncherForeground(false)
        commitPendingUndo()
        unregisterNetworkCallback()
        tabSwitchHandler.removeCallbacksAndMessages(null)
        pendingTab = null
        cancelFilterSwitch()
        clockHandler.removeCallbacks(clockTick)
        clockHandler.removeCallbacks(ramGaugeTick)
        stopRamPulse()
        clockHandler.removeCallbacks(wallpaperRotateTick)
        geminiMiniOrb.stopAnimation()
        artworkLoader.trimForBackground()
        super.onPause()
    }

    override fun onStop() {
        // Another app is in front (Netflix key, Inputs…): close Gemini, or it keeps answering out loud
        // over that app, re-opens the mic from the background and keeps the voice engine in RAM.
        // onStop, not onPause: the mic permission dialog only pauses the launcher.
        if (::geminiOverlay.isInitialized && geminiOverlay.visibility == View.VISIBLE) geminiOverlay.dismiss()
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_MODERATE -> {
                artworkLoader.trimForBackground()
                LiveTvRepository.trimMemory()
            }
            // In front but the TV is short of memory (Android 13 and older still send these).
            level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL -> trimForLowMemory()
        }
    }

    /**
     * Halves the poster cache when the TV runs low on memory while the launcher is in front.
     * Android 14 (this TV) no longer sends the RUNNING_LOW signal, so the minute clock also
     * checks the free memory itself (checkMemoryPressure).
     */
    private fun trimForLowMemory() {
        artworkLoader.trimToHalf()
        posterPool.clear()
    }

    private fun checkMemoryPressure() {
        if (::appRepo.isInitialized && appRepo.isMemoryLow()) trimForLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("active_tab", activeTab.ordinal)
        // A theme change re-creates the launcher: the sleep timer used to vanish with it.
        if (sleepDeadlineElapsed > 0L) outState.putLong("sleep_deadline", sleepDeadlineElapsed)
    }

    override fun onDestroy() {
        if (isDuplicateInstance) {
            super.onDestroy()
            return
        }
        if (liveInstance?.get() === this) liveInstance = null
        TvGuardianAgent.unregister(this)
        try {
            (getSystemService(android.content.Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps).unregisterCallback(launcherAppsCallback)
        } catch (_: Exception) {
        }
        clockHandler.removeCallbacksAndMessages(null)
        heroRotateHandler.removeCallbacksAndMessages(null)
        tabSwitchHandler.removeCallbacksAndMessages(null)
        filterSwitchHandler.removeCallbacksAndMessages(null)
        undoHandler.removeCallbacksAndMessages(null)
        if (::slidingTabPill.isInitialized) slidingTabPill.animate().cancel()
        if (::slidingTrendingPill.isInitialized) slidingTrendingPill.animate().cancel()
        if (::slidingCatPill.isInitialized) slidingCatPill.animate().cancel()
        if (::geminiOverlay.isInitialized) geminiOverlay.release()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildRootUi(savedInstanceState: Bundle?) {
        rootFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        backdropView = LiquidBackdropView(this)
        rootFrame.addView(backdropView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // The readability scrim (darker behind the top bar and the lower rows) is now baked into
        // the backdrop bitmap itself: as a separate full-screen see-through view it made the GPU
        // paint every pixel of the screen one more time on every frame.

        mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        topBar = buildTopBar()
        // 60dp: the pills are 34-38dp; at 68dp the bar left ~15dp empty under them, above the greeting.
        mainCol.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LiquidTheme.dp(this, 60f)))

        // Pages are clipped to their own area: without this, scrolled rows were drawn over the
        // top bar (the pages themselves don't clip so focused tiles can grow past their rows).
        val pageHost = FrameLayout(this).apply {
            clipChildren = true
            clipToPadding = true
        }
        this.pageHost = pageHost
        // Only For You is built now; Trending, Apps and Live TV are built when their tab first
        // opens (ensurePage), so a 1 GB TV doesn't hold hundreds of views it may never show.
        forYouPage = buildForYouPage()
        pageHost.addView(forYouPage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // A soft shade under the top bar: rows scrolling up fade out under it instead of being cut
        // off in a hard line (a cut-off hero read as a broken layout). Cheaper than a fading edge.
        val underBarShade = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (LiquidTheme.isJetBlack) intArrayOf(0x40000000, 0x00000000)
                else intArrayOf(0x40F2F5FA, 0x00F2F5FA)
            )
            isFocusable = false
            isClickable = false
        }
        pageHost.addView(underBarShade, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LiquidTheme.dp(this, 26f), Gravity.TOP))

        mainCol.addView(pageHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        rootFrame.addView(mainCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Gemini's overlay is built the first time it opens: see gemini().

        // App & Media Long-Press / Theme Chooser Overlay (blocks background D-pad focus leaks)
        appActionOverlay = object : FrameLayout(this) {
            override fun setVisibility(visibility: Int) {
                super.setVisibility(visibility)
                syncPageBehindGlass()
            }
        }.apply {
            setBackgroundColor(LiquidTheme.SHEET_VEIL)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener { hideActionOverlay() }
        }
        rootFrame.addView(appActionOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Genie Warp Overlay on top of everything
        genieOverlay = GenieOverlayView(this)
        rootFrame.addView(genieOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Pure-OLED StandBy Ambient Clock / Sleep Blackout Overlay
        standbyOverlay = buildStandbyOverlay()
        rootFrame.addView(standbyOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        LiquidTheme.applyNewYorkTree(rootFrame)
        LiquidTheme.legibleTree(rootFrame)
        // The hero's meta line and synopsis in sans: easier to read small, from across the room.
        useLabelFonts(heroStage)
        val initialTab = Tab.values().getOrElse(savedInstanceState?.getInt("active_tab", 0) ?: 0) { Tab.FOR_YOU }
        selectTab(initialTab, animated = false)
        // Start on the active tab (For You on a fresh start), not on Wi-Fi, the first button in
        // the top bar: a stray OK would open Wi-Fi settings.
        rootFrame.post { tabButtons[activeTab]?.requestFocus() }
        // Live TV channel list loads in the background (from disk, refreshed daily), so
        // "Aaj Tak lagao" works by voice before the Live TV tab has been opened.
        rootFrame.postDelayed({
            if (LiveTvRepository.channels.isEmpty()) loadLiveChannels(forceRefresh = false)
            else if (::liveAdapter.isInitialized && liveAdapter.itemCount == 0) selectLiveFilter(activeLiveFilter, animated = false)
        }, LIVE_PRELOAD_DELAY_MS)
    }

    /**
     * Gemini's overlay, built on first use: it is a large view tree (and loads the chat history),
     * and many evenings it is never opened. It goes under the menus and the app-launch animation,
     * where it was when it was built with the rest of the screen.
     */
    private fun gemini(): GeminiOverlay {
        if (::geminiOverlay.isInitialized) return geminiOverlay
        geminiOverlay = GeminiOverlay(
            context = this,
            catalog = catalog,
            prefs = prefs,
            installedAppsProvider = { allApps },
            onLaunchApp = { app ->
                launchAppWithGenie(app.packageName, geminiMiniOrb)
            },
            onAppAction = { act, app ->
                when (act) {
                    "PIN" -> {
                        val added = prefs.togglePinnedPackage(app.packageName)
                        loadApps()
                        Toast.makeText(this, if (added) "Pinned ${app.label}" else "Unpinned ${app.label}", Toast.LENGTH_SHORT).show()
                    }
                    "UNINSTALL" -> {
                        if (app.isUninstallable) {
                            confirmUninstallApp(app)
                        } else {
                            appRepo.openAppInfo(app.packageName)
                        }
                    }
                }
            },
            onSystemStateQuery = {
                "Memory has ${appRepo.freeMemorySummary()}, and internal storage has ${appRepo.storageSummary()}."
            },
            onPlayMedia = { item -> launchMediaWithGenie(item, heroStage.playBtn) },
            onPlayTrailer = { item -> launchTrailerWithGenie(item, heroStage.trailerBtn) },
            onNavigateAction = { action ->
                when {
                    action == "FOR_YOU" -> {
                        selectTab(Tab.FOR_YOU, animated = true)
                        tabButtons[Tab.FOR_YOU]?.requestFocus()
                    }
                    action == "TRENDING" -> {
                        selectTab(Tab.TRENDING, animated = true)
                        tabButtons[Tab.TRENDING]?.requestFocus()
                    }
                    action == "APPS" -> {
                        selectTab(Tab.APPS, animated = true)
                        tabButtons[Tab.APPS]?.requestFocus()
                    }
                    action == "LIVE_TV" -> {
                        selectTab(Tab.LIVE, animated = true)
                        tabButtons[Tab.LIVE]?.requestFocus()
                    }
                    action.startsWith("LIVE_PLAY:") -> {
                        val name = action.removePrefix("LIVE_PLAY:")
                        val ch = LiveTvRepository.channels.filter { it.name == name }
                            .sortedWith(compareByDescending<LiveChannel> { it.isHindi }.thenByDescending { it.quality.removeSuffix("p").toIntOrNull() ?: 0 })
                            .firstOrNull()
                        if (ch != null) playLiveChannel(ch, null)
                    }
                    action == "THEME_JET_BLACK" -> switchThemePreset(ThemePreset.JET_BLACK)
                    action == "THEME_OCEAN" -> switchThemePreset(ThemePreset.MIDNIGHT_OCEAN)
                    action == "THEME_CINEMA" -> switchThemePreset(ThemePreset.WARM_CINEMA)
                    action == "THEME_LIGHT" -> switchThemePreset(ThemePreset.LIGHT)
                    action == "THEME_GOOGLE" -> switchThemePreset(ThemePreset.GOOGLE_WALLPAPER)
                    action == "NEXT_WALLPAPER" -> {
                        if (prefs.getThemePreset() != ThemePreset.GOOGLE_WALLPAPER) {
                            switchThemePreset(ThemePreset.GOOGLE_WALLPAPER)
                        } else {
                            loadGoogleWallpaper(advanceNext = true)
                            Toast.makeText(this, "Next Google TV Wallpaper loaded", Toast.LENGTH_SHORT).show()
                        }
                    }
                    action == "GOOGLE_AMBIENT" -> {
                        if (!GoogleWallpaperController.launchGoogleAmbient(this)) {
                            Toast.makeText(this, "Opening Google Ambient Wallpaper settings", Toast.LENGTH_SHORT).show()
                            GoogleWallpaperController.openGoogleAmbientSettings(this)
                        }
                    }
                    action == "THEME_CHOOSER" -> showThemeChooser()
                    action == "STANDBY_CLOCK" -> openStandbyClock(sleepBlackout = false)
                    action == "SLEEP_15" -> startSleepTimer(15)
                    action == "SLEEP_30" -> startSleepTimer(30)
                    action == "SLEEP_60" -> startSleepTimer(60)
                    action == "SLEEP_SHEET" -> showClockAndSleepSheet()
                    action == "SLEEP_CANCEL" -> cancelSleepTimer()
                    action == "UNINSTALL_APPS" -> {
                        selectTab(Tab.APPS, animated = true)
                        selectAppCategory(AppCategory.UNINSTALL, animated = true)
                        if (::uninstallAppsButton.isInitialized) uninstallAppsButton.requestFocus()
                    }
                    action == "WATCHLIST" -> {
                        selectTab(Tab.FOR_YOU, animated = true)
                        forYouPage.post { forYouPage.smoothScrollTo(0, watchlistSection.top) }
                    }
                    action == "TRENDING_INDIAN" -> {
                        selectTab(Tab.TRENDING, animated = true)
                        selectTrendingFilter(TrendingFilter.INDIAN, animated = true)
                        trendingFilterButtons[TrendingFilter.INDIAN]?.requestFocus()
                    }
                    action == "INPUTS" -> appRepo.openInputs()
                    action == "CINEMA" -> toggleCinemaMode()
                    action == "ADBLOCK_SHEET" -> showAdBlockSheet()
                    action == "ADBLOCK_CHECK" -> runLiveAdBlockCheck(openSheet = true)
                    action == "ADBLOCK_ON" -> applyAdBlockProfile(AdBlockProfile.HAGEZI_PRO_PLUS)
                    action == "ADBLOCK_MAX" -> applyAdBlockProfile(AdBlockProfile.HAGEZI_ULTIMATE)
                    action == "ADBLOCK_ADGUARD" -> applyAdBlockProfile(AdBlockProfile.ADGUARD)
                    action == "ADBLOCK_OFF" -> applyAdBlockProfile(AdBlockProfile.OFF)
                    action == "VOICE_PICKER" -> showVoicePickerSheet()
                    action == "TV_POWER_OFF" -> triggerTvPowerOff()
                    action == "TV_RESTART" -> triggerTvRestart()
                    action == "DEFAULT_APPS" -> showDefaultAppsSheet()
                    action == "SUBSCRIPTIONS_SHEET" -> showSubscriptionsSheet()
                    action == "SUBSCRIPTIONS_REFRESH" -> refreshSubscriptionsUi()
                    action == "AGENT_NOTES_SHEET" -> showAgentNotebookSheet()
                    action == "REFRESH_CATALOG" -> forceRefreshDailyCatalog()
                    action == "BOOST_RAM" -> boostRam()
                    action == "WIFI_RECONNECT" -> {
                        val msg = WifiAutoReconnectManager.checkAndReconnectNow(this)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                    action == "VOL_UP" -> adjustTvVolume(AudioManager.ADJUST_RAISE)
                    action == "VOL_DOWN" -> adjustTvVolume(AudioManager.ADJUST_LOWER)
                    action == "MUTE" -> adjustTvVolume(AudioManager.ADJUST_MUTE)
                    action == "UNMUTE" -> adjustTvVolume(AudioManager.ADJUST_UNMUTE)
                    action.startsWith("SETTINGS") -> appRepo.openSettingsSection(action)
                    action.startsWith("WATCHLIST_ADD:") -> {
                        val id = action.removePrefix("WATCHLIST_ADD:")
                        catalog.getItemsByIds(listOf(id)).firstOrNull()?.let { item ->
                            if (!prefs.isInWatchlist(item.id)) {
                                prefs.toggleWatchlist(item.id)
                                TasteProfile.record(item, TasteProfile.Signal.WATCHLIST_ADD)
                                refreshWatchlist()
                            }
                            Toast.makeText(this@MainActivity, "Saved ${item.title} to My Watchlist", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onRequestMicPermission = {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            },
            onRunTvAgent = {
                TvGuardianAgent.runOptimizationCycle(this, catalog, artworkLoader, appRepo, prefs, allApps, ownerAsked = true)
            },
            onDismiss = {
                mainCol.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                (overlayReturnFocus ?: tabButtons[activeTab])?.requestFocus()
            }
        )
        LiquidTheme.applyNewYorkTree(geminiOverlay)
        LiquidTheme.legibleTree(geminiOverlay)
        geminiOverlay.onShownChange = { syncPageBehindGlass() }
        rootFrame.addView(
            geminiOverlay,
            rootFrame.indexOfChild(appActionOverlay).takeIf { it >= 0 } ?: rootFrame.childCount,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        return geminiOverlay
    }

    /**
     * Sheets and Gemini are clear glass. While one is open the page behind it is not drawn, so it
     * floats on the wallpaper; the page's own text would show through and mix with the sheet's.
     */
    private fun syncPageBehindGlass() {
        val open = (::appActionOverlay.isInitialized && appActionOverlay.visibility == View.VISIBLE) || isGeminiShowing()
        mainCol.alpha = if (open) 0f else 1f
    }

    private fun isGeminiShowing(): Boolean = ::geminiOverlay.isInitialized && geminiOverlay.visibility == View.VISIBLE

    private fun buildTopBar(): FrameLayout {
        // Three clusters in a FrameLayout: the tabs stay centred on screen whatever the side
        // clusters do (the clock widening for the sleep timer used to push them left).
        val bar = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 6f))
        }
        val leftCluster = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // Wi-Fi and Settings sit at the far left, before Gemini (user's request).
        // The Wi-Fi icon shows the live connection (signal bars, Ethernet, or crossed out).
        wifiBtn = makeTopIconOnlyButton(R.drawable.ic_line_wifi_3, "Wi-Fi") { appRepo.openWifi() }
        val settingsBtn = makeTopIconOnlyButton(R.drawable.ic_line_settings, "Settings") { appRepo.openSystemSettings() }
        leftCluster.addView(wifiBtn, iconButtonParams(6f))
        leftCluster.addView(settingsBtn, iconButtonParams(8f))
        refreshNetworkIcon()

        // Gemini Sparkle Orb Pill
        val geminiPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            // Same glass as the tab capsule, so Gemini reads as part of the same top bar.
            background = LiquidTheme.focusStateBackground(
                LiquidTheme.glassDrawable(context, 22f, false, LiquidTheme.ACCENT_CYAN),
                LiquidTheme.buttonFocusPill(context, 22f)
            )
            setPadding(LiquidTheme.dp(context, 8f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 6f))
            setOnFocusChangeListener { v, f ->
                LiquidTheme.applyFocusSpring(v, f, 1.13f, 2f)
                if (f) geminiMiniOrb.startAnimation() else geminiMiniOrb.stopAnimation()
            }
            setOnClickListener { openGemini() }
        }
        geminiMiniOrb = GeminiSparkleView(this)
        val miniSize = LiquidTheme.dp(this, 22f)
        geminiPill.addView(geminiMiniOrb, LinearLayout.LayoutParams(miniSize, miniSize))
        val geminiLabel = com.liquidtv.launcher.ui.InkTextView(this).apply {
            // Turns black with the pill's white focus look.
            isDuplicateParentStateEnabled = true
            // Written like the tabs ("For You", "Trending"): title case, same size and weight.
            text = "Gemini"
            textSize = LiquidTheme.Type.BODY
            maxLines = 1
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        geminiPill.addView(geminiLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = LiquidTheme.dp(this@MainActivity, 6f)
        })
        leftCluster.addView(geminiPill)
        bar.addView(leftCluster, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL))

        // Center Navigation Capsule (For You • Trending • Apps) + Adjacent Theme Capsule
        val navCapsule = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            background = LiquidTheme.glassDrawable(
                context,
                22f,
                false,
                LiquidTheme.ACCENT_CYAN
            )
            val p = LiquidTheme.dp(context, 4f)
            setPadding(p, p, p, p)
        }
        slidingTabPill = View(this).apply {
            background = if (LiquidTheme.isJetBlack) {
                LiquidTheme.glassDrawable(context, 18f, true, LiquidTheme.ACCENT_CYAN)
            } else {
                LiquidTheme.glassDrawable(context, 18f, true, 0xFFFFFFFF.toInt())
            }
        }
        navCapsule.addView(slidingTabPill, FrameLayout.LayoutParams(LiquidTheme.dp(this, 80f), LiquidTheme.dp(this, 30f), Gravity.START or Gravity.CENTER_VERTICAL))

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            translationZ = 24f
        }
        for (tab in Tab.values()) {
            val btn = TextView(this).apply {
                text = tab.label
                textSize = LiquidTheme.Type.BODY
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isFocusable = true
                isClickable = true
                maxLines = 1
                setPadding(LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 6f))
                setOnFocusChangeListener { _, hasFocus ->
                    // Switch pages only once focus rests on a tab, so moving across the tabs to
                    // reach Status or the clock doesn't flip through every page on the way.
                    tabSwitchHandler.removeCallbacksAndMessages(null)
                    if (hasFocus && activeTab != tab) {
                        pendingTab = tab
                        tabSwitchHandler.postDelayed({ flushPendingTab() }, TAB_SWITCH_DELAY_MS)
                    } else if (!hasFocus) {
                        pendingTab = null
                    }
                    styleTabButtons()
                }
                setOnClickListener { pendingTab = null; selectTab(tab, animated = true) }
                // DOWN from "Apps" goes to the selected category (never "Uninstall Apps"):
                // focusFirstOptionOfNextRow() handles that for every row.
            }
            tabButtons[tab] = btn
            tabsRow.addView(btn)
        }
        navCapsule.addView(tabsRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Theme Section Pill right next to For You • Trending • Apps
        themeBtn = com.liquidtv.launcher.ui.InkTextView(this).apply {
            text = LiquidTheme.preset.pillText
            textSize = LiquidTheme.Type.CAPTION
            maxLines = 1
            isSingleLine = true
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            background = LiquidTheme.focusStateBackground(
                LiquidTheme.glassDrawable(context, 22f, false, LiquidTheme.ACCENT_CYAN),
                LiquidTheme.buttonFocusPill(context, 22f)
            )
            setPadding(LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 6f))
            setOnFocusChangeListener { v, f ->
                LiquidTheme.applyFocusSpring(v, f, 1.14f, 2f)
            }
            setOnClickListener { showThemeChooser() }
        }

        val navWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            addView(navCapsule)
        }
        bar.addView(navWrapper, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Right: one Status chip + clock. RAM, AdBlock, motion (24p/Smooth), Inputs and Theme
        // live in the Status sheet instead of five pills of their own. The old pills stay as
        // off-screen views because their text is still kept up to date and shown in the sheet.
        val rightCluster = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        ramPill = makeTopIconButton("⚡ RAM", LiquidTheme.ACCENT_GREEN) { boostRam() }
        adBlockPill = makeTopIconButton("🛡 Ads", LiquidTheme.ACCENT_GREEN) { showAdBlockSheet() }
        cinemaBtn = makeTopIconButton("🎬 24p", LiquidTheme.ACCENT_GOLD) { toggleCinemaMode() }
        statusChip = makeTopIconButton("Status", LiquidTheme.ACCENT_GREEN) { showStatusSheet() }
        setLineIcon(statusChip, R.drawable.ic_line_shield)

        // The clock is the same pill as Status (owner's choice): same shape, fill and type.
        clockText = makeTopIconButton("10:30 AM", LiquidTheme.ACCENT_GREEN) { showClockAndSleepSheet() }

        // The two round icon buttons sit together: RAM Boost, then Inputs (HDMI / TV), then the
        // Status and clock pills.
        ramBoostBtn = makeTopIconOnlyButton(R.drawable.ic_line_zap, "Boost RAM") { boostRam() }
        installRamGauge(ramBoostBtn)
        val inputsBtn = makeTopIconOnlyButton(R.drawable.ic_line_input, "Inputs (HDMI / TV)") { appRepo.openInputs() }
        rightCluster.addView(ramBoostBtn, iconButtonParams(6f))
        rightCluster.addView(inputsBtn, iconButtonParams(8f))
        rightCluster.addView(statusChip, marginEndParams(6f))
        rightCluster.addView(clockText)
        bar.addView(rightCluster, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL))

        return bar
    }

    /** The Status chip's sheet: AdBlock, motion, Theme and notes (Inputs and RAM Boost have their own buttons). */
    private fun showStatusSheet(focusRow: Int = 0) {
        // A sheet opened from here comes back here, on the same row, with BACK.
        fun child(row: Int, show: () -> Unit) {
            show()
            sheetBack = { showStatusSheet(row) }
        }
        val blocked = lastAdBlockResult?.let { "  (${it.blockedCount} of ${it.totalTested})" } ?: ""
        val rows = listOf(
            Triple(R.drawable.ic_line_tune, "Picture & sound modes   ›") {
                if (!RemoteButtonService.showPictureModePopup(onBack = { showStatusSheet(0) })) showGlassActionSheet(
                    heading = "Picture modes need Accessibility ON",
                    accent = LiquidTheme.FOCUS_PRIMARY,
                    returnFocus = statusChip,
                    actions = listOf("Open Accessibility" to { appRepo.openSettingsSection("SETTINGS_ACCESSIBILITY") }, "Close" to {})
                )
            },
            // "›" = opens another sheet; Motion switches in place, so it says that instead.
            Triple(R.drawable.ic_line_shield, "Ad blocking: ${AdBlockController.currentLabel(this)}$blocked   ›") { child(1) { showAdBlockSheet() } },
            Triple(R.drawable.ic_line_movie, "Motion: ${cinemaBtn.text}  (OK to switch)") { toggleCinemaMode() },
            Triple(R.drawable.ic_line_palette, "Theme: ${LiquidTheme.preset.label}   ›") { child(3) { showThemeChooser() } },
            Triple(R.drawable.ic_line_notes, "Jarvis & Friday: what they did   ›") { child(4) { showAgentNotebookSheet() } },
            Triple(R.drawable.ic_line_settings, "Set up this TV   ›") { startActivity(Intent(this, SetupActivity::class.java)) },
            Triple(R.drawable.ic_line_close, "Close") {}
        )
        showGlassActionSheet(
            heading = "TV Status",
            accent = LiquidTheme.FOCUS_PRIMARY,
            returnFocus = statusChip,
            initialFocusIdx = focusRow,
            actions = rows.map { (_, label, fn) -> label to fn },
            icons = rows.map { it.first }
        )
    }

    private fun makeTopIconButton(label: String, accent: Int, onClick: () -> Unit): TextView {
        return com.liquidtv.launcher.ui.InkTextView(this).apply {
            text = label
            textSize = LiquidTheme.Type.LABEL
            maxLines = 1
            isSingleLine = true
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            LiquidTheme.legible(this)
            isFocusable = true
            isClickable = true
            background = topButtonBackground(accent)
            setPadding(LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 6f))
            setOnFocusChangeListener { v, f ->
                LiquidTheme.applyFocusSpring(v, f, 1.15f, 2f)
            }
            setOnClickListener { onClick() }
        }
    }

    /** Top-bar button background: the accent tints it at rest; focus is the shared white pill. */
    private fun topButtonBackground(restAccent: Int) = LiquidTheme.focusStateBackground(
        LiquidTheme.glassDrawable(this, 18f, false, restAccent),
        LiquidTheme.buttonFocusPill(this, 18f)
    )

    /** A round top-bar button holding only a line icon (size comes from [iconButtonParams]). */
    private fun makeTopIconOnlyButton(iconRes: Int, description: String, onClick: () -> Unit): TextView {
        return makeTopIconButton("", LiquidTheme.ACCENT_CYAN, onClick).apply {
            contentDescription = description
            setIconOnly(this, iconRes)
            // An icon alone does not say what it does: its name shows under it while focused.
            setOnFocusChangeListener { v, f ->
                LiquidTheme.applyFocusSpring(v, f, 1.15f, 2f)
                if (f) showIconTip(v) else hideIconTip(v)
            }
        }
    }

    private var iconTip: TextView? = null

    private fun showIconTip(anchor: View) {
        val label = anchor.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: return
        val tip = iconTip ?: TextView(this).apply {
            textSize = LiquidTheme.Type.LABEL
            typeface = LiquidTheme.labelFont(bold = true)
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            background = LiquidTheme.tintedGlass(this@MainActivity, 10f)
            setPadding(LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 4f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 4f))
            LiquidTheme.legible(this)
            rootFrame.addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            iconTip = this
        }
        tip.text = label
        tip.tag = anchor
        tip.alpha = 0f
        tip.visibility = View.VISIBLE
        tip.post {
            if (tip.tag !== anchor) return@post
            val a = IntArray(2).also { anchor.getLocationInWindow(it) }
            val r = IntArray(2).also { rootFrame.getLocationInWindow(it) }
            val x = (a[0] - r[0] + anchor.width / 2 - tip.width / 2).coerceIn(LiquidTheme.dp(this, 8f), rootFrame.width - tip.width - LiquidTheme.dp(this, 8f))
            tip.translationX = x.toFloat()
            tip.translationY = (a[1] - r[1] + anchor.height + LiquidTheme.dp(this, 8f)).toFloat()
            tip.animate().alpha(1f).setDuration(LiquidTheme.Motion.FAST).start()
            // The name is a reminder, not a fixture: it fades after a second (owner's request).
            tip.postDelayed({
                if (tip.tag === anchor) tip.animate().alpha(0f).setDuration(LiquidTheme.Motion.FAST).withEndAction {
                    if (tip.tag === anchor) { tip.tag = null; tip.visibility = View.GONE }
                }.start()
            }, ICON_TIP_VISIBLE_MS)
        }
    }

    private fun hideIconTip(anchor: View) {
        val tip = iconTip ?: return
        if (tip.tag === anchor) {
            tip.tag = null
            tip.animate().cancel()
            tip.visibility = View.GONE
        }
    }

    private fun setIconOnly(btn: TextView, iconRes: Int) {
        btn.text = ""
        val pad = LiquidTheme.dp(this, (ICON_BUTTON_DP - ICON_DP) / 2f)
        btn.setPadding(pad, 0, pad, 0)
        btn.gravity = Gravity.CENTER_VERTICAL
        setLineIcon(btn, iconRes, ICON_DP)
        btn.compoundDrawablePadding = 0
    }

    private fun iconButtonParams(marginEndDp: Float): LinearLayout.LayoutParams {
        val size = LiquidTheme.dp(this, ICON_BUTTON_DP)
        return LinearLayout.LayoutParams(size, size).apply {
            marginEnd = LiquidTheme.dp(this@MainActivity, marginEndDp)
        }
    }

    /** Wi-Fi bars from the live connection; red and crossed out when there is no internet. */
    @Suppress("DEPRECATION")
    private fun refreshNetworkIcon() {
        if (!::wifiBtn.isInitialized) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val online = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val (icon, label) = when {
            caps == null -> R.drawable.ic_line_wifi_off to "No network"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> R.drawable.ic_line_ethernet to "Ethernet"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> {
                val rssi = getSystemService(android.net.wifi.WifiManager::class.java)?.connectionInfo?.rssi ?: -100
                when (android.net.wifi.WifiManager.calculateSignalLevel(rssi, 3)) {
                    0 -> R.drawable.ic_line_wifi_1 to "Wi-Fi: weak signal"
                    1 -> R.drawable.ic_line_wifi_2 to "Wi-Fi: good signal"
                    else -> R.drawable.ic_line_wifi_3 to "Wi-Fi: strong signal"
                }
            }
            else -> R.drawable.ic_line_wifi_3 to "Connected"
        }
        val shownIcon = if (caps != null && !online) R.drawable.ic_line_wifi_off else icon
        wifiBtn.setTextColor(if (online) LiquidTheme.TEXT_PRIMARY else LiquidTheme.ACCENT_ROSE)
        setLineIcon(wifiBtn, shownIcon, ICON_DP)
        wifiBtn.compoundDrawablePadding = 0
        wifiBtn.contentDescription = if (caps != null && !online) "$label, no internet" else label
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                runOnUiThread { refreshNetworkIcon() }
            }
            override fun onLost(network: android.net.Network) {
                runOnUiThread { refreshNetworkIcon() }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    /**
     * Status chip: shield, or a warning when ad blocking is off, plus a small dot when something
     * needs attention (ad blocking off, or memory low).
     */
    private fun refreshStatusChip() {
        if (!::statusChip.isInitialized) return
        val adOff = AdBlockController.currentProfile(this) == AdBlockProfile.OFF
        val lowRam = appRepo.isMemoryLow()
        setLineIcon(statusChip, if (adOff) R.drawable.ic_line_warning else R.drawable.ic_line_shield)
        val start = statusChip.compoundDrawablesRelative[0]
        val dot = if (adOff || lowRam) {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (adOff) LiquidTheme.ACCENT_ROSE else LiquidTheme.ACCENT_GOLD)
                val d = LiquidTheme.dp(this@MainActivity, 8f)
                setBounds(0, 0, d, d)
            }
        } else null
        statusChip.setCompoundDrawablesRelative(start, null, dot, null)
        statusChip.contentDescription = when {
            adOff && lowRam -> "Status: ad blocking off, memory low"
            adOff -> "Status: ad blocking off"
            lowRam -> "Status: memory low"
            else -> "Status"
        }
    }

    private fun marginEndParams(dp: Float): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = LiquidTheme.dp(this@MainActivity, dp)
        }
    }

    private fun pageFor(tab: Tab): View = when (tab) {
        Tab.FOR_YOU -> forYouPage
        Tab.TRENDING -> trendingPage
        Tab.APPS -> appsPage
        Tab.LIVE -> livePage
    }

    /** The pages built so far (For You always; the others once their tab has opened). */
    private fun builtPages(): List<View> = buildList {
        add(forYouPage)
        if (::trendingPage.isInitialized) add(trendingPage)
        if (::appsPage.isInitialized) add(appsPage)
        if (::livePage.isInitialized) add(livePage)
    }

    /** Builds a tab's page the first time it is needed, filled with the data already loaded. */
    private fun ensurePage(tab: Tab): View {
        when (tab) {
            Tab.FOR_YOU -> Unit
            Tab.TRENDING -> if (!::trendingPage.isInitialized) {
                trendingPage = buildTrendingPage()
                attachLazyPage(trendingPage)
                useLabelFonts(trendingStage)
                // Not updateTrendingSpotlight(): opening the tab must not swap the wallpaper.
                updateSpotlightStage(trendingStage, catalog.getTrendingSpotlight(), updateGlobalBackdrop = false)
                fillTrendingRows()
                selectTrendingFilter(activeTrendingFilter, animated = false)
            }
            Tab.APPS -> if (!::appsPage.isInitialized) {
                appsPage = buildAppsPage()
                attachLazyPage(appsPage)
            }
            Tab.LIVE -> if (!::livePage.isInitialized) {
                livePage = buildLiveTvPage()
                attachLazyPage(livePage)
                if (LiveTvRepository.channels.isNotEmpty()) selectLiveFilter(activeLiveFilter, animated = false)
            }
        }
        return pageFor(tab)
    }

    /** Adds a page built later under the shade below the top bar, styled like the rest. */
    private fun attachLazyPage(page: View) {
        page.visibility = View.GONE
        LiquidTheme.applyNewYorkTree(page)
        LiquidTheme.legibleTree(page)
        pageHost.addView(page, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** The hero's meta line and synopsis in sans: easier to read small, from across the room. */
    private fun useLabelFonts(st: SpotlightStage) {
        st.meta.typeface = LiquidTheme.labelFont(bold = true)
        st.synopsis.typeface = LiquidTheme.labelFont()
    }

    private fun selectTab(tab: Tab, animated: Boolean) {
        val prev = activeTab
        activeTab = tab
        val incoming = ensurePage(tab)
        val outgoing = ensurePage(prev)
        val pages = builtPages()

        if (!animated || prev == tab) {
            for (p in pages) {
                p.animate().cancel()
                p.visibility = if (p === incoming) View.VISIBLE else View.GONE
                p.translationX = 0f
                p.alpha = 1f
            }
        } else {
            val dir = if (tab.ordinal > prev.ordinal) 1f else -1f
            val shift = LiquidTheme.dpF(this, 48f)

            for (p in pages) {
                if (p !== incoming && p !== outgoing) {
                    p.animate().cancel()
                    p.visibility = View.GONE
                    p.translationX = 0f
                    p.alpha = 1f
                }
            }

            outgoing.animate().cancel()
            incoming.animate().cancel()
            outgoing.visibility = View.GONE
            outgoing.translationX = 0f

            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            incoming.translationX = dir * shift
            incoming.animate()
                .translationX(0f)
                .setDuration(LiquidTheme.Motion.FAST)
                .setInterpolator(appleEase)
                .start()
        }

        styleTabButtons()
        slidePillToTab(tab, animated)
        if (tab == Tab.APPS) {
            appsPage.post {
                styleCatButtons()
                appCatButtons[activeAppCategory]?.let { slideCapsulePill(slidingCatPill, it, 200L, animated = false) }
            }
        } else if (tab == Tab.TRENDING) {
            trendingPage.post {
                styleTrendingFilterButtons()
                trendingFilterButtons[activeTrendingFilter]?.let { slideCapsulePill(slidingTrendingPill, it, 200L, animated = false) }
            }
        } else if (tab == Tab.LIVE) {
            if (LiveTvRepository.channels.isEmpty()) loadLiveChannels(forceRefresh = false)
            // The list is shared by the whole app: a new launcher window (after Home or a restart of
            // the screen) found it already loaded and never filled its own grid, so it showed
            // "Loading channels…" for good.
            else if (::liveAdapter.isInitialized && liveAdapter.itemCount == 0 && liveSearchQuery == null) selectLiveFilter(activeLiveFilter, animated = false)
            livePage.post {
                styleLiveFilterButtons()
                styleLiveSearchButton()
                styleLiveScopeButton()
                liveFilterButtons[activeLiveFilter]?.let { slideCapsulePill(slidingLivePill, it, 200L, animated = false) }
            }
        }
    }

    private fun slidePillToTab(tab: Tab, animated: Boolean) {
        val targetBtn = tabButtons[tab] ?: return
        slideCapsulePill(slidingTabPill, targetBtn, 220L, animated)
    }

    private fun slideCapsulePill(pill: View, target: View, durationMs: Long, animated: Boolean) {
        target.post {
            val targetX = target.left.toFloat()
            val targetW = target.width
            val targetH = target.height
            if (targetW <= 0 || targetH <= 0) return@post

            pill.animate().cancel()
            val prevW = (pill.width.takeIf { it > 0 } ?: pill.layoutParams.width).coerceAtLeast(1)
            val lp = pill.layoutParams
            val sizeChanged = lp.width != targetW || lp.height != targetH
            if (sizeChanged) {
                lp.width = targetW
                lp.height = targetH
                pill.layoutParams = lp
            }
            if (!animated) {
                pill.pivotX = 0f
                pill.scaleX = 1f
                pill.translationX = targetX
            } else {
                pill.pivotX = 0f
                pill.scaleX = (prevW.toFloat() / targetW.toFloat()).coerceIn(0.4f, 2.5f)
                pill.animate()
                    .translationX(targetX)
                    .scaleX(1f)
                    .setDuration(durationMs)
                    .setInterpolator(appleEase)
                    .start()
            }
        }
    }

    private fun <T> styleSlidingGroup(
        buttons: Map<T, TextView>,
        active: T,
        slidingPill: View,
        cornerDp: Float,
        accent: Int
    ) {
        for ((key, btn) in buttons) {
            val selected = key == active
            val focused = btn.hasFocus()
            // Focus: the shared white pill with black text (the open one keeps its tint below).
            btn.background = if (focused) LiquidTheme.buttonFocusPill(this, cornerDp) else null
            btn.setTypeface(LiquidTheme.labelFont(bold = selected || focused))
            LiquidTheme.applyFocusSpring(btn, focused, 1.16f, 2f)
            LiquidTheme.inkFocused(btn, focused, if (selected) LiquidTheme.TEXT_PRIMARY else LiquidTheme.TILE_LABEL)
        }
        // Keep the sliding backdrop pill strictly underneath the text row so labels never vanish
        slidingPill.translationZ = 0f
        // The open page / filter keeps its accent tint, so it stays obvious after focus moves
        // down into the page (it used to be the same plain glass as every other button).
        slidingPill.background = LiquidTheme.selectedPill(this, cornerDp)
    }

    private val filterSwitchHandler = Handler(Looper.getMainLooper())
    private var pendingFilter: Pair<View, () -> Unit>? = null

    /**
     * Filters, like the tabs, change the page only once the remote rests on one: moving along them
     * (or passing through on the way up) used to switch the rows on every step.
     */
    private fun switchFilterAfterRest(btn: View, wanted: Boolean, select: () -> Unit) {
        if (wanted) {
            cancelFilterSwitch()
            pendingFilter = btn to select
            filterSwitchHandler.postDelayed({ flushPendingFilter() }, TAB_SWITCH_DELAY_MS)
        } else if (pendingFilter?.first === btn) cancelFilterSwitch()
    }

    private fun cancelFilterSwitch() {
        filterSwitchHandler.removeCallbacksAndMessages(null)
        pendingFilter = null
    }

    /** Applies the filter focus is resting on now; false when none was waiting. */
    private fun flushPendingFilter(): Boolean {
        val (btn, select) = pendingFilter ?: return false
        cancelFilterSwitch()
        if (!btn.isFocused) return false
        select()
        return true
    }

    /** Selects the tab that focus is resting on, if its delayed switch hasn't run yet. */
    private fun flushPendingTab() {
        tabSwitchHandler.removeCallbacksAndMessages(null)
        val tab = pendingTab ?: return
        pendingTab = null
        if (tabButtons[tab]?.isFocused == true && activeTab != tab) selectTab(tab, animated = true)
    }

    /**
     * Entering the tab group from a side button (Gemini on the left, Status on the right) lands
     * on the selected tab, not on the nearest one, which would switch the page.
     */
    private fun focusActiveTabWhenEnteringTabs(direction: Int): Boolean {
        val current = currentFocus ?: return false
        if (tabButtons.values.any { it === current }) return false
        if (!::topBar.isInitialized || !isInside(current, topBar)) return false
        val next = nextInTopBar(current, direction) ?: return false
        if (tabButtons.values.none { it === next }) return false
        val active = tabButtons[activeTab] ?: return false
        if (next === active) return false
        active.requestFocus()
        return true
    }

    private fun nextInTopBar(current: View, direction: Int): View? =
        android.view.FocusFinder.getInstance().findNextFocus(topBar as ViewGroup, current, direction)

    /**
     * LEFT and RIGHT in the top bar stay in the top bar. Android looks for the nearest view at the
     * same height, and a row of a scrolled grid reaches up behind the bar, unseen: RIGHT from the
     * "Live TV" tab went into the channels instead of on to the next button.
     */
    private fun moveAlongTopBar(direction: Int): Boolean {
        val current = currentFocus ?: return false
        if (!::topBar.isInitialized || !isInside(current, topBar)) return false
        val next = current.focusSearch(direction)
        if (next == null || isInside(next, topBar)) return false
        nextInTopBar(current, direction)?.requestFocus()
        return true
    }

    private fun styleTabButtons() {
        styleSlidingGroup(tabButtons, activeTab, slidingTabPill, 18f, LiquidTheme.ACCENT_CYAN)
    }

    private fun buildForYouPage(): ScrollView {
        val scroll = com.liquidtv.launcher.ui.PageScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(LiquidTheme.dp(context, PAGE_SIDE_DP), 0, LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 32f))
        }

        // 0. Personal greeting line
        greetingText = TextView(this).apply {
            textSize = LiquidTheme.Type.TITLE
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            // A strong shadow: this line sits on the wallpaper itself, which can be a bright photo.
            setShadowLayer(12f, 0f, 2f, 0xF0000000.toInt())
            text = greetingLine()
        }
        col.addView(greetingText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = LiquidTheme.dp(this@MainActivity, 10f)
        })

        // 1. Live Internet-Trending Shows & Movies Spotlight
        val (heroCard, heroRefs) = buildSpotlightCard(matchPrefix = "INTERNET_TREND", accentStroke = LiquidTheme.ACCENT_CYAN)
        heroStage = heroRefs
        heroCardView = heroCard
        // Same height as the Trending hero, so the next row peeks in above the fold.
        col.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LiquidTheme.dp(this, 206f)))

        // 2. Pinned Apps Dock + Live Subscription Expiry Countdown Pill
        val pinnedHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        pinnedHeaderRow.addView(
            sectionHeader("Pinned Apps"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        // Days left already show on each app tile; this pill only opens the plans sheet.
        subscriptionsPill = makeTopIconButton(SUBSCRIPTIONS_PILL_TEXT, LiquidTheme.ACCENT_GOLD) {
            showSubscriptionsSheet()
        }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        setLineIcon(subscriptionsPill, R.drawable.ic_line_ticket)
        // Jarvis & Friday notes moved to the Status sheet (they aren't about pinned apps).
        pinnedHeaderRow.addView(subscriptionsPill)
        // Full width, so "Subscriptions" sits at the right end instead of right after the heading.
        col.addView(pinnedHeaderRow, sectionHeaderParams(14f).apply { width = ViewGroup.LayoutParams.MATCH_PARENT })

        val dockRv = horizontalRecycler()
        dockAdapter = AppTileAdapter(
            compactDock = true,
            prefs = prefs,
            onClickApp = { app, view ->
                if (app.packageName == MANAGE_PINS_PKG) showManagePinsSheet() else launchAppWithGenie(app.packageName, view)
            },
            onLongClickApp = { if (it.packageName == MANAGE_PINS_PKG) showManagePinsSheet() else showAppActions(it) }
        )
        dockRv.adapter = dockAdapter
        // Close under its heading (6dp, not 12dp) so "Pinned Apps" reads as this row's title
        // rather than floating between the hero and the tiles.
        dockRv.setPadding(dockRv.paddingLeft, LiquidTheme.dp(this, 6f), dockRv.paddingRight, dockRv.paddingBottom)
        col.addView(dockRv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Down from the hero's buttons lands on the pinned apps right below, not on the
        // "Subscriptions" pill at the far right (the nearest view by distance, so focus jumped across).
        dockRv.id = View.generateViewId()
        (heroStage.playBtn.parent as? ViewGroup)?.let { row ->
            for (i in 0 until row.childCount) row.getChildAt(i).nextFocusDownId = dockRv.id
        }

        // 2.5 Gemini's daily picks, learned from what the user actually watches
        picksAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { userFocusHero(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        picksSection = buildTrendingSection("✦  Gemini's Picks for Today", picksAdapter, 12f)
        picksSection.visibility = View.GONE
        col.addView(picksSection)

        // 2.6 Recently played from this launcher, to jump straight back in
        recentAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { userFocusHero(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) }, showMatch = false)
        recentSection = buildTrendingSection("Recently Played", recentAdapter, 18f, R.drawable.ic_line_history)
        recentSection.visibility = View.GONE
        col.addView(recentSection)

        // 3. My Watchlist Row (Persistent User Favorites)
        watchlistAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { userFocusHero(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        watchlistSection = buildTrendingSection("★  My Watchlist", watchlistAdapter, 18f)
        col.addView(watchlistSection)
        scroll.sections = listOfNotNull(greetingText, pinnedHeaderRow, picksSection, recentSection, watchlistSection)

        // Genre rows were removed at the user's request: For You now shows only the hero,
        // pinned apps, Gemini's daily picks and the watchlist. (Their four hidden adapters, still
        // filled on every refresh though never shown, are gone too.)

        scroll.addView(col)
        return scroll
    }

    private fun buildTrendingSection(title: String, adapter: MediaCardAdapter, topDp: Float, icon: Int? = null): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(sectionHeader(title, icon), sectionHeaderParams(topDp))
            val rv = horizontalRecycler()
            // Poster rows share one pool of cards and keep only a few spare cards each.
            rv.setRecycledViewPool(posterPool)
            rv.setItemViewCacheSize(3)
            rv.adapter = adapter
            addView(rv)
        }
    }

    /**
     * Trending Now Hub (Movies, TV Shows & Web Series) with sliding sub-filter capsule.
     */
    private fun buildTrendingPage(): ScrollView {
        val scroll = com.liquidtv.launcher.ui.PageScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 8f), LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 32f))
        }

        // 1. Trending Now Liquid Glass Spotlight
        val (spotCard, spotRefs) = buildSpotlightCard(matchPrefix = "TRENDING_NOW", accentStroke = 0xFF818CF8.toInt())
        trendingStage = spotRefs
        trendingCardView = spotCard
        col.addView(spotCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LiquidTheme.dp(this, 206f)))

        // 2. Sliding Trending Filter Capsule (All / TV & Web Series / Movies)
        val filterCapsule = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            background = LiquidTheme.glassDrawable(context, 18f, false, 0xFF4F46E5.toInt())
            val p = LiquidTheme.dp(context, 4f)
            setPadding(p, p, p, p)
        }
        slidingTrendingPill = View(this).apply {
            background = if (LiquidTheme.isJetBlack) {
                LiquidTheme.glassDrawable(context, 14f, true, LiquidTheme.ACCENT_CYAN)
            } else {
                LiquidTheme.glassDrawable(context, 14f, true, 0xFFFFFFFF.toInt())
            }
        }
        filterCapsule.addView(slidingTrendingPill, FrameLayout.LayoutParams(LiquidTheme.dp(this, 100f), LiquidTheme.dp(this, 28f)))

        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            translationZ = 24f
        }
        for (flt in TrendingFilter.values()) {
            // Thin divider between the content filters and the platform filters.
            if (flt == TrendingFilter.NETFLIX) {
                filterRow.addView(View(this).apply {
                    setBackgroundColor(if (LiquidTheme.isJetBlack) 0x4DFFFFFF else 0x40000000)
                }, LinearLayout.LayoutParams(LiquidTheme.dp(this, 1f), LiquidTheme.dp(this, 16f)).apply {
                    marginStart = LiquidTheme.dp(this@MainActivity, 6f)
                    marginEnd = LiquidTheme.dp(this@MainActivity, 6f)
                })
            }
            val btn = TextView(this).apply {
                text = flt.label
                textSize = LiquidTheme.Type.LABEL
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isFocusable = true
                isClickable = true
                setPadding(LiquidTheme.dp(context, 14f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 14f), LiquidTheme.dp(context, 6f))
                setOnFocusChangeListener { _, hasFocus ->
                    switchFilterAfterRest(this, hasFocus && activeTrendingFilter != flt) { selectTrendingFilter(flt, animated = true) }
                    styleTrendingFilterButtons()
                }
                setOnClickListener { cancelFilterSwitch(); selectTrendingFilter(flt, animated = true) }
            }
            trendingFilterButtons[flt] = btn
            filterRow.addView(btn)
        }
        filterCapsule.addView(filterRow)
        col.addView(filterCapsule, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 10f)
        })

        // 3. Filterable Trending Sections
        trendingSeriesAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { updateTrendingSpotlight(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        trendingSeriesSection = buildTrendingSection("Trending TV Shows & Web Series", trendingSeriesAdapter, 12f, R.drawable.ic_line_trending)
        col.addView(trendingSeriesSection)

        trendingMoviesAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { updateTrendingSpotlight(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        trendingMoviesSection = buildTrendingSection("Trending Movies", trendingMoviesAdapter, 12f, R.drawable.ic_line_movie)
        col.addView(trendingMoviesSection)

        trendingSciFiAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { updateTrendingSpotlight(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        trendingSciFiSection = buildTrendingSection("Trending Sci-Fi & Thrillers", trendingSciFiAdapter, 12f, R.drawable.ic_line_trending)
        col.addView(trendingSciFiSection)

        trendingActionAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { updateTrendingSpotlight(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        trendingActionSection = buildTrendingSection("Trending Action & Superheroes", trendingActionAdapter, 12f, R.drawable.ic_line_trending)
        col.addView(trendingActionSection)

        trendingPlatformAdapter = MediaCardAdapter(scope, catalog, artworkLoader, { updateTrendingSpotlight(it) }, { item, view -> launchMediaWithGenie(item, view) }, { showMediaActions(it) })
        trendingPlatformSection = buildTrendingSection("Curated Highlights", trendingPlatformAdapter, 12f, R.drawable.ic_line_trending)
        trendingPlatformSection.visibility = View.GONE
        col.addView(trendingPlatformSection)
        scroll.sections = listOf(
            spotCard, filterCapsule, trendingSeriesSection, trendingMoviesSection,
            trendingSciFiSection, trendingActionSection, trendingPlatformSection
        )

        scroll.addView(col)
        return scroll
    }

    private fun selectTrendingFilter(filter: TrendingFilter, animated: Boolean) {
        activeTrendingFilter = filter
        // Not built yet: the filter is applied when the Trending page is built.
        if (!::trendingSeriesSection.isInitialized) return
        val isPlatformMode = filter == TrendingFilter.INDIAN ||
            filter == TrendingFilter.NETFLIX ||
            filter == TrendingFilter.PRIME ||
            filter == TrendingFilter.HOTSTAR

        trendingSeriesSection.visibility = if (filter == TrendingFilter.ALL || filter == TrendingFilter.SERIES) View.VISIBLE else View.GONE
        trendingMoviesSection.visibility = if (filter == TrendingFilter.ALL || filter == TrendingFilter.MOVIES) View.VISIBLE else View.GONE
        trendingSciFiSection.visibility = if (filter == TrendingFilter.ALL) View.VISIBLE else View.GONE
        trendingActionSection.visibility = if (filter == TrendingFilter.ALL) View.VISIBLE else View.GONE
        trendingPlatformSection.visibility = if (isPlatformMode) View.VISIBLE else View.GONE

        if (isPlatformMode) {
            val (heading, items) = when (filter) {
                TrendingFilter.INDIAN -> "Indian Picks & Web Originals" to catalog.getIndianPicks()
                TrendingFilter.NETFLIX -> "Trending on Netflix" to catalog.getTrendingByPlatform(Platform.NETFLIX)
                TrendingFilter.PRIME -> "Trending on Prime Video" to catalog.getTrendingByPlatform(Platform.PRIME)
                TrendingFilter.HOTSTAR -> "Trending on JioHotstar" to catalog.getTrendingByPlatform(Platform.HOTSTAR)
                else -> "" to emptyList()
            }
            (trendingPlatformSection.getChildAt(0) as? TextView)?.text = heading
            // The first title goes to the spotlight, so the row starts with the next one.
            items.firstOrNull()?.let { updateTrendingSpotlight(it) }
            trendingPlatformAdapter.submit(items.drop(1))
        }
        styleTrendingFilterButtons()
        val target = trendingFilterButtons[filter] ?: return
        slideCapsulePill(slidingTrendingPill, target, 200L, animated)
    }

    private fun styleTrendingFilterButtons() {
        if (!::slidingTrendingPill.isInitialized) return
        styleSlidingGroup(trendingFilterButtons, activeTrendingFilter, slidingTrendingPill, 14f, LiquidTheme.ACCENT_CYAN)
    }

    private fun buildSpotlightCard(matchPrefix: String, accentStroke: Int): Pair<LinearLayout, SpotlightStage> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            background = LiquidTheme.glassDrawable(context, 24f, false, accentStroke)
            val pad = LiquidTheme.dp(context, 16f)
            setPadding(pad, pad, pad, pad)
        }

        val leftInfo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val badges = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val platformPill = TextView(this).apply {
            textSize = LiquidTheme.Type.CAPTION
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 3f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 3f))
        }
        val matchPill = TextView(this).apply {
            textSize = LiquidTheme.Type.CAPTION
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            LiquidTheme.legible(this)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 3f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 3f))
            background = LiquidTheme.glassDrawable(context, 10f)
            tag = matchPrefix
        }
        badges.addView(platformPill)
        badges.addView(matchPill, marginEndParams(8f).apply { marginStart = LiquidTheme.dp(this@MainActivity, 8f) })
        leftInfo.addView(badges)

        val title = TextView(this).apply {
            textSize = LiquidTheme.Type.DISPLAY
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            LiquidTheme.legible(this)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        leftInfo.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 8f)
        })

        val meta = TextView(this).apply {
            textSize = LiquidTheme.Type.LABEL
            // Neutral, so blue stays the colour of focus and buttons.
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            LiquidTheme.legible(this)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        leftInfo.addView(meta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 4f)
        })

        val synopsis = TextView(this).apply {
            textSize = LiquidTheme.Type.BODY
            setTextColor(if (LiquidTheme.isJetBlack) 0xFFE9EAF0.toInt() else LiquidTheme.TEXT_SECONDARY)
            LiquidTheme.legible(this)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        leftInfo.addView(synopsis, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 8f)
        })

        lateinit var refs: SpotlightStage
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        val playBtn = makeHeroButton("▶  Play Now", true) {
            refs.currentItem?.let { launchMediaWithGenie(it, refs.playBtn) }
        }
        val trailerBtn = makeHeroButton("▶  Trailer", false) {
            refs.currentItem?.let { launchTrailerWithGenie(it, refs.trailerBtn) }
        }
        val watchlistBtn = makeHeroButton("＋  Watchlist", false) {
            refs.currentItem?.let { toggleWatchlistItem(it) }
        }
        // "Already watched" replaces the Gemini shortcut (Gemini stays in the top bar).
        // One press arms a 5-second Undo on the same button; the title is hidden when it runs out.
        lateinit var geminiShortcutBtn: TextView
        geminiShortcutBtn = makeHeroButton(WATCHED_LABEL, false) {
            if (isUndoArmedOn(geminiShortcutBtn)) {
                cancelPendingUndo()
            } else {
                refs.currentItem?.let { item -> armUndo(geminiShortcutBtn, WATCHED_LABEL) { markAlreadyWatched(item) } }
            }
        }

        // The synopsis on the card is cut to two lines: this opens the whole story to read.
        lateinit var detailsBtn: TextView
        detailsBtn = makeHeroButton("ⓘ  Details", false) {
            refs.currentItem?.let { showMediaDetails(it, detailsBtn) }
        }

        // Five buttons on one line: a little less padding each, never wrapped.
        listOf(playBtn, detailsBtn, trailerBtn, watchlistBtn, geminiShortcutBtn).forEach { b ->
            b.maxLines = 1
            b.setPadding(LiquidTheme.dp(this, 10f), b.paddingTop, LiquidTheme.dp(this, 10f), b.paddingBottom)
        }
        actionRow.addView(playBtn, marginEndParams(6f))
        actionRow.addView(detailsBtn, marginEndParams(6f))
        actionRow.addView(trailerBtn, marginEndParams(6f))
        actionRow.addView(watchlistBtn, marginEndParams(6f))
        actionRow.addView(geminiShortcutBtn)
        // 10dp between the synopsis and the buttons: the synopsis takes all spare height, so
        // without this the buttons sat ~4dp under its second line.
        leftInfo.addView(actionRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 10f)
        })

        card.addView(leftInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        val posterFrame = FrameLayout(this).apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, LiquidTheme.dpF(context, 18f))
                }
            }
        }
        val poster = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        posterFrame.addView(poster, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val topRim = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = LiquidTheme.dpF(context, 18f)
                setColor(Color.TRANSPARENT)
                setStroke(LiquidTheme.dp(context, 1f), if (LiquidTheme.isJetBlack) 0x30FFFFFF else 0x80FFFFFF.toInt())
            }
        }
        posterFrame.addView(topRim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        card.addView(posterFrame, LinearLayout.LayoutParams(LiquidTheme.dp(this, 328f), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = LiquidTheme.dp(this@MainActivity, 16f)
        })

        refs = SpotlightStage(poster, platformPill, matchPill, title, meta, synopsis, playBtn, trailerBtn, watchlistBtn)
        return card to refs
    }

    private fun makeHeroButton(
        label: String,
        primary: Boolean,
        scaleTarget: Float = 1.14f,
        onClick: () -> Unit
    ): TextView {
        // Owner's choice (22 Dec): every button, Play Now included, looks the same at rest and
        // turns white with black text and icons only while the remote is on it. [primary] stays
        // for callers; it no longer changes the look.
        @Suppress("UNUSED_VARIABLE") val unused = primary
        return com.liquidtv.launcher.ui.InkTextView(this).apply {
            text = label
            LiquidTheme.stylePill(this, scaleTarget)
            setOnClickListener { onClick() }
        }
    }

    /**
     * Clean Apple Liquid Glass Apps Hub:
     * Sliding Category Filter Capsule + Balanced 5-Column Smooth Glass App Grid.
     */
    private fun buildAppsPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 18f))
        }

        // 1. Header Row: Sliding Category Filter Capsule + Subtle Helper Hint
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val catCapsule = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            background = LiquidTheme.glassDrawable(context, 18f, false, LiquidTheme.ACCENT_CYAN)
            val p = LiquidTheme.dp(context, 4f)
            setPadding(p, p, p, p)
        }
        slidingCatPill = View(this).apply {
            background = if (LiquidTheme.isJetBlack) {
                LiquidTheme.glassDrawable(context, 14f, true, LiquidTheme.ACCENT_CYAN)
            } else {
                LiquidTheme.glassDrawable(context, 14f, true, 0xFFFFFFFF.toInt())
            }
        }
        catCapsule.addView(slidingCatPill, FrameLayout.LayoutParams(LiquidTheme.dp(this, 90f), LiquidTheme.dp(this, 28f), Gravity.START or Gravity.CENTER_VERTICAL))

        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            translationZ = 24f
        }
        for (cat in AppCategory.values()) {
            // Uninstall is a mode, not a filter: it gets its own button at the far right, so
            // moving along the filters never lands in it by accident.
            if (cat == AppCategory.UNINSTALL) continue
            val btn = TextView(this).apply {
                text = cat.label
                textSize = LiquidTheme.Type.LABEL
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isFocusable = true
                isClickable = true
                setPadding(LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 6f))
                setOnFocusChangeListener { _, hasFocus ->
                    switchFilterAfterRest(this, hasFocus && activeAppCategory != cat) { selectAppCategory(cat, animated = true) }
                    styleCatButtons()
                }
                setOnClickListener { cancelFilterSwitch(); selectAppCategory(cat, animated = true) }
                // UP from any category goes back to the "Apps" tab, not to whichever tab is
                // geometrically nearest (that switched the page to For You / Trending).
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
                    if (event.action == KeyEvent.ACTION_DOWN) tabButtons[Tab.APPS]?.requestFocus()
                    true
                }
            }
            appCatButtons[cat] = btn
            catRow.addView(btn)
        }
        catCapsule.addView(catRow)
        headerRow.addView(catCapsule, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        appsHintLabel = TextView(this).apply {
            text = APPS_HINT_TEXT
            textSize = LiquidTheme.Type.LABEL
            setTextColor(LiquidTheme.TEXT_SECONDARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        headerRow.addView(appsHintLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        uninstallAppsButton = TextView(this).apply {
            text = "Uninstall Apps"
            textSize = LiquidTheme.Type.LABEL
            maxLines = 1
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            setPadding(LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 10f))
            setOnFocusChangeListener { _, _ -> styleUninstallButton() }
            // OK turns the mode on; OK again (now "Done") goes back to All Apps.
            setOnClickListener {
                if (activeAppCategory == AppCategory.UNINSTALL) selectAppCategory(AppCategory.ALL, animated = true)
                else selectAppCategory(AppCategory.UNINSTALL, animated = true)
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_DOWN) tabButtons[Tab.APPS]?.requestFocus()
                true
            }
        }
        styleUninstallButton()
        headerRow.addView(uninstallAppsButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = LiquidTheme.dp(this@MainActivity, 12f)
        })
        page.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 2. 5-Column Smooth Glass App Grid
        val rv = RecyclerView(this).apply {
            setUpTileGrid(this)
        }
        appsGridAdapter = AppTileAdapter(
            compactDock = false,
            prefs = prefs,
            onClickApp = { app, view ->
                if (activeAppCategory == AppCategory.UNINSTALL) {
                    confirmUninstallApp(app)
                } else {
                    launchAppWithGenie(app.packageName, view)
                }
            },
            onLongClickApp = { showAppActions(it) }
        )
        rv.adapter = appsGridAdapter
        page.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 10f)
        })

        appsEmptyLabel = TextView(this).apply {
            text = "No apps found in this section"
            textSize = LiquidTheme.Type.BODY
            setTextColor(LiquidTheme.TEXT_MUTED)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        page.addView(appsEmptyLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 24f)
        })

        selectAppCategory(AppCategory.ALL, animated = false)
        return page
    }

    /**
     * Live TV: free channels from the iptv-org lists (github.com/iptv-org/iptv). Filters along the
     * top (a language button, then type filters that scroll, then Search), a grid of logos below; OK
     * plays the channel in VLC (or any installed player).
     */
    private fun buildLiveTvPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            setPadding(LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, PAGE_SIDE_DP), LiquidTheme.dp(context, 18f))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val capsule = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            val p = LiquidTheme.dp(context, 4f)
            setPadding(p, p, p, p)
        }
        slidingLivePill = View(this).apply {
            background = if (LiquidTheme.isJetBlack) {
                LiquidTheme.glassDrawable(context, 14f, true, LiquidTheme.ACCENT_CYAN)
            } else {
                LiquidTheme.glassDrawable(context, 14f, true, 0xFFFFFFFF.toInt())
            }
        }
        capsule.addView(slidingLivePill, FrameLayout.LayoutParams(LiquidTheme.dp(this, 70f), LiquidTheme.dp(this, 28f), Gravity.START or Gravity.CENTER_VERTICAL))
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            translationZ = 24f
        }
        for (f in LiveFilter.values()) {
            val btn = TextView(this).apply {
                text = f.label
                textSize = LiquidTheme.Type.CAPTION
                maxLines = 1
                isSingleLine = true
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isFocusable = true
                isClickable = true
                setPadding(LiquidTheme.dp(context, 8.5f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 8.5f), LiquidTheme.dp(context, 6f))
                setOnFocusChangeListener { _, hasFocus ->
                    switchFilterAfterRest(this, hasFocus && activeLiveFilter != f) { selectLiveFilter(f, animated = true) }
                    styleLiveFilterButtons()
                }
                setOnClickListener {
                    cancelFilterSwitch()
                    // OK on a filter while the list failed to load tries again.
                    if (LiveTvRepository.channels.isEmpty()) loadLiveChannels(forceRefresh = true) else selectLiveFilter(f, animated = true)
                }
                // UP from a filter goes back to the "Live TV" tab, not the nearest tab.
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
                    if (event.action == KeyEvent.ACTION_DOWN) tabButtons[Tab.LIVE]?.requestFocus()
                    true
                }
            }
            liveFilterButtons[f] = btn
            filterRow.addView(btn)
        }
        capsule.addView(filterRow)
        // Language / country choice, apart from the type filters: OK cycles Hindi → All India →
        // India + World, and every filter follows it.
        liveScopeButton = TextView(this).apply {
            maxLines = 1
            textSize = LiquidTheme.Type.LABEL
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            setPadding(LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 10f))
            setOnFocusChangeListener { _, _ -> styleLiveScopeButton() }
            setOnClickListener {
                activeLiveScope = activeLiveScope.next()
                styleLiveScopeButton()
                selectLiveFilter(activeLiveFilter, animated = false)
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_DOWN) tabButtons[Tab.LIVE]?.requestFocus()
                true
            }
        }
        styleLiveScopeButton()
        headerRow.addView(liveScopeButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = LiquidTheme.dp(this@MainActivity, 8f)
        })
        // Clean outer glass capsule around the filter scroller: no blurry fading edge or clipped capsule border.
        val filterScroller = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            isHorizontalFadingEdgeEnabled = false
            clipChildren = true
            clipToPadding = false
            val v = LiquidTheme.dp(context, 4f)
            setPadding(LiquidTheme.dp(context, 4f), v, LiquidTheme.dp(context, 4f), v)
            addView(capsule)
        }
        val filterClip = FrameLayout(this).apply {
            clipChildren = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, LiquidTheme.dpF(context, 18f))
                }
            }
            background = LiquidTheme.glassDrawable(context, 18f, false, LiquidTheme.ACCENT_CYAN)
            addView(filterScroller)
        }
        headerRow.addView(filterClip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Search every channel (Indian and the world's sports and knowledge channels) by name.
        liveSearchButton = TextView(this).apply {
            text = "Search"
            maxLines = 1
            textSize = LiquidTheme.Type.LABEL
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            setPadding(LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 10f))
            setOnFocusChangeListener { _, _ -> styleLiveSearchButton() }
            setOnClickListener { showLiveSearchDialog() }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_DOWN) tabButtons[Tab.LIVE]?.requestFocus()
                true
            }
        }
        styleLiveSearchButton()
        headerRow.addView(liveSearchButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = LiquidTheme.dp(this@MainActivity, 8f)
        })
        liveHintLabel = TextView(this).apply {
            text = "OK to play"
            textSize = LiquidTheme.Type.LABEL
            setTextColor(LiquidTheme.TEXT_SECONDARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        // No room beside the filters and the Search button on a 1280-wide screen: kept for its
        // text, but not shown.
        liveHintLabel.visibility = View.GONE
        headerRow.addView(liveHintLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        page.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        liveGrid = RecyclerView(this).apply {
            setUpTileGrid(this)
        }
        liveAdapter = LiveChannelAdapter(scope) { ch, view -> playLiveChannel(ch, view) }
        liveGrid.adapter = liveAdapter
        page.addView(liveGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 10f)
        })
        liveStatusLabel = TextView(this).apply {
            text = "Loading channels…"
            textSize = LiquidTheme.Type.BODY
            setTextColor(LiquidTheme.TEXT_MUTED)
            gravity = Gravity.CENTER
        }
        page.addView(liveStatusLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 24f)
        })
        return page
    }

    /** The five-column grid of the Apps and Live TV pages. */
    private fun setUpTileGrid(grid: RecyclerView) {
        grid.layoutManager = com.liquidtv.launcher.ui.SteadyGridLayoutManager(this, 5, LiquidTheme.dp(this, 150f))
        grid.clipToPadding = false
        grid.clipChildren = false
        grid.setPadding(0, LiquidTheme.dp(this, 8f), 0, LiquidTheme.dp(this, 16f))
        // Cards scrolled up stop just under the filter bar (they were drawn over it, and its text
        // showed between them). A little room above, and the page's sides, stay open for the
        // focused card, which grows past the grid's own edge.
        val above = LiquidTheme.dp(this, 8f)
        val side = LiquidTheme.dp(this, PAGE_SIDE_DP)
        grid.addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
            v.clipBounds = android.graphics.Rect(-side, -above, right - left + side, bottom - top + side)
        }
    }

    private fun loadLiveChannels(forceRefresh: Boolean) {
        if (liveLoadJob?.isActive == true) return
        // The list also loads before the Live TV page exists (for "Aaj Tak lagao" by voice).
        if (::liveStatusLabel.isInitialized) {
            liveStatusLabel.text = "Loading channels…"
            liveStatusLabel.visibility = View.VISIBLE
        }
        liveLoading = true
        if (::liveAdapter.isInitialized) liveAdapter.showSkeleton(15)
        liveLoadJob = scope.launch {
            try {
                // The saved list first (instant), then the daily refresh from the internet.
                if (!forceRefresh && LiveTvRepository.loadCached(this@MainActivity).isNotEmpty()) {
                    selectLiveFilter(activeLiveFilter, animated = false)
                }
                LiveTvRepository.load(this@MainActivity, forceRefresh)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never crash the launcher over the channel list: the grid shows "Couldn't load channels".
                android.util.Log.w("LiquidTV_Live", "Channel list failed: ${e.message}")
            } finally {
                // Cleared before the grid refreshes: inside this job liveLoadJob is still
                // active, which kept "Loading channels…" up for good when the load failed.
                liveLoading = false
            }
            selectLiveFilter(activeLiveFilter, animated = false)
        }
    }

    private fun styleLiveScopeButton() {
        if (!::liveScopeButton.isInitialized) return
        val b = liveScopeButton
        b.text = activeLiveScope.label
        b.background = if (b.hasFocus()) LiquidTheme.buttonFocusPill(this, 18f)
            else LiquidTheme.glassDrawable(this, 18f, false, LiquidTheme.ACCENT_CYAN)
        LiquidTheme.inkFocused(b, b.hasFocus(), LiquidTheme.TEXT_PRIMARY)
        setLineIcon(b, R.drawable.ic_line_globe)
        b.scaleX = if (b.hasFocus()) 1.06f else 1f
        b.scaleY = b.scaleX
    }

    private fun styleLiveSearchButton() {
        if (!::liveSearchButton.isInitialized) return
        val b = liveSearchButton
        val lit = b.hasFocus() || liveSearchQuery != null
        // While a search is shown the button names it, as the hint beside it may have no room.
        b.text = liveSearchQuery?.take(14) ?: "Search"
        b.background = when {
            b.hasFocus() -> LiquidTheme.buttonFocusPill(this, 18f)
            lit -> LiquidTheme.glassDrawable(this, 18f, true, LiquidTheme.ACCENT_CYAN)
            else -> LiquidTheme.glassDrawable(this, 18f, false, LiquidTheme.ACCENT_CYAN)
        }
        LiquidTheme.inkFocused(b, b.hasFocus(), LiquidTheme.TEXT_PRIMARY)
        setLineIcon(b, R.drawable.ic_line_search)
        b.scaleX = if (b.hasFocus()) 1.06f else 1f
        b.scaleY = b.scaleX
    }

    /** Asks for a channel name with the TV keyboard and shows the matches in the grid. */
    private fun showLiveSearchDialog() {
        val input = android.widget.EditText(this).apply {
            hint = "Channel name, e.g. Discovery, Nat Geo, Aaj Tak"
            setSingleLine()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setText(liveSearchQuery.orEmpty())
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply {
            val p = LiquidTheme.dp(context, 20f)
            setPadding(p, LiquidTheme.dp(context, 8f), p, 0)
            addView(input)
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Search channels")
            .setView(box)
            .setPositiveButton("Search") { _, _ -> runLiveSearch(input.text.toString()) }
            .setNeutralButton("Clear") { _, _ -> runLiveSearch("") }
            .setNegativeButton("Cancel", null)
            .create()
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE || enter) {
                runLiveSearch(input.text.toString())
                dialog.dismiss()
                true
            } else false
        }
        dialog.setOnShowListener {
            input.requestFocus()
            input.postDelayed({
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }, 150)
        }
        dialog.show()
    }

    /** Shows the channels matching [query] in the grid; a blank query goes back to the filter. */
    private fun runLiveSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            liveSearchQuery = null
            selectLiveFilter(activeLiveFilter, animated = false)
            return
        }
        liveSearchQuery = q
        val shown = LiveTvRepository.search(q)
        if (::liveAdapter.isInitialized) {
            liveAdapter.submit(shown) {
                liveGrid.scrollToPosition(0)
                // The results take the focus, so the remote lands on the first match.
                if (shown.isNotEmpty()) liveGrid.post { liveGrid.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
            }
        }
        if (!::liveStatusLabel.isInitialized) return
        liveStatusLabel.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        liveStatusLabel.text = if (LiveTvRepository.channels.isEmpty()) {
            "Couldn't load channels. Check the internet, then press OK on a filter to try again."
        } else {
            "No channel named \"$q\". Try a shorter name."
        }
        liveHintLabel.text = if (shown.isEmpty()) "Search: $q" else "\"$q\": ${shown.size} channels  •  OK to play"
        styleLiveSearchButton()
    }

    private fun selectLiveFilter(filter: LiveFilter, animated: Boolean) {
        // Picking a filter ends a search.
        liveSearchQuery = null
        styleLiveSearchButton()
        activeLiveFilter = filter
        val all = LiveTvRepository.channels
        val shown = all.filter { filter.matches(it, activeLiveScope) }
        if (::liveAdapter.isInitialized) {
            liveAdapter.submit(shown) { liveGrid.scrollToPosition(0) }
            if (liveLoading && all.isEmpty()) liveAdapter.showSkeleton(15)
        }
        if (::liveStatusLabel.isInitialized) {
            liveStatusLabel.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            liveStatusLabel.text = when {
                liveLoading && all.isEmpty() -> "Loading channels…"
                all.isEmpty() -> "Couldn't load channels. Check the internet, then press OK on a filter to try again."
                else -> "No channels here"
            }
        }
        if (::liveHintLabel.isInitialized) {
            liveHintLabel.text = if (shown.isEmpty()) "Free channels from iptv-org" else "${shown.size} channels  •  OK to play"
        }
        styleLiveFilterButtons()
        val target = liveFilterButtons[filter] ?: return
        slideCapsulePill(slidingLivePill, target, 200L, animated)
    }

    private fun styleLiveFilterButtons() {
        if (!::slidingLivePill.isInitialized) return
        styleSlidingGroup(liveFilterButtons, activeLiveFilter, slidingLivePill, 14f, LiquidTheme.ACCENT_CYAN)
    }

    /**
     * Checks the stream first (iptv-org links often die), falls back to the same channel's other
     * stream, then opens it in VLC's player directly (VLC's start screen asks for file access
     * every time and quits on Cancel), else any installed player.
     */
    private fun playLiveChannel(ch: LiveChannel, originView: View?) {
        if (livePlayJob?.isActive == true) return
        Toast.makeText(this, "Opening ${ch.name}…", Toast.LENGTH_SHORT).show()
        livePlayJob = scope.launch {
            val working = LiveTvRepository.firstWorkingStream(ch)
            if (::liveAdapter.isInitialized) liveAdapter.refreshBadges()
            if (working == null) {
                Toast.makeText(this@MainActivity, "${ch.name} is offline right now. Try another channel.", Toast.LENGTH_LONG).show()
                return@launch
            }
            val uri = android.net.Uri.parse(working.streamUrl)
            fun view() = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/*")
                putExtra("title", working.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val attempts = listOf(
                view().setClassName(VLC_PKG, "$VLC_PKG.gui.video.VideoPlayerActivity"),
                view().setPackage(VLC_PKG),
                view()
            )
            genieOverlay.animateLaunch(originView) {
                AutoPictureMode.onLiveChannel(AutoPictureMode.liveKind(ch.group))
                val started = attempts.any { intent ->
                    try {
                        startActivity(intent); true
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!started) {
                    AutoPictureMode.onLiveChannel(null)
                    Toast.makeText(this@MainActivity, "Install VLC to play live channels", Toast.LENGTH_LONG).show()
                } else scheduleAsyncBoost()
            }
        }
    }

    private fun selectAppCategory(cat: AppCategory, animated: Boolean) {
        activeAppCategory = cat
        val filtered = when (cat) {
            AppCategory.ALL -> allApps
            AppCategory.UNINSTALL -> allApps.filter { it.isUninstallable }
            else -> allApps.filter { it.category == cat }
        }
        if (::appsGridAdapter.isInitialized) {
            appsGridAdapter.submit(filtered, uninstallMode = (cat == AppCategory.UNINSTALL))
        }
        if (::appsEmptyLabel.isInitialized) {
            appsEmptyLabel.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            if (cat == AppCategory.UNINSTALL) {
                appsEmptyLabel.text = "No user-installed apps remaining to uninstall"
            } else {
                appsEmptyLabel.text = "No apps in this section"
            }
        }
        if (::appsHintLabel.isInitialized) {
            if (cat == AppCategory.UNINSTALL) {
                appsHintLabel.text = "Select an app to Uninstall  •  System apps hidden"
                appsHintLabel.setTextColor(LiquidTheme.ACCENT_ROSE)
            } else {
                appsHintLabel.text = APPS_HINT_TEXT
                appsHintLabel.setTextColor(LiquidTheme.TEXT_SECONDARY)
            }
        }
        styleCatButtons()
        val target = appCatButtons[cat] ?: return
        slideCapsulePill(slidingCatPill, target, 200L, animated)
    }

    private fun styleCatButtons() {
        // The Apps page is built when its tab first opens; until then there is nothing to style.
        if (!::slidingCatPill.isInitialized) return
        styleSlidingGroup(appCatButtons, activeAppCategory, slidingCatPill, 14f, LiquidTheme.ACCENT_CYAN)
        // In uninstall mode no filter is selected: the pill hides instead of marking the last one.
        slidingCatPill.visibility = if (activeAppCategory == AppCategory.UNINSTALL) View.INVISIBLE else View.VISIBLE
        styleUninstallButton()
    }

    /**
     * A plain glass button at rest (it only switches the grid into a mode; each removal is still
     * confirmed): rose only when focused or while the mode is on, so it no longer shouts on the page.
     */
    private fun styleUninstallButton() {
        if (!::uninstallAppsButton.isInitialized) return
        val b = uninstallAppsButton
        val on = activeAppCategory == AppCategory.UNINSTALL
        b.text = if (on) "✓ Done" else "Uninstall Apps"
        b.background = when {
            b.hasFocus() -> LiquidTheme.buttonFocusPill(this, 18f)
            on -> LiquidTheme.glassDrawable(this, 18f, true, LiquidTheme.ACCENT_ROSE)
            else -> LiquidTheme.glassDrawable(this, 18f, false)
        }
        LiquidTheme.inkFocused(b, b.hasFocus(), if (on) Color.WHITE else LiquidTheme.TEXT_SECONDARY)
        b.scaleX = if (b.hasFocus()) 1.06f else 1f
        b.scaleY = b.scaleX
    }

    private fun sectionHeader(text: String, icon: Int? = null): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = LiquidTheme.Type.BODY
            letterSpacing = 0.01f
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            // Headings sit straight on the wallpaper: the same strong shadow as the greeting.
            if (LiquidTheme.isJetBlack) setShadowLayer(12f, 0f, 2f, 0xF0000000.toInt()) else LiquidTheme.legible(this)
            setLineIcon(this, icon, 17f)
        }
    }

    /**
     * Puts a monochrome line icon (res/drawable/ic_line_*) before a label, tinted like its text.
     * Replaces the colour emoji that used to act as icons and clashed with the glass UI.
     */
    private fun setLineIcon(tv: TextView, iconRes: Int?, sizeDp: Float = 15f) {
        LiquidTheme.lineIcon(tv, iconRes, sizeDp)
    }

    private fun sectionHeaderParams(topDp: Float): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, topDp)
            bottomMargin = LiquidTheme.dp(this@MainActivity, 8f)
        }
    }

    private fun horizontalRecycler(): RecyclerView {
        return RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            // Not a fixed size: the rows wrap their cards' height, and with DiffUtil's item-by-item
            // updates a "fixed size" row never re-measured, so an empty row stayed flat and the
            // cards spilled over the row below.
            setHasFixedSize(false)
            setItemViewCacheSize(6)
            // No change animations: a badge refresh mid-scroll animated tiles out and in, and
            // the one with focus could be removed.
            itemAnimator = null
            clipToPadding = false
            clipChildren = false
            setPadding(0, LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 18f), LiquidTheme.dp(context, 12f))
        }
    }

    private fun updateHero(item: MediaItem) {
        if (heroCardView?.visibility != View.VISIBLE) {
            heroStage.currentItem = item
            backdropView.setAccentColor(item.accentColor)
            return
        }
        updateSpotlightStage(heroStage, item, updateGlobalBackdrop = true)
    }

    private fun updateTrendingSpotlight(item: MediaItem) {
        // The Trending page may not be built yet; it shows the current spotlight when it is.
        if (!::trendingStage.isInitialized) return
        updateSpotlightStage(trendingStage, item, updateGlobalBackdrop = activeTab == Tab.TRENDING)
    }

    private fun updateSpotlightStage(stage: SpotlightStage, item: MediaItem, updateGlobalBackdrop: Boolean) {
        // A pending "Watched" on this hero is applied before the hero moves on to another title.
        if (stage.currentItem?.id != item.id && pendingUndo?.let { isInside(it.btn, stage.playBtn.parent as View) } == true) {
            commitPendingUndo()
        }
        stage.currentItem = item
        // Look the play link up while the title is on show, so Play starts it without a wait.
        scope.launch { PlayLinks.resolve(this@MainActivity, item) }
        if (updateGlobalBackdrop) {
            backdropView.setAccentColor(item.accentColor)
        }
        stage.platformPill.text = item.platform.displayName.uppercase()
        stage.platformPill.background = LiquidTheme.solidPill(this, item.platform.badgeColor, 10f)
        val suffix = (stage.matchPill.tag as? String) ?: "% MATCH"
        val why = DailyPicks.reasonFor(item.id)
        if (suffix == "INTERNET_TREND") {
            // The "why" (trending on the web / Gemini's pick) lives in this badge, so the
            // description below stays one language and fits in two lines.
            val (tagPrefix, tagIcon) = when {
                catalog.isWebTrendingMatch(item) || item.id.startsWith("live_") -> "TRENDING ONLINE" to R.drawable.ic_line_globe
                !why.isNullOrBlank() -> "✦ GEMINI PICK" to null
                else -> "TRENDING ON OTT" to R.drawable.ic_line_trending
            }
            stage.matchPill.text = "$tagPrefix  •  ${catalog.computeMatchPercent(item)}% MATCH"
            setLineIcon(stage.matchPill, tagIcon, 13f)
        } else if (suffix == "TRENDING_NOW") {
            // Same form as the home hero: "why  •  NN% MATCH".
            stage.matchPill.text = "TRENDING NOW  •  ${catalog.computeMatchPercent(item)}% MATCH"
        } else {
            stage.matchPill.text = "${catalog.computeMatchPercent(item)}$suffix"
        }
        stage.title.text = item.title
        stage.meta.text = "${item.year}  •  ★ ${item.rating}  •  ${item.runtimeOrSeasons}  •  ${item.tags.joinToString(" • ")}"
        stage.synopsis.text = com.liquidtv.launcher.data.fixSentenceSpacing(item.synopsis)
        stage.watchlistBtn.text = if (prefs.isInWatchlist(item.id)) "✓  Saved" else "＋  Watchlist"
        stage.poster.scaleType = ImageView.ScaleType.CENTER_CROP
        stage.poster.background = null
        stage.poster.setImageDrawable(
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(item.accentColor, item.secondaryColor)
            )
        )
        stage.artJob?.cancel()
        stage.artJob = scope.launch {
            // The poster at once (as before), then the wide backdrop over it when one exists:
            // it fills the frame like Apple TV, without the blurred side bars of a tall poster.
            val poster = artworkLoader.loadArtwork(item, 480, 300)
            if (poster != null && stage.currentItem?.id == item.id) showHeroArt(stage.poster, poster)
            if (poster != null && poster.width >= poster.height * 1.4f) return@launch
            val wide = artworkLoader.loadBackdrop(item, 640, 360)
            if (wide != null && stage.currentItem?.id == item.id) showHeroArt(stage.poster, wide)
        }
    }

    /**
     * Wide art fills the hero's wide frame. A tall poster cropped into it left only a dark slice
     * (a face, a letter), so a tall one is shown whole, over a soft blurred copy of itself.
     */
    private fun showHeroArt(view: ImageView, bmp: android.graphics.Bitmap) {
        if (bmp.height > bmp.width) {
            val tiny = android.graphics.Bitmap.createScaledBitmap(bmp, 12, 18, true)
            val blur = android.graphics.drawable.BitmapDrawable(resources, tiny).apply { isFilterBitmap = true }
            view.background = android.graphics.drawable.LayerDrawable(
                arrayOf(blur, android.graphics.drawable.ColorDrawable(0x8C000000.toInt()))
            )
            view.scaleType = ImageView.ScaleType.FIT_CENTER
        } else {
            view.background = null
            view.scaleType = ImageView.ScaleType.CENTER_CROP
        }
        view.setImageBitmap(bmp)
    }

    private fun refreshPersonalizedData() {
        refreshWatchlist()
        refreshDailyPicks(force = false)
        if (::trendingSeriesAdapter.isInitialized) fillTrendingRows()
    }

    /** The Trending page's rows (only once that page has been built). */
    private fun fillTrendingRows() {
        // The spotlight already shows the top trending series; don't repeat it as the row's first card.
        val spotlightId = catalog.getTrendingSpotlight().id
        trendingSeriesAdapter.submit(catalog.getTrendingSeries().filterNot { it.id == spotlightId })
        trendingMoviesAdapter.submit(catalog.getTrendingMovies().filterNot { it.id == spotlightId })
        trendingSciFiAdapter.submit(catalog.getTrendingSciFiThriller())
        trendingActionAdapter.submit(catalog.getTrendingAction())
        if (activeTrendingFilter == TrendingFilter.INDIAN ||
            activeTrendingFilter == TrendingFilter.NETFLIX ||
            activeTrendingFilter == TrendingFilter.PRIME ||
            activeTrendingFilter == TrendingFilter.HOTSTAR
        ) {
            selectTrendingFilter(activeTrendingFilter, animated = false)
        }
    }

    /** Shows today's Gemini picks (cached instantly, refreshed in the background when stale). */
    private fun refreshDailyPicks(force: Boolean) {
        if (!::picksAdapter.isInitialized) return
        val cached = DailyPicks.cached(this, catalog)
        showPicks(cached)
        if (picksJob?.isActive == true) return
        picksJob = scope.launch {
            val fresh = DailyPicks.refreshIfNeeded(this@MainActivity, catalog, prefs, force)
            if (fresh.map { it.item.id } != cached.map { it.item.id }) showPicks(fresh)
        }
    }

    /** Home hero: today's live Internet-trending show or movie. */
    private fun personalHero(): MediaItem =
        catalog.getLiveInternetTrendingList().firstOrNull() ?: catalog.getHeroSpotlight()

    private fun showPicks(picks: List<DailyPicks.Pick>) {
        if (picks.isEmpty()) return
        // Titles already in Recently Played or My Watchlist aren't repeated in Gemini's Picks.
        val elsewhere = TasteProfile.recentlyPlayedIds().toSet() + prefs.getWatchlistIds()
        val items = picks.map { it.item }
        picksAdapter.submit(items.filterNot { it.id in elsewhere }.ifEmpty { items })
        picksSection.visibility = View.VISIBLE
        lastTopPickId = picks.first().item.id
    }

    private fun refreshRecentRow() {
        if (!::recentAdapter.isInitialized) return
        val items = catalog.getItemsByIds(TasteProfile.recentlyPlayedIds())
        recentAdapter.submit(items)
        recentSection.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun refreshWatchlist() {
        refreshRecentRow()
        // Titles on expired platforms move to the end (and show an EXPIRED badge).
        val saved = catalog.getItemsByIds(prefs.getWatchlistIds())
            .filterNot { TasteProfile.isWatched(it.id) }
            .sortedBy { PlatformAccess.isExpired(it.platform) }
        if (::watchlistAdapter.isInitialized) {
            watchlistAdapter.submit(saved)
        }
        if (::picksAdapter.isInitialized) showPicks(DailyPicks.cached(this, catalog))
        if (::watchlistSection.isInitialized) {
            watchlistSection.visibility = if (saved.isNotEmpty()) View.VISIBLE else View.GONE
        }
        if (::heroStage.isInitialized) {
            heroStage.currentItem?.let {
                heroStage.watchlistBtn.text = if (prefs.isInWatchlist(it.id)) "✓  Saved" else "＋  Watchlist"
            }
        }
        if (::trendingStage.isInitialized) {
            trendingStage.currentItem?.let {
                trendingStage.watchlistBtn.text = if (prefs.isInWatchlist(it.id)) "✓  Saved" else "＋  Watchlist"
            }
        }
    }

    private fun toggleWatchlistItem(item: MediaItem) {
        val added = prefs.toggleWatchlist(item.id)
        TasteProfile.record(item, if (added) TasteProfile.Signal.WATCHLIST_ADD else TasteProfile.Signal.WATCHLIST_REMOVE)
        refreshWatchlist()
        val msg = if (added) "Saved ${item.title} to My Watchlist" else "Removed ${item.title} from Watchlist"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun loadGoogleWallpaper(advanceNext: Boolean) {
        if (!::backdropView.isInitialized) return
        scope.launch {
            if (!advanceNext && !backdropView.hasWallpaper()) {
                val cached = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    GoogleWallpaperController.loadCachedDiskWallpaper(this@MainActivity)
                }
                if (cached != null && LiquidTheme.preset == ThemePreset.GOOGLE_WALLPAPER && ::backdropView.isInitialized) {
                    backdropView.setWallpaperBitmap(cached)
                }
            }
            val fresh = GoogleWallpaperController.fetchGoogleWallpaper(this@MainActivity, advanceNext)
            if (fresh != null && LiquidTheme.preset == ThemePreset.GOOGLE_WALLPAPER && ::backdropView.isInitialized) {
                backdropView.setWallpaperBitmap(fresh)
            }
        }
    }

    private fun showThemeChooser() {
        val current = prefs.getThemePreset()
        val presets = listOf(
            ThemePreset.JET_BLACK,
            ThemePreset.MIDNIGHT_OCEAN,
            ThemePreset.WARM_CINEMA,
            ThemePreset.LIGHT,
            ThemePreset.GOOGLE_WALLPAPER
        )
        val actions = presets.map { preset ->
            val label = if (current == preset) "✓  ${preset.label}" else preset.label
            label to { switchThemePreset(preset) }
        } + listOf<Pair<String, () -> Unit>>(
            "Wallpaper options   ›" to { showWallpaperSheet(lastSheetBack) },
            "Close" to {}
        )
        showGlassActionSheet(
            heading = "Theme",
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = statusChip,
            initialFocusIdx = presets.indexOf(current).coerceAtLeast(0),
            actions = actions,
            swatches = presets.map { themeSwatch(it) }
        )
    }

    /** A theme's own background and focus colour, side by side, to show beside its name. */
    private fun themeSwatch(preset: ThemePreset): android.graphics.drawable.Drawable {
        val (base, accent) = when (preset) {
            ThemePreset.JET_BLACK -> 0xFF000000.toInt() to 0xFF38BDF8.toInt()
            ThemePreset.MIDNIGHT_OCEAN -> 0xFF0A1F3D.toInt() to 0xFF22D3EE.toInt()
            ThemePreset.WARM_CINEMA -> 0xFF3A1A10.toInt() to 0xFFFBBF24.toInt()
            ThemePreset.LIGHT -> 0xFFF2F5FA.toInt() to 0xFF0284C7.toInt()
            ThemePreset.GOOGLE_WALLPAPER -> 0xFF2F5D50.toInt() to 0xFF60A5FA.toInt()
        }
        return GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(base, base, accent)).apply {
            cornerRadius = LiquidTheme.dpF(this@MainActivity, 5f)
            setStroke(LiquidTheme.dp(this@MainActivity, 1f), 0xFF94A3B8.toInt())
        }
    }

    /** The Google TV wallpaper and screensaver options, apart from the themes; BACK returns to the themes. */
    private fun showWallpaperSheet(themeBack: (() -> Unit)?) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (prefs.getThemePreset() == ThemePreset.GOOGLE_WALLPAPER) {
            actions.add("Next wallpaper" to { loadGoogleWallpaper(advanceNext = true) })
        }
        actions.add("Show the Google TV screensaver" to {
            if (!GoogleWallpaperController.launchGoogleAmbient(this)) {
                GoogleWallpaperController.openGoogleAmbientSettings(this)
            }
        })
        actions.add("Screensaver settings" to { GoogleWallpaperController.openGoogleAmbientSettings(this) })
        actions.add("Close" to {})
        showGlassActionSheet(
            heading = "Wallpaper options",
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = statusChip,
            actions = actions
        )
        sheetBack = { showThemeChooser(); sheetBack = themeBack }
    }

    private fun switchThemePreset(next: ThemePreset) {
        if (prefs.getThemePreset() == next) return
        prefs.setThemePreset(next)
        LiquidTheme.preset = next
        recreate()
    }

    /**
     * Apps installed, removed or updated while the launcher runs: they used to appear (or disappear)
     * only after the launcher restarted.
     */
    private val launcherAppsCallback = object : android.content.pm.LauncherApps.Callback() {
        override fun onPackageAdded(packageName: String?, user: android.os.UserHandle?) = appsChanged()
        override fun onPackageRemoved(packageName: String?, user: android.os.UserHandle?) = appsChanged()
        override fun onPackageChanged(packageName: String?, user: android.os.UserHandle?) = appsChanged()
        override fun onPackagesAvailable(packageNames: Array<out String>?, user: android.os.UserHandle?, replacing: Boolean) = appsChanged()
        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: android.os.UserHandle?, replacing: Boolean) = appsChanged()
    }

    private val appsChangedReload = Runnable {
        if (launcherResumed) loadApps() else pendingAppsRefresh = true
    }

    private fun appsChanged() {
        // One install or update sends several events: reload once, shortly after the last.
        clockHandler.removeCallbacks(appsChangedReload)
        clockHandler.postDelayed(appsChangedReload, 1500L)
    }

    private fun loadApps() {
        scope.launch {
            allApps = appRepo.loadApps()
            PlatformAccess.update(prefs, allApps)
            refreshPersonalizedData()
            // No pins saved yet (and none of the starter apps installed) → the first apps; but when the
            // user removed every pin, the dock stays empty instead of showing seven apps again.
            val favorites = allApps.filter { it.isFavorite }.ifEmpty { if (prefs.hasSavedPins()) emptyList() else allApps.take(7) }
            dockAdapter.submit(favorites + manageTileEntry())
            selectAppCategory(activeAppCategory, animated = false)
        }
    }

    private fun markAlreadyWatched(item: MediaItem) {
        TasteProfile.markWatched(item)
        if (prefs.isInWatchlist(item.id)) prefs.toggleWatchlist(item.id)
        Toast.makeText(this, "${item.title} marked as watched", Toast.LENGTH_SHORT).show()
        refreshWatchlist()
        val picks = DailyPicks.cached(this, catalog)
        showPicks(picks)
        if (picks.isEmpty()) picksSection.visibility = View.GONE
        updateHero(personalHero())
        if (::trendingStage.isInitialized && trendingStage.currentItem?.id == item.id) {
            catalog.getTrendingSpotlight().takeIf { !TasteProfile.isWatched(it.id) }?.let { updateTrendingSpotlight(it) }
        }
    }

    /** Hero follows focus; auto-rotation pauses for a while after the user moves around. */
    private fun userFocusHero(item: MediaItem) {
        lastUserHeroMs = System.currentTimeMillis()
        updateHero(item)
    }

    /** Every few seconds, fade the hero to the next Gemini pick while the user is idle on For You. */
    private fun rotateHeroIfIdle() {
        if (activeTab != Tab.FOR_YOU || !::heroStage.isInitialized || heroCardView?.visibility != View.VISIBLE) return
        if (appActionOverlay.visibility == View.VISIBLE || isGeminiShowing() ||
            (::standbyOverlay.isInitialized && standbyOverlay.visibility == View.VISIBLE)
        ) return
        if (System.currentTimeMillis() - lastUserHeroMs < HERO_IDLE_MS) return
        if (pendingUndo != null) return
        val focus = currentFocus
        if (focus != null && focus != heroStage.playBtn && isInsideMediaRow(focus)) return
        // The remote is on the hero (Play, Trailer, Details…): the owner is looking at this title.
        if (focus != null && isDescendantOf(focus, heroCardView)) return
        val trendingNow = catalog.getLiveInternetTrendingList()
        if (trendingNow.size < 2) return
        heroRotateIdx = (heroRotateIdx + 1) % trendingNow.size
        val next = trendingNow[heroRotateIdx]
        val card = heroCardView ?: return
        card.animate().alpha(0f).setDuration(260).withEndAction {
            updateHero(next)
            card.animate().alpha(1f).setDuration(360).start()
        }.start()
    }

    private fun isDescendantOf(v: View, ancestor: View?): Boolean {
        if (ancestor == null) return false
        var p: android.view.ViewParent? = v.parent
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }

    private fun isInsideMediaRow(v: View): Boolean {
        var p = v.parent
        while (p != null) {
            if (p is androidx.recyclerview.widget.RecyclerView && p.adapter is MediaCardAdapter) return true
            p = p.parent
        }
        return false
    }

    /**
     * After an app update Android can kill the process and mark the remote-button accessibility
     * service as "crashed"; it then stays off (no mic key, power, picture-mode popup) until
     * re-enabled. If it's enabled in settings but not bound, flip the setting to rebind it.
     */
    private fun reviveRemoteServiceIfDead() {
        scope.launch {
            kotlinx.coroutines.delay(2500)
            if (RemoteButtonService.isBound()) {
                com.liquidtv.launcher.data.BugHunter.repairInterruptedFlip(this@MainActivity)
                return@launch
            }
            if (!com.liquidtv.launcher.data.BugHunter.flipRemoteService(this@MainActivity)) {
                RemoteButtonService.ensureEnabled(this@MainActivity)
            }
        }
    }

    /** Greeting by time of day, plus today's date (English, like the rest of the menus). */
    private fun greetingLine(): String {
        val cal = java.util.Calendar.getInstance()
        val hello = when (cal.get(java.util.Calendar.HOUR_OF_DAY)) {
            in 4..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Good night"
        }
        val date = java.text.SimpleDateFormat("EEEE, d MMMM", java.util.Locale.ENGLISH).format(cal.time)
        return "$hello   •   $date"
    }

    private var manageTile: AppEntry? = null

    /** Last tile on the pinned dock: opens the add / remove pinned apps sheet. */
    private fun manageTileEntry(): AppEntry {
        manageTile?.let { return it }
        val w = 288; val h = 162
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val bg = android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFF1E293B.toInt(), 0xFF312E81.toInt(), android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        val plus = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 76f; textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        c.drawText("+", w / 2f, h / 2f + 22f, plus)
        val entry = AppEntry(
            packageName = MANAGE_PINS_PKG,
            label = "Add / Remove",
            banner = android.graphics.drawable.BitmapDrawable(resources, bmp),
            icon = null,
            isFavorite = false,
            category = AppCategory.TOOLS
        )
        manageTile = entry
        return entry
    }

    /** Lets the user pin or unpin any installed app; stays open for several changes. */
    private fun showManagePinsSheet(focusPkg: String? = null) {
        val pinned = prefs.getPinnedPackages()
        val apps = allApps.filter { it.packageName != packageName }
            .sortedWith(compareByDescending<AppEntry> { it.packageName in pinned }.thenBy { it.label.lowercase() })
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("Done" to {})
        apps.forEachIndexed { i, app ->
            val isPinned = app.packageName in pinned
            actions.add((if (isPinned) "${app.label}   —  Remove" else "＋  ${app.label}   —  Add") to {
                prefs.togglePinnedPackage(app.packageName)
                loadApps()
                showManagePinsSheet(focusPkg = app.packageName)
            })
        }
        showGlassActionSheet(
            heading = "Add / Remove Pinned Apps",
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = currentFocus,
            // Keep the highlight on the app just changed, even though it moved in the list.
            initialFocusIdx = focusPkg?.let { pkg -> apps.indexOfFirst { it.packageName == pkg }.takeIf { it >= 0 }?.plus(1) } ?: 0,
            actions = actions
        )
    }

    private fun showAppActions(app: AppEntry) {
        val actions = mutableListOf<Triple<Int, String, () -> Unit>>(
            Triple(R.drawable.ic_line_play, "Open ${app.label}") { launchAppWithGenie(app.packageName, appActionOverlay) },
            Triple(R.drawable.ic_line_star, if (app.isFavorite) "Unpin from Home" else "Pin to Home") {
                prefs.togglePinnedPackage(app.packageName)
                loadApps()
            }
        )
        if (app.isFavorite) {
            val pinned = prefs.getPinnedPackages()
            val idx = pinned.indexOf(app.packageName)
            if (idx > 0) {
                actions.add(Triple(R.drawable.ic_line_arrow_left, "Move left") {
                    prefs.movePinnedPackage(app.packageName, -1)
                    loadApps()
                })
            }
            if (idx in 0 until pinned.lastIndex) {
                actions.add(Triple(R.drawable.ic_line_arrow_right, "Move right") {
                    prefs.movePinnedPackage(app.packageName, +1)
                    loadApps()
                })
            }
        }
        val trackedSvc = SubscriptionTracker.serviceForApp(app.packageName, app.label)
        val hasSavedPlan = SubscriptionTracker.getStatus(prefs, trackedSvc).expiryMs != null
        if (app.category == AppCategory.STREAMING || SubscriptionTracker.serviceForPackage(app.packageName) != null || hasSavedPlan) {
            actions.add(Triple(R.drawable.ic_line_ticket, "Subscription end date") {
                showSubscriptionDurationPicker(trackedSvc)
            })
        }
        actions.add(Triple(R.drawable.ic_line_info, "App info / Force stop") {
            pendingAppsRefresh = true
            appRepo.openAppInfo(app.packageName)
        })
        if (app.isUninstallable) {
            actions.add(Triple(R.drawable.ic_line_trash, "Uninstall ${app.label}") {
                pendingAppsRefresh = true
                appRepo.uninstallApp(app.packageName)
            })
        }
        actions.add(Triple(R.drawable.ic_line_close, "Close") {})

        showGlassActionSheet(
            heading = app.label,
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = currentFocus,
            actions = actions.map { (_, label, fn) -> label to fn },
            icons = actions.map { it.first }
        )
    }

    private fun confirmUninstallApp(app: AppEntry) {
        showGlassActionSheet(
            heading = "Uninstall ${app.label}?",
            accent = LiquidTheme.ACCENT_ROSE,
            returnFocus = currentFocus,
            actions = listOf(
                "Confirm Uninstall ${app.label}" to {
                    pendingAppsRefresh = true
                    appRepo.uninstallApp(app.packageName)
                },
                "App info & storage" to {
                    pendingAppsRefresh = true
                    appRepo.openAppInfo(app.packageName)
                },
                "Cancel" to {}
            ),
            icons = listOf(R.drawable.ic_line_trash, R.drawable.ic_line_info, R.drawable.ic_line_close)
        )
    }

    /** Read mode: the whole story of a title, with Play and Trailer at hand. */
    private fun showMediaDetails(item: MediaItem, returnFocus: View?) {
        val inWatchlist = prefs.isInWatchlist(item.id)
        val meta = listOf(item.year.toString(), "★ ${item.rating}", item.runtimeOrSeasons, item.tags.joinToString(" • "), item.platform.displayName)
            .filter { it.isNotBlank() }.joinToString("  •  ")
        fun page(story: String, cast: String) = buildString {
            append(meta).append("\n\n")
            append(ArtworkLoader.fitStory(story.ifBlank { "No story details yet for this title." }))
            if (cast.isNotBlank()) append("\n\nCast: ").append(cast)
        }
        val bodyView = showGlassActionSheet(
            heading = item.title,
            accent = LiquidTheme.FOCUS_PRIMARY,
            returnFocus = returnFocus,
            body = page(item.synopsis, ""),
            actions = listOf(
                "Play on ${item.platform.displayName}" to { launchMediaWithGenie(item, heroStage.playBtn) },
                "Watch trailer" to { launchTrailerWithGenie(item, heroStage.trailerBtn) },
                (if (inWatchlist) "Remove from Watchlist" else "Save to Watchlist") to { toggleWatchlistItem(item) },
                "Close" to {}
            ),
            icons = listOf(
                R.drawable.ic_line_play, R.drawable.ic_line_movie,
                if (inWatchlist) R.drawable.ic_line_check else R.drawable.ic_line_plus, R.drawable.ic_line_close
            )
        ) ?: return
        // The longer story and the cast join the open sheet once they are found.
        scope.launch {
            val more = artworkLoader.loadStory(item)
            if (!bodyView.isAttachedToWindow) return@launch
            bodyView.text = page(if (more.text.length > item.synopsis.length) more.text else item.synopsis, more.cast)
        }
    }

    private fun showMediaActions(item: MediaItem) {
        val inWatchlist = prefs.isInWatchlist(item.id)
        showGlassActionSheet(
            heading = "${item.title} (${item.year}) • ★ ${item.rating}",
            accent = item.accentColor,
            returnFocus = currentFocus,
            actions = listOf(
                "Play on ${item.platform.displayName}" to { launchMediaWithGenie(item, heroStage.playBtn) },
                "Watch trailer" to { launchTrailerWithGenie(item, heroStage.trailerBtn) },
                (if (inWatchlist) "Remove from Watchlist" else "Save to Watchlist") to { toggleWatchlistItem(item) },
                "Already watched (don't suggest again)" to { markAlreadyWatched(item) },
                "Ask Gemini about ${item.title}" to {
                    TasteProfile.record(item, TasteProfile.Signal.GEMINI_ASK)
                    // Asked as a question: the bare title ran as a voice command ("Vikram" read out
                    // the RAM report, "Ocean's Eleven" switched the theme).
                    openGeminiWithQuery("${item.title} ${if (item.isMovie) "movie" else "series"} ke baare mein batao?")
                },
                "Close" to {}
            ),
            icons = listOf(
                R.drawable.ic_line_play, R.drawable.ic_line_movie,
                if (inWatchlist) R.drawable.ic_line_check else R.drawable.ic_line_plus,
                R.drawable.ic_line_history, R.drawable.ic_line_spark, R.drawable.ic_line_close
            )
        )
    }

    /** Where BACK goes from the open sheet (the sheet it was opened from), or null to close it. */
    private var sheetBack: (() -> Unit)? = null

    /** [sheetBack] of the sheet that just closed, for a button that opens one more level or the same sheet again. */
    private var lastSheetBack: (() -> Unit)? = null

    private fun hideActionOverlay() {
        notesSheetOpen = false
        lastSheetBack = sheetBack
        sheetBack = null
        commitPendingUndo()
        appActionOverlay.visibility = View.GONE
        mainCol.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val restore = overlayReturnFocus ?: tabButtons[activeTab]
        overlayReturnFocus = null
        restore?.post { restore.requestFocus() }
    }

    private fun showGlassActionSheet(
        heading: String,
        accent: Int,
        returnFocus: View? = null,
        initialFocusIdx: Int = 0,
        actions: List<Pair<String, () -> Unit>>,
        icons: List<Int?>? = null,
        body: String? = null,
        swatches: List<android.graphics.drawable.Drawable>? = null
    ): TextView? {
        overlayReturnFocus = returnFocus ?: currentFocus ?: tabButtons[activeTab]
        appActionOverlay.removeAllViews()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            clipChildren = false
            clipToPadding = false
            // Every sheet looks the same (accent is no longer a panel colour): see sheetDrawable.
            background = LiquidTheme.sheetDrawable(context)
            val pad = LiquidTheme.dp(context, 22f)
            setPadding(pad, pad, pad, pad)
        }
        val title = TextView(this).apply {
            text = heading
            textSize = LiquidTheme.Type.TITLE
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
        }
        panel.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = LiquidTheme.dp(this@MainActivity, 14f)
        })
        var bodyText: TextView? = null
        if (!body.isNullOrBlank()) {
            // Long text (a show's full story) to read: large, sans, never cut.
            val bodyView = TextView(this).apply {
                text = body
                textSize = LiquidTheme.Type.BODY_LARGE
                typeface = LiquidTheme.labelFont()
                setLineSpacing(0f, 1.25f)
                setTextColor(LiquidTheme.TEXT_PRIMARY)
                maxWidth = LiquidTheme.dp(context, 640f)
            }
            bodyText = bodyView
            panel.addView(bodyView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = LiquidTheme.dp(this@MainActivity, 16f)
            })
        }

        val buttons = ArrayList<TextView>(actions.size)
        // Long lists (e.g. pinning apps) scroll inside the sheet instead of running off-screen.
        val longList = actions.size > 8
        val buttonHost: LinearLayout = if (longList) LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val hPad = LiquidTheme.dp(context, 14f)
            setPadding(hPad, LiquidTheme.dp(context, 6f), hPad, LiquidTheme.dp(context, 6f))
        } else panel
        if (longList) {
            val sv = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                clipChildren = false
                clipToPadding = false
                addView(buttonHost)
            }
            panel.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LiquidTheme.dp(this, 420f)))
        }
        // Read mode: the buttons sit side by side under the text, so the story gets the height.
        val sideBySide = bodyText != null
        val buttonRow = if (!sideBySide) buttonHost else LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            panel.addView(this)
        }
        for ((i, action) in actions.withIndex()) {
            val (label, fn) = action
            // A wide (read mode) sheet grows its focused button less, so it stays inside the panel.
            val btn = makeHeroButton(label, false, scaleTarget = if (body.isNullOrBlank()) 1.07f else 1.025f) {
                hideActionOverlay()
                fn()
            }.apply {
                id = View.generateViewId()
            }
            icons?.getOrNull(i)?.let { iconRes ->
                setLineIcon(btn, iconRes, 18f)
                btn.compoundDrawablePadding = LiquidTheme.dp(this, 10f)
            }
            swatches?.getOrNull(i)?.let { d ->
                d.setBounds(0, 0, LiquidTheme.dp(this, 34f), LiquidTheme.dp(this, 18f))
                btn.compoundDrawableTintList = null // its own colours, not the text's
                btn.setCompoundDrawablesRelative(d, null, null, null)
                btn.compoundDrawablePadding = LiquidTheme.dp(this, 12f)
            }
            buttons.add(btn)
            if (sideBySide) {
                btn.maxLines = 1
                buttonRow.addView(btn, marginEndParams(8f))
            } else buttonRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = LiquidTheme.dp(this@MainActivity, 8f)
            })
        }

        // Trap D-pad navigation cleanly inside the sheet so focus can never escape to background tabs
        for (i in buttons.indices) {
            val b = buttons[i]
            val prev = buttons[(i - 1 + buttons.size) % buttons.size]
            val next = buttons[(i + 1) % buttons.size]
            b.nextFocusUpId = if (sideBySide) b.id else prev.id
            b.nextFocusDownId = if (sideBySide) b.id else next.id
            b.nextFocusLeftId = if (sideBySide) prev.id else b.id
            b.nextFocusRightId = if (sideBySide) next.id else b.id
        }

        // Block background hierarchy focus BEFORE showing overlay
        mainCol.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        mainCol.clearFocus()

        appActionOverlay.addView(panel, FrameLayout.LayoutParams(LiquidTheme.dp(this, if (bodyText != null) 700f else 420f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        LiquidTheme.applyNewYorkTree(panel)
        LiquidTheme.legibleTree(panel)
        bodyText?.typeface = LiquidTheme.labelFont()
        appActionOverlay.visibility = View.VISIBLE
        appActionOverlay.bringToFront()

        val targetBtn = buttons.getOrNull(initialFocusIdx) ?: buttons.firstOrNull()
        targetBtn?.post {
            targetBtn.requestFocus()
        }
        return bodyText
    }

    private fun scheduleAsyncBoost() {
        scope.launch {
            kotlinx.coroutines.delay(900L)
            val summary = kotlinx.coroutines.withContext(Dispatchers.IO) {
                appRepo.killBackgroundProcesses(allApps)
            }
            ramPill.text = summary.substringBefore(" free")
        }
    }

    private fun launchAppWithGenie(packageName: String, originView: View?) {
        genieOverlay.animateLaunch(originView) {
            appRepo.launchApp(packageName)
            scheduleAsyncBoost()
        }
    }

    private fun launchTrailerWithGenie(item: MediaItem, originView: View?) {
        TasteProfile.record(item, TasteProfile.Signal.TRAILER)
        genieOverlay.animateLaunch(originView) {
            scope.launch {
                val trailerPkg = prefs.getDefaultAppPackage(DefaultAppRole.TRAILER)
                if (!catalog.resolveAndLaunchTrailer(this@MainActivity, item, trailerPkg)) {
                    Toast.makeText(this@MainActivity, "YouTube / SmartTube is not installed", Toast.LENGTH_SHORT).show()
                }
            }
            scheduleAsyncBoost()
        }
    }

    private fun launchMediaWithGenie(item: MediaItem, originView: View?) {
        TasteProfile.record(item, TasteProfile.Signal.PLAY)
        refreshRecentRow()
        // The title's own play link (looked up once, then remembered) so Play starts the show or
        // movie itself instead of only opening the app.
        scope.launch {
            val link = PlayLinks.cached(this@MainActivity, item)
                ?: withTimeoutOrNull(4500) { PlayLinks.resolve(this@MainActivity, item) }
            genieOverlay.animateLaunch(originView) {
                if (!catalog.launchMedia(this@MainActivity, item, link)) {
                    Toast.makeText(this@MainActivity, "${item.platform.displayName} is not installed", Toast.LENGTH_SHORT).show()
                }
                scheduleAsyncBoost()
            }
        }
    }

    private fun updateCinemaPill() {
        cinemaBtn.text = if (PictureTuning.isMotionOff(this)) "Cinema (24p)" else "Smooth"
    }

    private fun toggleCinemaMode() {
        try {
            val next = if (PictureTuning.isMotionOff(this)) PictureTuning.Motion.SMOOTH else PictureTuning.Motion.CINEMA
            PictureTuning.setMotion(this, next)
            updateCinemaPill()
            val label = when {
                next == PictureTuning.Motion.CINEMA -> "Motion: Cinema (24p)"
                PictureTuning.isMotionOff(this) -> "Game mode keeps motion off. Smooth starts in the other modes."
                else -> "Motion: Smooth"
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            appRepo.openSystemSettings()
        }
    }

    private fun adjustTvVolume(direction: Int) {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        val steps = if (direction == AudioManager.ADJUST_RAISE || direction == AudioManager.ADJUST_LOWER) 2 else 1
        repeat(steps) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        }
    }

    /** Green result label that fades in just under [anchor], centred on it. */
    private fun showBoostResultLabel(anchor: View, text: String): TextView {
        val label = TextView(this).apply {
            this.text = text
            textSize = LiquidTheme.Type.CAPTION
            setTextColor(LiquidTheme.ACCENT_GREEN)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = LiquidTheme.glassDrawable(context, 14f, true, LiquidTheme.ACCENT_GREEN)
            setPadding(LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 4f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 4f))
            alpha = 0f
        }
        // Added last, so it is on top without an elevation (and its shadow).
        rootFrame.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        label.post {
            val a = IntArray(2)
            val r = IntArray(2)
            anchor.getLocationInWindow(a)
            rootFrame.getLocationInWindow(r)
            val maxX = (rootFrame.width - label.width - LiquidTheme.dp(this, 12f)).toFloat()
            label.x = (a[0] - r[0] + anchor.width / 2f - label.width / 2f).coerceIn(0f, maxX.coerceAtLeast(0f))
            label.y = (a[1] - r[1] + anchor.height + LiquidTheme.dp(this, 8f)).toFloat()
            label.translationY = label.translationY - LiquidTheme.dp(this, 6f)
            label.animate().alpha(1f).translationYBy(LiquidTheme.dp(this, 6f).toFloat()).setDuration(220).start()
        }
        return label
    }

    /**
     * Frees memory with the RAM Boost button's animation: a glowing ring sweeps round the button
     * while the icon spins and pulses, then the button shows how much memory was freed.
     */
    private fun boostRam() {
        if (ramBoostRunning) return
        if (!::ramBoostBtn.isInitialized) {
            val summary = appRepo.killBackgroundProcesses(allApps)
            ramPill.text = summary.substringBefore(" free")
            return
        }
        ramBoostRunning = true
        stopRamPulse()
        val btn = ramBoostBtn
        val restBackground = btn.background
        val before = appRepo.availMemMb()
        fun restScale() = if (btn.isFocused) 1.15f else 1f
        val ring = com.liquidtv.launcher.ui.BoostRingDrawable(LiquidTheme.ACCENT_GREEN, LiquidTheme.dpF(this, 2f))
        btn.foreground = ring
        btn.background = LiquidTheme.glassDrawable(this, 18f, true, LiquidTheme.ACCENT_GREEN)
        btn.setTextColor(LiquidTheme.ACCENT_GREEN)
        setIconOnly(btn, R.drawable.ic_line_zap)

        val spin = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = RAM_BOOST_ANIM_MS
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                ring.progress = t
                btn.rotation = 720f * t
                val pulse = restScale() * (1f + 0.2f * kotlin.math.sin(Math.PI * t).toFloat())
                btn.scaleX = pulse
                btn.scaleY = pulse
            }
        }
        scope.launch {
            val freeing = scope.launch(Dispatchers.IO) { appRepo.killBackgroundProcesses(allApps) }
            spin.start()
            kotlinx.coroutines.delay(RAM_BOOST_ANIM_MS)
            freeing.join()
            val after = kotlinx.coroutines.withContext(Dispatchers.IO) { appRepo.availMemMb() }
            val freed = (after - before).coerceAtLeast(0)
            ramPill.text = "${after}MB"

            // Result: a bounce, and a small label under the button with what was freed (a label,
            // not a wider button, so the tabs in the middle of the bar don't shift).
            btn.foreground = null
            btn.rotation = 0f
            btn.animate().scaleX(restScale() * 1.12f).scaleY(restScale() * 1.12f).setDuration(140).withEndAction {
                btn.animate().scaleX(restScale()).scaleY(restScale()).setDuration(220).start()
            }.start()
            val label = showBoostResultLabel(btn, if (freed >= 5) "+${freed}MB freed  •  ${after}MB free" else "${after}MB free  •  Already clean")
            refreshStatusChip()

            kotlinx.coroutines.delay(RAM_BOOST_RESULT_MS)
            label.animate().alpha(0f).setDuration(250).withEndAction { rootFrame.removeView(label) }.start()
            btn.background = restBackground
            btn.scaleX = restScale()
            btn.scaleY = restScale()
            ramBoostRunning = false
            ramGaugeLevel = -1
            refreshRamGauge(after)
        }
    }

    /**
     * The Boost button as a RAM gauge (owner's spec): the icon's colour follows free memory, and a
     * small battery-style bar under the icon fills as memory gets used.
     *  > 300 MB free  blue    (fine, no boost needed)
     *  150-300 MB     yellow  (filling up)
     *  75-150 MB      orange  (heavy: a boost helps)
     *  < 75 MB        red, slowly pulsing (boost now)
     */
    private fun installRamGauge(btn: TextView) {
        val size = LiquidTheme.dp(this, ICON_BUTTON_DP)
        val barW = LiquidTheme.dp(this, 16f)
        val barH = LiquidTheme.dp(this, 3f)
        val sideInset = (size - barW) / 2
        val bottomInset = LiquidTheme.dp(this, 5f)
        val topInset = size - bottomInset - barH
        val track = GradientDrawable().apply {
            cornerRadius = barH / 2f
            setColor(if (LiquidTheme.isJetBlack) 0x40FFFFFF else 0x400F172A)
        }
        val fillShape = GradientDrawable().apply { cornerRadius = barH / 2f }
        val fill = android.graphics.drawable.ClipDrawable(fillShape, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)
        val layers = android.graphics.drawable.LayerDrawable(arrayOf(btn.background, track, fill))
        for (i in 1..2) layers.setLayerInset(i, sideInset, topInset, sideInset, bottomInset)
        btn.background = layers
        ramGaugeTrack = track
        ramGaugeFill = fill
        refreshRamGauge()
    }

    private fun refreshRamGauge(knownAvailMb: Long? = null) {
        if (!::ramBoostBtn.isInitialized || ramBoostRunning) return
        val mi = android.app.ActivityManager.MemoryInfo()
        (getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        val availMb = knownAvailMb ?: (mi.availMem / (1024 * 1024))
        val totalMb = (mi.totalMem / (1024 * 1024)).coerceAtLeast(1)
        val level = when {
            availMb > 300 -> RAM_LEVEL_OK
            availMb >= 150 -> RAM_LEVEL_FILLING
            availMb >= 75 -> RAM_LEVEL_HEAVY
            else -> RAM_LEVEL_FULL
        }
        val color = when (level) {
            RAM_LEVEL_OK -> LiquidTheme.FOCUS_PRIMARY
            RAM_LEVEL_FILLING -> 0xFFFACC15.toInt()
            RAM_LEVEL_HEAVY -> 0xFFF97316.toInt()
            else -> 0xFFEF4444.toInt()
        }
        val btn = ramBoostBtn
        val usedFraction = (1f - availMb.toFloat() / totalMb).coerceIn(0.05f, 1f)
        (ramGaugeFill?.drawable as? GradientDrawable)?.setColor(color)
        ramGaugeFill?.level = (usedFraction * 10_000).toInt()
        // The focus tip under the button says the number too.
        btn.contentDescription = "Boost RAM  •  ${availMb}MB free"
        if (level != ramGaugeLevel) {
            ramGaugeLevel = level
            btn.setTextColor(color)
            setIconOnly(btn, R.drawable.ic_line_zap)
            // Icon nudged up a little so the bar fits under it inside the circle.
            btn.setPadding(btn.paddingLeft, 0, btn.paddingRight, LiquidTheme.dp(this, 5f))
            if (level == RAM_LEVEL_FULL) startRamPulse() else stopRamPulse()
        }
    }

    private fun startRamPulse() {
        ramPulseHandler.removeCallbacks(ramPulseTick)
        ramPulseHandler.post(ramPulseTick)
    }

    private fun stopRamPulse() {
        ramPulseHandler.removeCallbacks(ramPulseTick)
        if (::ramBoostBtn.isInitialized) {
            ramBoostBtn.animate().cancel()
            ramBoostBtn.alpha = 1f
        }
    }

    private fun triggerTvPowerOff() {
        if (!RemoteButtonService.powerOffTv()) {
            openStandbyClock(sleepBlackout = true)
            Toast.makeText(this, "Enable LiquidTV in Accessibility for hardware Power Off", Toast.LENGTH_LONG).show()
            appRepo.openSettingsSection("SETTINGS_ACCESSIBILITY")
        }
    }

    private fun triggerTvRestart() {
        if (!RemoteButtonService.restartTv()) {
            Toast.makeText(this, "Enable LiquidTV in Accessibility for direct Restart", Toast.LENGTH_SHORT).show()
            appRepo.openSettingsSection("SETTINGS_ABOUT")
        }
    }

    private fun showDefaultAppsSheet() {
        fun labelFor(pkg: String): String {
            if (pkg.isBlank()) return "Smart (Auto)"
            return allApps.firstOrNull { it.packageName == pkg }?.label ?: pkg
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        for (role in DefaultAppRole.values()) {
            val current = labelFor(prefs.getDefaultAppPackage(role))
            actions.add("${role.displayLabel}:  $current" to {
                showDefaultAppPickerForRole(role)
            })
        }
        actions.add("Reset All Defaults" to {
            prefs.clearAllDefaultApps()
            Toast.makeText(this, "All default apps reset", Toast.LENGTH_SHORT).show()
            showDefaultAppsSheet()
        })
        actions.add("Android System Default Apps" to {
            appRepo.openSettingsSection("SETTINGS_DEFAULT_APPS")
        })
        actions.add("Close" to {})
        showGlassActionSheet(
            heading = "Gemini Voice Default Apps  •  Say \"Set SmartTube as default music app\"",
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = tabButtons[activeTab],
            actions = actions
        )
    }

    private fun showDefaultAppPickerForRole(role: DefaultAppRole) {
        val currentPkg = prefs.getDefaultAppPackage(role)
        // Every app, the current choice first: only the first seven by name were listed, so YouTube,
        // SmartTube or VLC could never be picked.
        val candidates = allApps.filter { it.packageName != packageName }
            .sortedWith(compareByDescending<AppEntry> { it.packageName == currentPkg }.thenBy { it.label.lowercase() })
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        for (app in candidates) {
            val mark = if (app.packageName == currentPkg) "✓ " else ""
            actions.add("$mark${app.label}" to {
                prefs.setDefaultAppPackage(role, app.packageName)
                Toast.makeText(this, "${role.displayLabel}: ${app.label}", Toast.LENGTH_SHORT).show()
                showDefaultAppsSheet()
            })
        }
        actions.add("←  Back" to { showDefaultAppsSheet() })
        showGlassActionSheet(
            heading = "Choose ${role.displayLabel}",
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = tabButtons[activeTab],
            actions = actions
        )
    }

    private fun refreshAdBlockStatus() {
        if (!::adBlockPill.isInitialized) return
        val profile = AdBlockController.currentProfile(this)
        adBlockPill.text = profile.shortBadge
        val accent = if (profile == AdBlockProfile.OFF) LiquidTheme.ACCENT_GOLD else LiquidTheme.ACCENT_GREEN
        adBlockPill.background = LiquidTheme.glassDrawable(this, 16f, adBlockPill.isFocused, accent)
        if (::statusChip.isInitialized) {
            // The chip shows at a glance whether ad blocking is on; details are in its sheet.
            statusChip.background = topButtonBackground(accent)
            refreshStatusChip()
        }
        if (profile != AdBlockProfile.OFF) {
            scope.launch {
                val res = AdBlockController.verifyLiveBlocking()
                lastAdBlockResult = res
                if (::adBlockPill.isInitialized && AdBlockController.currentProfile(this@MainActivity) != AdBlockProfile.OFF) {
                    adBlockPill.text = if (res.allBlocked) "🛡 ${res.blockedCount}/${res.totalTested}" else profile.shortBadge
                }
            }
        } else {
            lastAdBlockResult = null
        }
    }

    private fun applyAdBlockProfile(profile: AdBlockProfile) {
        val ok = AdBlockController.applyProfile(this, prefs, profile)
        if (!ok) {
            Toast.makeText(this, "Could not update Private DNS", Toast.LENGTH_SHORT).show()
            return
        }
        refreshAdBlockStatus()
        if (profile == AdBlockProfile.OFF) {
            Toast.makeText(this, "Ad blocking paused", Toast.LENGTH_SHORT).show()
        } else {
            runLiveAdBlockCheck(openSheet = false, toastPrefix = "Ad blocking: ${profile.label}")
        }
    }

    private fun runLiveAdBlockCheck(openSheet: Boolean = false, toastPrefix: String? = null, back: (() -> Unit)? = null) {
        scope.launch {
            val res = AdBlockController.verifyLiveBlocking()
            lastAdBlockResult = res
            refreshAdBlockStatus()
            val summary = "${res.blockedCount} of ${res.totalTested} test ads blocked"
            Toast.makeText(this@MainActivity, "${toastPrefix ?: "Ad blocking"}: $summary", Toast.LENGTH_LONG).show()
            if (openSheet) {
                showAdBlockSheet()
                sheetBack = back
            }
        }
    }

    private fun showAdBlockSheet() {
        val active = AdBlockController.currentProfile(this)
        val on = active != AdBlockProfile.OFF
        fun mark(p: AdBlockProfile) = if (active == p) "✓  " else ""
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "${mark(AdBlockProfile.HAGEZI_PRO_PLUS)}Standard (best for TV)" to { applyAdBlockProfile(AdBlockProfile.HAGEZI_PRO_PLUS) },
            "${mark(AdBlockProfile.HAGEZI_ULTIMATE)}Strict (some apps may stop working)" to { applyAdBlockProfile(AdBlockProfile.HAGEZI_ULTIMATE) },
            "${mark(AdBlockProfile.ADGUARD)}AdGuard" to { applyAdBlockProfile(AdBlockProfile.ADGUARD) },
            "Test it now" to { runLiveAdBlockCheck(openSheet = true, back = lastSheetBack) }
        )
        val icons = mutableListOf<Int?>(null, null, null, null)
        // Its own switch: YouTube's ads come from YouTube itself, so blocking by name can't stop them.
        val skipping = YouTubeAdSkip.isEnabled(this)
        val skipped = YouTubeAdSkip.skippedCount(this)
        actions.add((if (skipping) "✓  Skip YouTube ads" + (if (skipped > 0) "  •  $skipped skipped" else "") else "Skip YouTube ads") to {
            val back = lastSheetBack
            YouTubeAdSkip.setEnabled(this, !skipping)
            showAdBlockSheet()
            sheetBack = back
        })
        icons.add(null)
        if (on) {
            actions.add("Pause ad blocking" to { confirmPauseAdBlock(lastSheetBack) })
            icons.add(R.drawable.ic_line_pause)
        }
        actions.add("Close" to {})
        val result = lastAdBlockResult?.takeIf { on }?.let { "  •  ${it.blockedCount} of ${it.totalTested} ads blocked" } ?: ""
        showGlassActionSheet(
            heading = if (on) "Ad blocking is on$result" else "Ad blocking is off",
            accent = if (on) LiquidTheme.ACCENT_GREEN else LiquidTheme.ACCENT_GOLD,
            returnFocus = statusChip,
            actions = actions,
            icons = icons
        )
    }

    /** One stray press used to switch ad blocking off for the whole TV. */
    private fun confirmPauseAdBlock(adSheetBack: (() -> Unit)?) {
        showGlassActionSheet(
            heading = "Pause ad blocking? Ads will show in every app until you turn it on again.",
            accent = LiquidTheme.ACCENT_GOLD,
            returnFocus = statusChip,
            actions = listOf(
                "Keep it on" to { showAdBlockSheet(); sheetBack = adSheetBack },
                "Pause" to { applyAdBlockProfile(AdBlockProfile.OFF) }
            )
        )
        sheetBack = { showAdBlockSheet(); sheetBack = adSheetBack }
    }

    private fun showVoicePickerSheet(focusIdx: Int = 0) {
        val gemini = gemini()
        gemini.warmUpTts()
        val options = gemini.getVoiceOptions()
        val activeId = gemini.currentVoiceId()
        val rate = prefs.getGeminiSpeechRate()
        val nextRate = when {
            rate < 0.98f -> 1.0f
            rate < 1.08f -> 1.1f
            else -> 0.92f
        }
        val speedLabel = when {
            rate < 0.98f -> "0.92x Calm"
            rate < 1.08f -> "1.0x Natural"
            else -> "1.1x Crisp"
        }

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        options.forEachIndexed { idx, opt ->
            val prefix = if (opt.id == activeId) "✓ " else ""
            actions.add("$prefix${opt.label}" to {
                gemini().selectVoiceOption(opt, preview = true)
                Toast.makeText(this, "Gemini Voice: ${opt.label.trim()}", Toast.LENGTH_SHORT).show()
                showVoicePickerSheet(focusIdx = idx)
            })
        }
        val speedIdx = actions.size
        actions.add("Speed: $speedLabel  (Tap to switch)" to {
            gemini().setSpeechRateOption(nextRate, preview = true)
            showVoicePickerSheet(focusIdx = speedIdx)
        })
        actions.add("Done" to { openGemini() })

        showGlassActionSheet(
            heading = "Gemini Indian Voice Picker  •  Tap any voice to preview",
            accent = LiquidTheme.ACCENT_CYAN,
            returnFocus = tabButtons[activeTab],
            initialFocusIdx = focusIdx.coerceIn(0, actions.lastIndex),
            actions = actions
        )
    }

    private fun openGemini() {
        val menuReturn = closeOverlaysForGemini()
        if (!isGeminiShowing()) {
            overlayReturnFocus = menuReturn ?: currentFocus ?: tabButtons[activeTab]
            mainCol.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            mainCol.clearFocus()
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        gemini().openAndListen(granted)
        geminiOverlay.bringToFront()
    }

    private fun openGeminiWithQuery(query: String) {
        val menuReturn = closeOverlaysForGemini()
        overlayReturnFocus = menuReturn ?: currentFocus ?: tabButtons[activeTab]
        mainCol.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        mainCol.clearFocus()
        gemini().openWithQuery(query)
        geminiOverlay.bringToFront()
    }

    /**
     * A menu or the standby clock in front: close it, or Gemini opened behind it (heard, not seen).
     * Returns where focus was before that menu, for when Gemini closes.
     */
    private fun closeOverlaysForGemini(): View? {
        var returnTo: View? = null
        if (::appActionOverlay.isInitialized && appActionOverlay.visibility == View.VISIBLE) {
            returnTo = overlayReturnFocus
            hideActionOverlay()
        }
        if (::standbyOverlay.isInitialized && standbyOverlay.visibility == View.VISIBLE) {
            returnTo = returnTo ?: overlayReturnFocus
            dismissStandbyClock()
        }
        return returnTo
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (isGeminiShowing()) {
                geminiOverlay.startListening(true)
            }
        }
    }

    private fun buildStandbyOverlay(): FrameLayout {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissStandbyClock() }
        }
        standbyContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(LiquidTheme.dp(context, 32f), LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 32f), LiquidTheme.dp(context, 16f))
        }
        standbyTimeText = TextView(this).apply {
            textSize = LiquidTheme.Type.DISPLAY_XL
            setTextColor(0xFFF8FAFC.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            letterSpacing = -0.02f
            maxLines = 1
            gravity = Gravity.CENTER
        }
        standbyDateText = TextView(this).apply {
            textSize = LiquidTheme.Type.BODY_LARGE
            setTextColor(0xFF94A3B8.toInt())
            gravity = Gravity.CENTER
        }
        standbyStatusText = TextView(this).apply {
            textSize = LiquidTheme.Type.LABEL
            setTextColor(LiquidTheme.ACCENT_CYAN)
            gravity = Gravity.CENTER
            setPadding(LiquidTheme.dp(context, 14f), LiquidTheme.dp(context, 6f), LiquidTheme.dp(context, 14f), LiquidTheme.dp(context, 6f))
            background = LiquidTheme.solidPill(context, 0x2638BDF8, 12f)
        }
        standbyContent.addView(standbyTimeText)
        standbyContent.addView(standbyDateText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 6f)
        })
        standbyContent.addView(standbyStatusText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(this@MainActivity, 18f)
        })
        overlay.addView(standbyContent, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return overlay
    }

    private fun updateClockUi() {
        val now = Date()
        val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
        val dateFmt = SimpleDateFormat("EEEE, MMM d", Locale.getDefault())
        val timeStr = timeFmt.format(now)
        if (sleepRemainingSec > 0) {
            val mins = (sleepRemainingSec + 59) / 60
            // Sleep timer running: moon icon and minutes left beside the time.
            clockText.text = "${mins}m  •  $timeStr"
            clockText.setTextColor(LiquidTheme.ACCENT_GOLD)
            setLineIcon(clockText, R.drawable.ic_line_moon, 15f)
        } else {
            clockText.text = timeStr
            clockText.setTextColor(LiquidTheme.TEXT_PRIMARY)
            setLineIcon(clockText, null)
        }
        if (::standbyTimeText.isInitialized) {
            standbyTimeText.text = timeStr
            standbyDateText.text = dateFmt.format(now)
            standbyStatusText.text = when {
                sleepDimmed -> "Sleep Timer Ended  •  Press OK or Back to wake"
                sleepRemainingSec > 0 -> {
                    val m = sleepRemainingSec / 60
                    val s = sleepRemainingSec % 60
                    String.format(Locale.getDefault(), "⏲ Sleep Timer  %02d:%02d  •  Press any key to exit", m, s)
                }
                else -> "StandBy Clock  •  Press any key to return"
            }
            if (standbyOverlay.visibility == View.VISIBLE) {
                sleepDriftTick = (sleepDriftTick + 1) % 8
                val dx = ((sleepDriftTick % 3) - 1) * LiquidTheme.dpF(this, 14f)
                val dy = (((sleepDriftTick / 3) % 3) - 1) * LiquidTheme.dpF(this, 10f)
                standbyContent.animate().translationX(dx).translationY(dy).setDuration(900L).start()
            }
        }
    }

    private fun refreshSubscriptionsUi() {
        PlatformAccess.update(prefs, allApps)
        if (::subscriptionsPill.isInitialized) {
            subscriptionsPill.text = SUBSCRIPTIONS_PILL_TEXT
        }
        if (::dockAdapter.isInitialized) dockAdapter.refreshBadges()
        if (::appsGridAdapter.isInitialized) appsGridAdapter.refreshBadges()
    }

    private fun showSubscriptionsSheet() {
        val statuses = SubscriptionTracker.getAllStatuses(prefs, allApps)
        val actions = statuses.map { st ->
            val detail = when {
                st.expiryMs == null -> "Not Set (Click to add countdown)"
                (st.daysRemaining ?: 0) <= 0 -> "Expired (${st.formattedDate})"
                else -> "${st.daysRemaining}d left • Ends ${st.formattedDate}"
            }
            "${st.service.displayName}  —  $detail" to {
                showSubscriptionDurationPicker(st.service)
            }
        } + ("Close" to {})

        showGlassActionSheet(
            heading = "OTT Subscriptions & Expiry Tracker",
            accent = LiquidTheme.ACCENT_GOLD,
            returnFocus = if (::subscriptionsPill.isInitialized) subscriptionsPill else statusChip,
            actions = actions
        )
    }

    private fun showSubscriptionDurationPicker(svc: TrackedSubscription) {
        val cur = SubscriptionTracker.getStatus(prefs, svc)
        val curNote = if (cur.formattedDate != null) " (${cur.daysRemaining}d left • ${cur.formattedDate})" else ""
        val actions = listOf(
            "7 Days (1 Week)" to {
                SubscriptionTracker.setDaysRemaining(prefs, svc.id, 7)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "15 Days" to {
                SubscriptionTracker.setDaysRemaining(prefs, svc.id, 15)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "30 Days (1 Month)" to {
                SubscriptionTracker.setDaysRemaining(prefs, svc.id, 30)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "90 Days (3 Months)" to {
                SubscriptionTracker.setDaysRemaining(prefs, svc.id, 90)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "180 Days (6 Months)" to {
                SubscriptionTracker.setDaysRemaining(prefs, svc.id, 180)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "365 Days (1 Year)" to {
                SubscriptionTracker.setDaysRemaining(prefs, svc.id, 365)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "Clear ${svc.displayName} Expiry" to {
                SubscriptionTracker.clearSubscription(prefs, svc.id)
                refreshSubscriptionsUi()
                showSubscriptionsSheet()
            },
            "◀  Back to All Subscriptions" to { showSubscriptionsSheet() }
        )
        showGlassActionSheet(
            heading = "${svc.displayName} Plan$curNote",
            accent = LiquidTheme.ACCENT_GOLD,
            returnFocus = if (::subscriptionsPill.isInitialized) subscriptionsPill else statusChip,
            actions = actions
        )
    }

    private fun forceRefreshDailyCatalog() {
        Toast.makeText(this, "Refreshing today's movies across all genres...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val updated = catalog.refreshLiveCatalog(this@MainActivity, force = true)
            refreshPersonalizedData()
            updateHero(personalHero())
            updateTrendingSpotlight(catalog.getTrendingSpotlight())
            Toast.makeText(
                this@MainActivity,
                if (updated) "Today's movies updated across all genres!" else "Daily genres refreshed.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * What Jarvis & Friday fixed and what is still open, in a few lines of plain Hindi. Their own
     * technical notes stay in the notebook. Checking again keeps the sheet open and shows progress
     * on the button; marking a problem solved uses the shared Undo countdown.
     */
    private fun showAgentNotebookSheet(statusLine: String? = null, focusIdx: Int = 0) {
        // A rebuild (e.g. a check finishing) removes the button showing "Undo (n)": settle that
        // pending action first, so the new sheet shows it done instead of an orphaned countdown.
        commitPendingUndo()
        val todos = DailyReport.openNotes(this)
        overlayReturnFocus = statusChip
        appActionOverlay.removeAllViews()
        notesSheetOpen = true
        fun dp(v: Float) = LiquidTheme.dp(this, v)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            clipChildren = false
            clipToPadding = false
            background = LiquidTheme.sheetDrawable(context)
            setPadding(dp(24f), dp(20f), dp(24f), dp(16f))
        }
        panel.addView(TextView(this).apply {
            text = "Jarvis & Friday"
            textSize = LiquidTheme.Type.TITLE
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val subtitle = TextView(this).apply {
            text = statusLine.orEmpty()
            textSize = LiquidTheme.Type.LABEL
            setTextColor(LiquidTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = if (statusLine.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        panel.addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2f)
        })
        val reportText = TextView(this).apply {
            text = DailyReport.current(this@MainActivity, prefs)
            textSize = LiquidTheme.Type.BODY_LARGE
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            setLineSpacing(0f, 1.2f)
        }
        panel.addView(reportText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10f)
            bottomMargin = dp(8f)
        })
        // Their record so far: days run, repairs, mistakes.
        panel.addView(TextView(this).apply {
            text = com.liquidtv.launcher.data.TrustRecord.short(com.liquidtv.launcher.data.TrustRecord.current(this@MainActivity))
            textSize = LiquidTheme.Type.LABEL
            setTextColor(LiquidTheme.TEXT_SECONDARY)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16f) })

        val buttons = ArrayList<TextView>()
        fun addButton(label: String, onClick: (TextView) -> Unit) {
            lateinit var btn: TextView
            btn = makeHeroButton(label, false, scaleTarget = 1.03f) { onClick(btn) }.apply {
                id = View.generateViewId()
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            buttons.add(btn)
            panel.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            })
        }
        var running = false
        fun runAgents(btn: TextView, doneText: String, job: suspend () -> String) {
            if (running) return
            running = true
            val original = btn.text
            btn.text = "काम चल रहा है…"
            val pulse = android.animation.ObjectAnimator.ofFloat(btn, View.ALPHA, 1f, 0.55f).apply {
                duration = 650
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
            scope.launch {
                val line = try {
                    job()
                    doneText
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("LiquidTV_Agents", "Run from the notes sheet failed: ${e.message}")
                    "पूरा नहीं हो पाया, थोड़ी देर बाद फिर कोशिश करें"
                }
                pulse.cancel()
                btn.alpha = 1f
                btn.text = original
                running = false
                refreshPersonalizedData()
                updateHero(personalHero())
                updateTrendingSpotlight(catalog.getTrendingSpotlight())
                if (notesSheetOpen) showAgentNotebookSheet(line, buttons.indexOf(btn).coerceAtLeast(0))
                else Toast.makeText(this@MainActivity, line, Toast.LENGTH_LONG).show()
            }
        }
        addButton("अभी जाँच करो") { b ->
            runAgents(b, "जाँच अभी पूरी हुई") {
                TvGuardianAgent.runOptimizationCycle(this@MainActivity, catalog, artworkLoader, appRepo, prefs, allApps, ownerAsked = true)
            }
        }
        addButton("ट्रेंडिंग शो ताज़ा करो") { b ->
            runAgents(b, "ट्रेंडिंग शो ताज़ा हो गए") { TvGuardianAgent.fetchTeamLiveWebIntel(this@MainActivity, catalog) }
        }
        val rules = com.liquidtv.launcher.data.OwnerRules.all(this)
        addButton(if (rules.isEmpty()) "आपके नियम" else "आपके नियम (${rules.size})") { showOwnerRulesSheet() }
        // One button per open problem (several notes can be about the same one).
        for ((problem, notes) in todos.groupBy { OwnerReport.pending(it.text) }.entries.filter { it.key != null }.take(2)) {
            val label = "✓  लिस्ट से हटाओ: $problem"
            addButton(label) { b ->
                when {
                    isUndoArmedOn(b) -> cancelPendingUndo()
                    b.tag == "done" -> Unit
                    else -> armUndo(b, label) {
                        notes.forEach { AgentNotebook.completeTodo(this, it.text, author = "Jarvis & Friday") }
                        // Still broken? Then the next scan notes it again, but the owner has said not to list it.
                        com.liquidtv.launcher.data.BugLedger.ownerDismissed(this, notes.map { it.text })
                        b.tag = "done"
                        b.text = "✓  हटा दिया: $problem"
                        b.alpha = 0.6f
                        reportText.text = DailyReport.current(this, prefs)
                    }
                }
            }
        }
        addButton("Close") { hideActionOverlay() }

        // Focus stays inside the sheet's buttons.
        for (i in buttons.indices) {
            val b = buttons[i]
            b.nextFocusUpId = buttons[(i - 1 + buttons.size) % buttons.size].id
            b.nextFocusDownId = buttons[(i + 1) % buttons.size].id
            b.nextFocusLeftId = b.id
            b.nextFocusRightId = b.id
        }
        mainCol.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        mainCol.clearFocus()
        appActionOverlay.addView(panel, FrameLayout.LayoutParams(dp(560f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        LiquidTheme.applyNewYorkTree(panel)
        LiquidTheme.legibleTree(panel)
        reportText.typeface = LiquidTheme.labelFont()
        appActionOverlay.visibility = View.VISIBLE
        appActionOverlay.bringToFront()
        val target = buttons.getOrNull(focusIdx) ?: buttons.first()
        target.post { target.requestFocus() }
    }

    /** The owner's standing rules, one button each to take it off the list; [removed] can be brought back. */
    private fun showOwnerRulesSheet(removed: com.liquidtv.launcher.data.OwnerRules.Rule? = null) {
        val rules = com.liquidtv.launcher.data.OwnerRules.all(this)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        rules.forEach { r ->
            actions += "हटाओ: ${com.liquidtv.launcher.data.OwnerRules.describe(r)}" to {
                com.liquidtv.launcher.data.OwnerRules.remove(this, r.id)
                showOwnerRulesSheet(removed = r)
            }
        }
        removed?.let { r ->
            actions += "वापस लाओ: ${com.liquidtv.launcher.data.OwnerRules.describe(r)}" to {
                com.liquidtv.launcher.data.OwnerRules.add(this, r)
                showOwnerRulesSheet()
            }
        }
        actions += "Close" to {}
        showGlassActionSheet(
            heading = if (rules.isEmpty()) "अभी कोई नियम नहीं है। mic दबाकर कहिए: रात 10 बजे के बाद आवाज़ कम रखना" else "आपके नियम",
            accent = LiquidTheme.FOCUS_PRIMARY,
            returnFocus = statusChip,
            actions = actions
        )
    }

    private fun showClockAndSleepSheet() {
        // A running timer comes first (with how long is left), then the two groups, each named:
        // screensavers and sleep timers used to be one mixed list.
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        val icons = mutableListOf<Int?>()
        fun add(icon: Int?, label: String, fn: () -> Unit) { actions.add(label to fn); icons.add(icon) }
        val heading = if (sleepRemainingSec > 0) {
            val mins = (sleepRemainingSec + 59) / 60
            add(R.drawable.ic_line_close, "Cancel sleep timer") { cancelSleepTimer() }
            "Clock & Sleep Timer  •  TV sleeps in $mins min"
        } else "Clock & Sleep Timer"
        add(R.drawable.ic_line_palette, "Screensaver: Google TV wallpaper") {
            if (!GoogleWallpaperController.launchGoogleAmbient(this)) {
                GoogleWallpaperController.openGoogleAmbientSettings(this)
            }
        }
        add(R.drawable.ic_line_history, "Screensaver: StandBy clock") { openStandbyClock(sleepBlackout = false) }
        for (m in listOf(15, 30, 60)) add(R.drawable.ic_line_moon, "Sleep in $m minutes") { startSleepTimer(m) }
        add(R.drawable.ic_line_close, "Close") {}

        showGlassActionSheet(
            heading = heading,
            accent = LiquidTheme.FOCUS_PRIMARY,
            returnFocus = clockText,
            actions = actions,
            icons = icons
        )
    }

    private fun openStandbyClock(sleepBlackout: Boolean) {
        sleepDimmed = sleepBlackout
        overlayReturnFocus = currentFocus ?: clockText
        mainCol.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        mainCol.clearFocus()
        updateClockUi()
        standbyContent.alpha = if (sleepBlackout) 0.16f else 1f
        if (sleepBlackout) {
            window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        }
        standbyOverlay.alpha = 0f
        standbyOverlay.visibility = View.VISIBLE
        standbyOverlay.bringToFront()
        standbyOverlay.animate().alpha(1f).setDuration(LiquidTheme.Motion.NORMAL).start()
        standbyOverlay.requestFocus()
    }

    private fun dismissStandbyClock() {
        if (standbyOverlay.visibility != View.VISIBLE) return
        if (sleepDimmed) {
            sleepDimmed = false
            window.attributes = window.attributes.apply { screenBrightness = -1f }
            val am = getSystemService(AUDIO_SERVICE) as? AudioManager
            am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
        standbyOverlay.visibility = View.GONE
        mainCol.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        // Taken now: the posted step ran after overlayReturnFocus was cleared, so focus always went
        // to the clock.
        val target = overlayReturnFocus ?: clockText
        overlayReturnFocus = null
        target.post { target.requestFocus() }
    }

    private fun startSleepTimer(minutes: Int) {
        sleepDeadlineElapsed = android.os.SystemClock.elapsedRealtime() + minutes * 60_000L
        sleepRemainingSec = minutes * 60
        clockHandler.removeCallbacks(sleepTick)
        clockHandler.postDelayed(sleepTick, 1000L)
        updateClockUi()
        Toast.makeText(this, "Sleep timer set for $minutes minutes", Toast.LENGTH_SHORT).show()
    }

    private fun cancelSleepTimer() {
        sleepDeadlineElapsed = 0L
        sleepRemainingSec = 0
        clockHandler.removeCallbacks(sleepTick)
        updateClockUi()
        Toast.makeText(this, "Sleep timer cancelled", Toast.LENGTH_SHORT).show()
    }

    private fun triggerSleepTimeout() {
        sleepDeadlineElapsed = 0L
        sleepRemainingSec = 0
        clockHandler.removeCallbacks(sleepTick)
        updateClockUi()
        if (launcherResumed) {
            showSleepScreen()
            return
        }
        // Another app is in front (a film, YouTube…): muting alone left its picture on all night.
        // Put the TV to sleep (standby, like the remote's power key); if it is still on a moment
        // later, bring the launcher's dark sleep screen to the front instead.
        val asked = RemoteButtonService.sleepTv()
        clockHandler.postDelayed({
            val pm = getSystemService(POWER_SERVICE) as? android.os.PowerManager
            if (!asked || pm?.isInteractive != false) {
                pendingSleepScreen = true
                try {
                    startActivity(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Exception) {
                }
            }
        }, if (asked) 2500L else 0L)
    }

    /** Sleep timer ended on the launcher: sound off and the dimmed standby clock. */
    private fun showSleepScreen() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager
        am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        openStandbyClock(sleepBlackout = true)
    }

    /** The list and adapter position the remote last rested on, to put focus back if it is lost. */
    private var lastListFocus: Pair<RecyclerView, Int>? = null
    private var lastMoveKeyAt = 0L
    private var focusGuardInstalled = false

    /**
     * When a list lays itself out mid-scroll (an arrow key held down) it can remove the tile that
     * has focus; Android then hands focus to the first view on screen, the top bar's Wi-Fi button.
     * Focus goes back to the same item instead.
     */
    private fun installListFocusGuard() {
        if (focusGuardInstalled) return
        focusGuardInstalled = true
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null) return@addOnGlobalFocusChangeListener
            restUnusedParts(new)
            if (old != null) rewindLeftRow(old, new)
            val row = rowOf(new) as? RecyclerView
            if (row != null) {
                var item: View = new
                while (item.parent !== row) item = item.parent as? View ?: return@addOnGlobalFocusChangeListener
                val pos = row.getChildAdapterPosition(item)
                if (pos != RecyclerView.NO_POSITION) lastListFocus = row to pos
                return@addOnGlobalFocusChangeListener
            }
            val lost = old == null || !old.isAttachedToWindow
            val recent = android.os.SystemClock.uptimeMillis() - lastMoveKeyAt < 1500
            val (list, pos) = lastListFocus ?: return@addOnGlobalFocusChangeListener
            if (lost && recent && ::topBar.isInitialized && isInside(new, topBar) && list.isShown &&
                appActionOverlay.visibility != View.VISIBLE
            ) {
                focusRowItemWhenReady(list, pos)
            }
        }
    }

    /** The top bar and the heroes are drawn as one picture each while the remote is elsewhere. */
    private fun restUnusedParts(focused: View) {
        val parts = listOfNotNull(if (::topBar.isInitialized) topBar else null, heroCardView, trendingCardView)
        for (part in parts) LiquidTheme.restAsPicture(part, active = isInside(focused, part))
    }

    /**
     * UP or DOWN held in a grid moves focus faster than the grid can scroll. While the focused card
     * is still off the screen the next repeat waits, so focus never runs away from what is shown.
     */
    private fun gridIsCatchingUp(): Boolean {
        val current = currentFocus ?: return false
        val grid = rowOf(current) as? RecyclerView ?: return false
        if (grid.layoutManager?.canScrollVertically() != true || grid.scrollState == RecyclerView.SCROLL_STATE_IDLE) return false
        var item: View = current
        while (item.parent !== grid) item = item.parent as? View ?: return false
        return item.top < 0 || item.bottom > grid.height
    }

    /**
     * A row the remote has left goes back to its first card (DOWN enters it there anyway): left
     * scrolled, it hid its first cards, such as Netflix in Pinned Apps.
     */
    private fun rewindLeftRow(old: View, new: View) {
        val row = rowOf(old) as? RecyclerView ?: return
        if (row.layoutManager?.canScrollHorizontally() != true || isInside(new, row) || !isInside(new, mainCol)) return
        row.postDelayed({
            if (!row.hasFocus() && appActionOverlay.visibility != View.VISIBLE) row.scrollToPosition(0)
        }, 250L)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        installListFocusGuard()
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
            lastMoveKeyAt = android.os.SystemClock.uptimeMillis()
            if ((event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) && gridIsCatchingUp()) return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // DOWN or OK on a tab that is still waiting to switch: switch now, so DOWN enters the
            // page the user is looking at.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                if (pendingTab != null) flushPendingTab()
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT ->
                    if (focusActiveTabWhenEnteringTabs(View.FOCUS_LEFT) || moveAlongTopBar(View.FOCUS_LEFT) || holdFocusAtRowEdge(View.FOCUS_LEFT)) return true
                KeyEvent.KEYCODE_DPAD_RIGHT ->
                    if (focusActiveTabWhenEnteringTabs(View.FOCUS_RIGHT) || moveAlongTopBar(View.FOCUS_RIGHT) || holdFocusAtRowEdge(View.FOCUS_RIGHT)) return true
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
            // DOWN from a filter that hasn't switched yet: switch, and enter its row once the new
            // cards are in place (the old ones are about to leave).
            if (flushPendingFilter()) {
                filterSwitchHandler.postDelayed({ focusFirstOptionOfNextRow() }, 150L)
                return true
            }
            if (focusFirstOptionOfNextRow()) return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN && focusSelectedOptionAbove()) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * DOWN into another row lands on that row's first option, not on whichever option happens to
     * sit under the current one. Selector rows (app categories, trending filters) land on the
     * selected option instead, since focusing one switches what the page shows. Moving down inside
     * a row (the apps grid) is left alone. Returns false to let normal focus handling run.
     */
    private fun focusFirstOptionOfNextRow(): Boolean {
        if (!::mainCol.isInitialized) return false
        if (::standbyOverlay.isInitialized && standbyOverlay.visibility == View.VISIBLE) return false
        val current = currentFocus ?: return false
        if (!isInside(current, mainCol)) return false
        // Moving down inside the same row (the apps grid) keeps the normal behaviour.
        // A row named with nextFocusDownId wins (the hero's buttons name the pinned apps, so DOWN
        // doesn't stop on the "Subscriptions" pill, which is nearer but at the far right).
        if (current.nextFocusDownId != View.NO_ID) {
            val named = mainCol.findViewById<View>(current.nextFocusDownId)
            if (named is RecyclerView && named.isShown && (named.adapter?.itemCount ?: 0) > 0) {
                val lm = named.layoutManager
                lm?.findViewByPosition(0)?.let { return it.requestFocus() }
                named.scrollToPosition(0)
                named.post { (lm?.findViewByPosition(0) ?: named.getChildAt(0))?.requestFocus() }
                return true
            }
        }
        val currentRow: View = rowOf(current) ?: (current.parent as? View ?: return false)
        val next = current.focusSearch(View.FOCUS_DOWN)
        if (next != null && isInside(next, currentRow)) return false

        // The next row is the nearest one below, even if it doesn't reach under the current option
        // (Android's own search skipped the app categories when pressing DOWN from the clock).
        val loc = IntArray(2)
        current.getLocationOnScreen(loc)
        val currentCenterY = loc[1] + current.height / 2
        var nearest: View? = null
        var nearestTop = Int.MAX_VALUE
        val all = ArrayList<View>()
        mainCol.addFocusables(all, View.FOCUS_DOWN)
        for (v in all) {
            if (!v.isShown || isInside(v, currentRow)) continue
            v.getLocationOnScreen(loc)
            if (loc[1] >= currentCenterY && loc[1] < nearestTop) {
                nearestTop = loc[1]
                nearest = v
            }
        }
        val row = rowOf(nearest ?: return false) ?: return nearest.requestFocus()

        if (row is RecyclerView) {
            val lm = row.layoutManager ?: return false
            if ((row.adapter?.itemCount ?: 0) == 0) return false
            val first = lm.findViewByPosition(0)
            if (first != null) return first.requestFocus()
            row.scrollToPosition(0)
            row.post { (lm.findViewByPosition(0) ?: row.getChildAt(0) ?: next)?.requestFocus() }
            return true
        }

        val target: View? = when {
            appCatButtons.values.any { isInside(it, row) } ->
                appCatButtons[if (activeAppCategory == AppCategory.UNINSTALL) AppCategory.ALL else activeAppCategory]
            trendingFilterButtons.values.any { isInside(it, row) } -> trendingFilterButtons[activeTrendingFilter]
            liveFilterButtons.values.any { isInside(it, row) } -> liveFilterButtons[activeLiveFilter]
            else -> ArrayList<View>().also { row.addFocusables(it, View.FOCUS_FORWARD) }.firstOrNull { it.isShown }
        }
        if (target == null || !target.isShown) return false
        return target.requestFocus()
    }

    /**
     * UP into the top bar lands on the open page's tab, and UP into a filter row on the filter that
     * is on: the nearest button by distance was Settings (from Play Now) or a filter nobody chose.
     */
    private fun focusSelectedOptionAbove(): Boolean {
        if (!::mainCol.isInitialized || !::topBar.isInitialized) return false
        if (appActionOverlay.visibility == View.VISIBLE) return false
        if (::standbyOverlay.isInitialized && standbyOverlay.visibility == View.VISIBLE) return false
        val current = currentFocus ?: return false
        if (!isInside(current, mainCol) || isInside(current, topBar)) return false
        val next = current.focusSearch(View.FOCUS_UP) ?: return false
        if (isInside(next, topBar)) {
            (pageFor(activeTab) as? ScrollView)?.smoothScrollTo(0, 0)
            return tabButtons[activeTab]?.requestFocus() == true
        }
        val row = rowOf(next) ?: return false
        if (isInside(current, row)) return false
        val target: View? = when {
            trendingFilterButtons.values.any { it === next } -> trendingFilterButtons[activeTrendingFilter]
            appCatButtons.values.any { it === next } || (::uninstallAppsButton.isInitialized && next === uninstallAppsButton) ->
                if (activeAppCategory == AppCategory.UNINSTALL) uninstallAppsButton else appCatButtons[activeAppCategory]
            liveFilterButtons.values.any { it === next } || (::liveScopeButton.isInitialized && next === liveScopeButton) ||
                (::liveSearchButton.isInitialized && next === liveSearchButton) ->
                if (liveSearchQuery != null) liveSearchButton else liveFilterButtons[activeLiveFilter]
            else -> null
        }
        return target?.isShown == true && target.requestFocus()
    }

    /** The row a focusable belongs to: its list (RecyclerView), else its nearest horizontal LinearLayout. */
    /**
     * LEFT on a row's first item or RIGHT on its last stays put (with a small nudge), instead of
     * jumping to the top bar or another row. The top bar itself is left alone.
     */
    private fun holdFocusAtRowEdge(direction: Int): Boolean {
        if (!::mainCol.isInitialized) return false
        if (appActionOverlay.visibility == View.VISIBLE) return false
        val current = currentFocus ?: return false
        if (!isInside(current, mainCol) || (::topBar.isInitialized && isInside(current, topBar))) return false
        val row = rowOf(current) ?: return false
        val next = current.focusSearch(direction)
        // A horizontal list moves by adapter position, not by Android's geometric search: with
        // RIGHT held down the list is mid-scroll, the search could hand back a tile that was being
        // recycled, and when it was taken off screen focus fell to the top bar (Wi-Fi, Settings).
        if (row is RecyclerView && row.layoutManager?.let { it.canScrollHorizontally() && !it.canScrollVertically() } == true) {
            var item: View = current
            while (item.parent !== row) item = item.parent as? View ?: return false
            val pos = row.getChildAdapterPosition(item)
            if (pos == RecyclerView.NO_POSITION) return true
            // While the list is still scrolling or laying out from the last step, swallow the
            // repeat: moving onto a tile mid-layout is what lost focus to the top bar.
            if (row.scrollState != RecyclerView.SCROLL_STATE_IDLE || row.isLayoutRequested || row.hasPendingAdapterUpdates()) return true
            val target = if (direction == View.FOCUS_LEFT) pos - 1 else pos + 1
            val count = row.adapter?.itemCount ?: 0
            if (target in 0 until count) {
                focusRowItemWhenReady(row, target)
                return true
            }
            // At the first or last item: fall through to the edge nudge below.
        } else if (next != null && isInside(next, row)) {
            return false
        }
        // RIGHT from the last Live TV filter goes on to the Search button beside the filters.
        if (direction == View.FOCUS_RIGHT && ::liveSearchButton.isInitialized &&
            current === liveFilterButtons[LiveFilter.values().last()]
        ) return liveSearchButton.requestFocus()
        // LEFT from the first Live TV filter reaches the language button.
        if (direction == View.FOCUS_LEFT && ::liveScopeButton.isInitialized &&
            current === liveFilterButtons[LiveFilter.values().first()]
        ) return liveScopeButton.requestFocus()
        // RIGHT from the last app filter reaches the Uninstall Apps button at the far right.
        if (direction == View.FOCUS_RIGHT && ::uninstallAppsButton.isInitialized &&
            current === appCatButtons[AppCategory.TOOLS]
        ) return uninstallAppsButton.requestFocus()
        val atEdge = if (row is RecyclerView) {
            var item: View = current
            while (item.parent !== row) item = item.parent as? View ?: return false
            val pos = row.getChildAdapterPosition(item)
            val count = row.adapter?.itemCount ?: 0
            // Mid-scroll (RIGHT held down) the item may have no position yet: keep the key in the
            // row rather than let Android send focus to the top bar.
            if (pos == RecyclerView.NO_POSITION) return true
            val span = (row.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)?.spanCount ?: 0
            val edge = when {
                span > 1 && direction == View.FOCUS_LEFT -> pos % span == 0
                span > 1 -> pos % span == span - 1 || pos == count - 1
                direction == View.FOCUS_LEFT -> pos == 0
                else -> pos == count - 1
            }
            if (!edge) {
                // Holding RIGHT / LEFT scrolls faster than the list lays out its next item, so
                // Android's search found nothing in the row and jumped to the top bar (Wi-Fi,
                // tabs). Move to the neighbour ourselves once the list has drawn it.
                val target = if (direction == View.FOCUS_LEFT) pos - 1 else pos + 1
                focusRowItemWhenReady(row, target)
                return true
            }
            true
        } else true
        if (!atEdge) return false
        val nudge = LiquidTheme.dp(this, 6f).toFloat() * if (direction == View.FOCUS_LEFT) -1 else 1
        current.animate().cancel()
        current.animate().translationX(nudge).setDuration(70).withEndAction {
            current.animate().translationX(0f).setDuration(120).start()
        }.start()
        return true
    }

    /** Scrolls [row] to [position] and focuses that item as soon as it has been laid out. */
    private fun focusRowItemWhenReady(row: RecyclerView, position: Int, triesLeft: Int = 6) {
        val lm = row.layoutManager ?: return
        val view = lm.findViewByPosition(position)
        if (view != null && view.isShown) {
            view.requestFocus()
            return
        }
        if (triesLeft == 6) row.scrollToPosition(position)
        if (triesLeft > 0) row.postDelayed({ focusRowItemWhenReady(row, position, triesLeft - 1) }, 16L)
    }

    /** Scrolls the current page back to its top and puts focus on its tab. */
    private fun scrollPageToTopAndFocusTab() {
        when (val page = pageFor(activeTab)) {
            is ScrollView -> page.smoothScrollTo(0, 0)
            else -> findRecycler(page)?.scrollToPosition(0)
        }
        tabButtons[activeTab]?.requestFocus()
    }

    private fun findRecycler(v: View): RecyclerView? {
        if (v is RecyclerView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findRecycler(v.getChildAt(i))?.let { return it }
        return null
    }

    /** HOME while already on the launcher: close sheets and go to the top of For You. */
    private fun goHomeTop() {
        if (appActionOverlay.visibility == View.VISIBLE) {
            // Not back to the button that opened the sheet: HOME goes to For You, focus included.
            overlayReturnFocus = tabButtons[Tab.FOR_YOU]
            hideActionOverlay()
        }
        if (isGeminiShowing()) geminiOverlay.dismiss()
        pendingTab = null
        if (activeTab != Tab.FOR_YOU) selectTab(Tab.FOR_YOU, animated = true)
        scrollPageToTopAndFocusTab()
    }

    private fun rowOf(view: View): ViewGroup? {
        var p = view.parent
        var horizontal: ViewGroup? = null
        while (p is ViewGroup && p !== mainCol) {
            if (p is RecyclerView) return p
            if (horizontal == null && p is LinearLayout && p.orientation == LinearLayout.HORIZONTAL) horizontal = p
            p = p.parent
        }
        return horizontal
    }

    private fun isInside(view: View, ancestor: View): Boolean {
        var v: Any? = view
        while (v is View) {
            if (v === ancestor) return true
            v = v.parent
        }
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (::standbyOverlay.isInitialized && standbyOverlay.visibility == View.VISIBLE) {
            dismissStandbyClock()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_SEARCH ||
            keyCode == KeyEvent.KEYCODE_VOICE_ASSIST ||
            keyCode == KeyEvent.KEYCODE_ASSIST ||
            keyCode == 261
        ) {
            openGemini()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (appActionOverlay.visibility == View.VISIBLE) {
                val back = sheetBack
                hideActionOverlay()
                back?.invoke()
                return true
            }
            if (isGeminiShowing()) {
                geminiOverlay.dismiss()
                return true
            }
            // BACK from inside a page first returns to the top of that page and its tab.
            val f = currentFocus
            if (f != null && ::topBar.isInitialized && !isInside(f, topBar)) {
                scrollPageToTopAndFocusTab()
                return true
            }
            if (activeTab != Tab.FOR_YOU) {
                selectTab(Tab.FOR_YOU, animated = true)
                tabButtons[Tab.FOR_YOU]?.requestFocus()
                return true
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val REQ_MIC = 101
        private const val MANAGE_PINS_PKG = "__liquidtv_manage_pins__"
        private const val SUBSCRIPTIONS_PILL_TEXT = "Subscriptions"
        private const val TAB_SWITCH_DELAY_MS = 450L
        /** How long a top-bar icon's name stays under it (Wi-Fi, Settings, Boost RAM, Inputs). */
        private const val ICON_TIP_VISIBLE_MS = 1000L
        /** Side margin of the bar and pages: TV safe area (~5% of the 960dp-wide screen). */
        private const val PAGE_SIDE_DP = 48f
        private const val VLC_PKG = "org.videolan.vlc"
        private const val LIVE_PRELOAD_DELAY_MS = 6000L
        private const val RESUME_CHECKS_INTERVAL_MS = 5 * 60_000L
        private const val UNDO_SECONDS = 5
        private const val WATCHED_LABEL = "✓  Mark watched"
        private const val ICON_BUTTON_DP = 34f
        private const val RAM_GAUGE_INTERVAL_MS = 10_000L
        private const val RAM_PULSE_EVERY_MS = 1_800L
        private const val RAM_LEVEL_OK = 0
        private const val RAM_LEVEL_FILLING = 1
        private const val RAM_LEVEL_HEAVY = 2
        private const val RAM_LEVEL_FULL = 3
        private const val ICON_DP = 17f
        private const val RAM_BOOST_ANIM_MS = 1400L
        private const val RAM_BOOST_RESULT_MS = 2600L
        private const val APPS_HINT_TEXT = "Long-press OK on an app  →  Pin / Uninstall"
        @Volatile private var liveInstance: java.lang.ref.WeakReference<MainActivity>? = null
        private const val HERO_ROTATE_MS = 12_000L
        private const val HERO_IDLE_MS = 20_000L
    }
}
