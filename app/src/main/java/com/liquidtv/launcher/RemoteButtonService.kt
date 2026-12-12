package com.liquidtv.launcher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.liquidtv.launcher.data.AdBlockController
import com.liquidtv.launcher.data.AdBlockProfile
import java.lang.ref.WeakReference

/**
 * Maps TV remote hardware Assistant/Voice keys globally to LiquidTV Gemini AI
 * and fulfills Gemini voice TV Power Off / Restart requests via Global Actions.
 */
class RemoteButtonService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    // Separate handler: power-dialog code clears mainHandler, which must not cancel long-press detection.
    private val keyHandler = Handler(Looper.getMainLooper())
    private var pictureModePopup: PictureModePopup? = null
    private var micLongPressFired = false
    private val micLongPress = Runnable {
        micLongPressFired = true
        showPictureModeOverlay()
    }

    // Picture tuning guard: re-applies the expert values (and TV-wide AI sharpness / night values)
    // whenever picture_mode changes from anywhere, and when day turns to night or back.
    private val pictureHandler = Handler(Looper.getMainLooper())
    private var lastNight: Boolean? = null
    private val applyTuning = Runnable {
        val mode = PictureTuning.currentMode(this)
        if (mode >= 0) PictureTuning.applyFor(this, mode)
    }
    private val applyTuningLate = Runnable { applyTuning.run() }
    private val pictureModeObserver = object : android.database.ContentObserver(pictureHandler) {
        override fun onChange(selfChange: Boolean) {
            PictureTuning.lastModeChangeMs = System.currentTimeMillis()
            pictureHandler.removeCallbacks(applyTuning)
            pictureHandler.removeCallbacks(applyTuningLate)
            pictureHandler.postDelayed(applyTuning, 1500L)
            // The TV sometimes finishes loading a mode later and overwrites TV-wide values: re-check.
            pictureHandler.postDelayed(applyTuningLate, 4500L)
        }
    }
    private val nightCheck = object : Runnable {
        override fun run() {
            val night = PictureTuning.isNight()
            if (lastNight != night) {
                lastNight = night
                pictureHandler.removeCallbacks(applyTuning)
                pictureHandler.post(applyTuning)
            }
            pictureHandler.postDelayed(this, msUntilNextNightBoundary().coerceAtMost(10 * 60_000L))
        }
    }

    private fun msUntilNextNightBoundary(): Long {
        val now = java.util.Calendar.getInstance()
        val next = (now.clone() as java.util.Calendar).apply {
            set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 5); set(java.util.Calendar.MILLISECOND, 0)
            val h = now.get(java.util.Calendar.HOUR_OF_DAY)
            set(java.util.Calendar.HOUR_OF_DAY, if (h in 6..21) 22 else 6)
            if (!after(now)) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        return (next.timeInMillis - now.timeInMillis).coerceAtLeast(1_000L)
    }

    fun showPictureModeOverlay() {
        val p = pictureModePopup ?: PictureModePopup(this).also { pictureModePopup = it }
        p.show()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = WeakReference(this)
        com.liquidtv.launcher.data.BugHunter.installCrashRecorder(this)
        com.liquidtv.launcher.data.WifiAutoReconnectManager.start(this)
        com.liquidtv.launcher.data.TvGuardianAgent.registerPersistent(this)
        try {
            contentResolver.registerContentObserver(
                android.provider.Settings.Global.getUriFor("picture_mode"), false, pictureModeObserver
            )
        } catch (_: Exception) {
        }
        MediaWatchService.ensureEnabled(this)
        pictureHandler.removeCallbacks(nightCheck)
        pictureHandler.postDelayed(nightCheck, 5_000L)
        // Test hook: `adb shell am broadcast -a com.liquidtv.launcher.SHOW_PICTURE_MODE` (needs DUMP,
        // which only adb/system have) opens the popup, since adb key presses bypass this service.
        try {
            val filter = android.content.IntentFilter(ACTION_SHOW_PICTURE_MODE)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pictureTestReceiver, filter, android.Manifest.permission.DUMP, null, android.content.Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(pictureTestReceiver, filter, android.Manifest.permission.DUMP, null)
            }
        } catch (_: Exception) {
        }
    }

    private val pictureTestReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
            // Optional extra "key" (UP/DOWN/LEFT/RIGHT/OK/BACK/MENU): send it through the same path as a real
            // remote press (onKeyEvent), because adb key presses never reach this service.
            val key = when (i?.getStringExtra("key")) {
                "UP" -> KeyEvent.KEYCODE_DPAD_UP
                "DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
                "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
                "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "OK" -> KeyEvent.KEYCODE_DPAD_CENTER
                "BACK" -> KeyEvent.KEYCODE_BACK
                "MENU" -> KeyEvent.KEYCODE_MENU
                else -> null
            }
            when (i?.getStringExtra("night")) {
                "on" -> PictureTuning.forceNight = true
                "off" -> PictureTuning.forceNight = false
                "auto" -> PictureTuning.forceNight = null
            }
            i?.getStringExtra("forgetPick")?.let {
                AutoPictureMode.forgetPick(this@RemoteButtonService, it)
                return
            }
            if (i?.hasExtra("night") == true) {
                lastNight = null
                pictureHandler.removeCallbacks(nightCheck)
                pictureHandler.post(nightCheck)
                return
            }
            if (key == null) {
                showPictureModeOverlay()
            } else {
                onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        keyHandler.removeCallbacksAndMessages(null)
        pictureHandler.removeCallbacksAndMessages(null)
        try { contentResolver.unregisterContentObserver(pictureModeObserver) } catch (_: Exception) { }
        pictureModePopup?.hide()
        try { unregisterReceiver(pictureTestReceiver) } catch (_: Exception) { }
        if (activeInstance?.get() === this) activeInstance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val evt = event ?: return
        val pkg = evt.packageName?.toString()
        if (evt.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            AutoPictureMode.onForegroundApp(this, pkg, evt.className?.toString())
        }
        if (pendingPowerTarget != null && System.currentTimeMillis() < pendingPowerDeadline) {
            tryClickPendingPowerNode()
        }
        if (pkg == KATNISS_PKG && evt.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            openGeminiVoice()
            return
        }
        if (pkg == YOUTUBE_TV_PKG) {
            tryAutoSkipYouTubeAd()
        }
    }

    private fun tryAutoSkipYouTubeAd() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSkipScanAtMs < 300L || now - lastSkipClickAtMs < 1500L) return
        lastSkipScanAtMs = now
        if (AdBlockController.currentProfile(this) == AdBlockProfile.OFF) return

        val root = rootInActiveWindow ?: return
        val hasAdBadge = hasTextMatching(root, listOf("Sponsored", "Ad •", "Ad ·", "विज्ञापन"))
        val skipNode = findYouTubeSkipNode(root, hasAdBadge)
        if (hasAdBadge || skipNode != null) {
            lastAdSeenAtMs = SystemClock.elapsedRealtime()
        }
        if (skipNode == null) return
        var target: AccessibilityNodeInfo? = skipNode
        while (target != null && !target.isClickable) {
            target = target.parent
        }
        val clickTarget = target ?: skipNode
        clickTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            lastSkipClickAtMs = now
            youtubeAdsAutoSkipped++
            Log.i("LiquidTV_AdSkip", "Auto-skipped YouTube TV ad (total=$youtubeAdsAutoSkipped)")
        }
    }

    private fun findYouTubeSkipNode(node: AccessibilityNodeInfo?, hasAdBadge: Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        val resId = node.viewIdResourceName.orEmpty().lowercase()
        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val isSkipById = resId.contains("skip_ad")
        val isExplicitSkip = SKIP_AD_EXACT.any { txt.equals(it, ignoreCase = true) || desc.equals(it, ignoreCase = true) }
        val isContextualSkip = hasAdBadge && (txt.equals("Skip", ignoreCase = true) || desc.equals("Skip", ignoreCase = true))
        if (isSkipById || isExplicitSkip || isContextualSkip) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findYouTubeSkipNode(node.getChild(i), hasAdBadge)
            if (found != null) return found
        }
        return null
    }

    private fun hasTextMatching(node: AccessibilityNodeInfo?, needles: List<String>, depth: Int = 0): Boolean {
        if (node == null || depth > 8) return false
        val txt = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (needles.any { txt.contains(it, ignoreCase = true) || desc.contains(it, ignoreCase = true) }) {
            return true
        }
        for (i in 0 until node.childCount) {
            if (hasTextMatching(node.getChild(i), needles, depth + 1)) return true
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val code = event.keyCode
        // While the picture popup is open, the remote's D-pad / OK / Back drive it directly, so a
        // press can't be lost to the app behind it (e.g. when YouTube starts an ad and grabs focus).
        val openPopup = pictureModePopup
        if (openPopup != null && openPopup.isShowing &&
            code != KeyEvent.KEYCODE_MENU && code != KeyEvent.KEYCODE_SETTINGS &&
            openPopup.handleKey(event)
        ) return true
        // ☰ (menu) button on the remote: open / close the Picture Mode popup in any app.
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS) {
            if (event.action == KeyEvent.ACTION_UP && event.repeatCount == 0) {
                val popup = pictureModePopup
                if (popup != null && popup.isShowing) popup.hide() else showPictureModeOverlay()
            }
            return true
        }
        val isVoiceKey = code == KeyEvent.KEYCODE_ASSIST ||
            code == KeyEvent.KEYCODE_VOICE_ASSIST ||
            code == KeyEvent.KEYCODE_SEARCH ||
            code == MTK_GOOGLE_SEARCH_KEYCODE

        if (!isVoiceKey) return false

        // Short press = Gemini (as before). Hold ~0.6 s = Picture Mode popup over any app.
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                micLongPressFired = false
                keyHandler.removeCallbacks(micLongPress)
                keyHandler.postDelayed(micLongPress, MIC_LONG_PRESS_MS)
            }
            KeyEvent.ACTION_UP -> {
                keyHandler.removeCallbacks(micLongPress)
                if (!micLongPressFired) openGeminiVoice()
                micLongPressFired = false
            }
        }
        return true
    }

    private fun schedulePowerDialogClick(targetText: String) {
        mainHandler.removeCallbacksAndMessages(null)
        pendingPowerTarget = targetText
        pendingPowerDeadline = System.currentTimeMillis() + 5000L
        performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        listOf(420L, 850L, 1350L).forEach { delay ->
            mainHandler.postDelayed({ tryClickPendingPowerNode() }, delay)
        }
    }

    private fun tryClickPendingPowerNode() {
        val target = pendingPowerTarget ?: return
        if (System.currentTimeMillis() > pendingPowerDeadline) {
            pendingPowerTarget = null
            mainHandler.removeCallbacksAndMessages(null)
            return
        }
        val roots = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots.add(it) }
        try {
            windows?.forEach { w -> w.root?.let { roots.add(it) } }
        } catch (_: Exception) {
        }

        val isRestart = target.equals("Restart", ignoreCase = true)
        val targetLabels = if (isRestart) {
            listOf("Restart", "Reboot", "रीस्टार्ट", "रीबूट", "पुनः प्रारंभ")
        } else {
            listOf("Power off", "Shut down", "Shutdown", "पावर ऑफ", "बंद करें")
        }
        val opposingLabels = if (isRestart) {
            listOf("Power off", "Shut down", "Shutdown", "पावर ऑफ", "बंद करें")
        } else {
            listOf("Restart", "Reboot", "रीस्टार्ट", "रीबूट", "पुनः प्रारंभ")
        }

        val hit = roots.firstNotNullOfOrNull { findNodeByAnyLabel(it, targetLabels) } ?: return
        val hitBounds = Rect().also { hit.getBoundsInScreen(it) }
        val opposingHit = roots.firstNotNullOfOrNull { findNodeByAnyLabel(it, opposingLabels) }
        val opposingBounds = Rect().also { opposingHit?.getBoundsInScreen(it) }
        Log.i("LiquidTV_Power", "Matched '$target' bounds=$hitBounds opposingBounds=$opposingBounds clickable=${hit.isClickable}")

        // Never risk clicking if target and opposing overlap or sit in the same container
        if (!opposingBounds.isEmpty && Rect.intersects(hitBounds, opposingBounds)) {
            Log.w("LiquidTV_Power", "Aborting click: '$target' overlaps opposing power bounds")
            return
        }

        // Find a tightly-scoped clickable button node that strictly excludes the opposing power button
        var candidate: AccessibilityNodeInfo? = hit
        var validClickable: AccessibilityNodeInfo? = null
        while (candidate != null) {
            val cur = candidate
            val b = Rect().also { cur.getBoundsInScreen(it) }
            val containsOpposing = findNodeByAnyLabel(cur, opposingLabels) != null
            val overlapsOpposing = !opposingBounds.isEmpty && Rect.intersects(b, opposingBounds)
            if (containsOpposing || overlapsOpposing || b.width() > 360 || b.height() > 360) break
            if (cur.isClickable) {
                validClickable = cur
                break
            }
            candidate = cur.parent
        }

        pendingPowerTarget = null
        mainHandler.removeCallbacksAndMessages(null)
        if (validClickable != null) {
            val vb = Rect().also { validClickable.getBoundsInScreen(it) }
            Log.i("LiquidTV_Power", "Performing ACTION_CLICK on valid button '$target' bounds=$vb")
            validClickable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (validClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return
            }
        }

        // Safe coordinate fallback: only tap if strictly outside the opposing item's bounds
        if (!hitBounds.isEmpty) {
            // Tap the matched label itself. (Tapping 56px above it could land on the menu item
            // above — e.g. "Power off" sits right above "Restart" — and turn the TV off instead.)
            val tapX = hitBounds.centerX().toFloat()
            val tapY = hitBounds.centerY().toFloat()
            if (!opposingBounds.isEmpty && opposingBounds.contains(tapX.toInt(), tapY.toInt())) {
                Log.w("LiquidTV_Power", "Blocked unsafe fallback gesture inside opposing bounds ($tapX, $tapY)")
                return
            }
            Log.i("LiquidTV_Power", "Dispatching safe gesture tap for '$target' at ($tapX, $tapY)")
            val path = Path().apply { moveTo(tapX, tapY) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
                .build()
            dispatchGesture(gesture, null, null)
        }
    }

    private fun findNodeByAnyLabel(node: AccessibilityNodeInfo?, labels: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (labels.any { txt.equals(it, ignoreCase = true) || desc.equals(it, ignoreCase = true) }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByAnyLabel(node.getChild(i), labels)
            if (found != null) return found
        }
        return null
    }

    private fun openGeminiVoice() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastGeminiLaunchAtMs < 400L) return
        lastGeminiLaunchAtMs = now
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                action = ACTION_OPEN_GEMINI
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val ACTION_OPEN_GEMINI = "com.liquidtv.launcher.ACTION_OPEN_GEMINI"
        private const val KATNISS_PKG = "com.google.android.katniss"
        private const val YOUTUBE_TV_PKG = "com.google.android.youtube.tv"
        private const val MTK_GOOGLE_SEARCH_KEYCODE = 261
        private const val MIC_LONG_PRESS_MS = 600L
        const val ACTION_SHOW_PICTURE_MODE = "com.liquidtv.launcher.SHOW_PICTURE_MODE"

        /** Opens the picture-mode popup over whatever is on screen. False if the service is off. */
        fun showPictureModePopup(): Boolean {
            val svc = activeInstance?.get() ?: return false
            svc.showPictureModeOverlay()
            return true
        }
        private val SKIP_AD_EXACT = listOf("Skip ad", "Skip ads", "विज्ञापन छोड़ें", "स्किप करें")

        @Volatile
        var youtubeAdsAutoSkipped: Int = 0
            private set

        @Volatile
        private var lastAdSeenAtMs: Long = 0L

        fun isYouTubeAdActiveRecently(windowMs: Long = 15_000L): Boolean {
            val seen = lastAdSeenAtMs
            return seen > 0L && (SystemClock.elapsedRealtime() - seen) <= windowMs
        }

        @Volatile
        private var lastSkipScanAtMs: Long = 0L

        @Volatile
        private var lastSkipClickAtMs: Long = 0L

        @Volatile
        private var lastGeminiLaunchAtMs: Long = 0L

        @Volatile
        private var activeInstance: WeakReference<RemoteButtonService>? = null

        @Volatile
        private var pendingPowerTarget: String? = null

        @Volatile
        private var pendingPowerDeadline: Long = 0L

        fun isBound(): Boolean = activeInstance?.get() != null

        fun powerOffTv(): Boolean {
            val svc = activeInstance?.get() ?: return false
            svc.schedulePowerDialogClick("Power off")
            return true
        }

        fun restartTv(): Boolean {
            val svc = activeInstance?.get() ?: return false
            svc.schedulePowerDialogClick("Restart")
            return true
        }
    }
}
