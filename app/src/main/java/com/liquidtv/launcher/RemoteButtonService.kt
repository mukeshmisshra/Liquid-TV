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
    private var noticePopup: NoticePopup? = null
    private var micLongPressFired = false
    private val micLongPress = Runnable {
        micLongPressFired = true
        showPictureModeOverlay()
    }

    // Picture tuning guard: re-applies the expert values (and TV-wide AI sharpness / night values)
    // whenever picture_mode changes from anywhere, and as day turns to evening, night and back.
    private val pictureHandler = Handler(Looper.getMainLooper())
    private var lastPhase: Int? = null
    private val applyTuning = Runnable {
        val mode = PictureTuning.currentMode(this)
        if (mode >= 0) PictureTuning.applyFor(this, mode)
    }
    private val applyTuningLate = Runnable { applyTuning.run() }
    private val pictureModeObserver = object : android.database.ContentObserver(pictureHandler) {
        override fun onChange(selfChange: Boolean) {
            PictureTuning.lastModeChangeMs = System.currentTimeMillis()
            AutoPictureMode.onPictureMode(this@RemoteButtonService, PictureTuning.currentMode(this@RemoteButtonService))
            pictureHandler.removeCallbacks(applyTuning)
            pictureHandler.removeCallbacks(applyTuningLate)
            pictureHandler.postDelayed(applyTuning, 1500L)
            // The TV sometimes finishes loading a mode later and overwrites TV-wide values: re-check.
            pictureHandler.postDelayed(applyTuningLate, 4500L)
        }
    }
    private val nightCheck = object : Runnable {
        override fun run() {
            val phase = PictureTuning.timePhase()
            if (lastPhase != phase) {
                lastPhase = phase
                keepOwnerPicture()
                pictureHandler.removeCallbacks(applyTuning)
                pictureHandler.post(applyTuning)
            }
            pictureHandler.postDelayed(this, msUntilNextQuarter().coerceAtMost(10 * 60_000L))
        }
    }

    /** What the owner has just changed in the TV's own picture and sound settings stays theirs. */
    private fun keepOwnerPicture() {
        val kept = try {
            PictureTuning.keepOwnerChanges(this, PictureTuning.currentMode(this))
        } catch (_: Exception) {
            emptyList()
        }
        if (kept.isEmpty()) return
        val app = applicationContext
        kotlin.concurrent.thread {
            kept.forEach { com.liquidtv.launcher.data.AgentNotebook.recordDone(app, "Kept owner's picture choice: $it", author = "Friday") }
        }
    }

    /** The screen came on: the handler's clock stands still while the TV sleeps, so look at the time now. */
    fun checkTimeOfDay() {
        pictureHandler.removeCallbacks(nightCheck)
        pictureHandler.postDelayed(nightCheck, 3_000L)
    }

    /** Every change (evening steps, night, morning) falls on a quarter of an hour; five seconds after it. */
    private fun msUntilNextQuarter(): Long {
        val now = java.util.Calendar.getInstance()
        val intoQuarter = (now.get(java.util.Calendar.MINUTE) % 15) * 60_000L +
            now.get(java.util.Calendar.SECOND) * 1000L + now.get(java.util.Calendar.MILLISECOND)
        return 15 * 60_000L - intoQuarter + 5_000L
    }

    fun showPictureModeOverlay(onBack: (() -> Unit)? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { showPictureModeOverlay(onBack) }
            return
        }
        val p = pictureModePopup ?: PictureModePopup(this).also { pictureModePopup = it }
        p.show(onBack)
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
        AutoPictureMode.onPictureMode(this, PictureTuning.currentMode(this))
        MediaWatchService.ensureEnabled(this)
        RuleKeeper.start(this)
        rootInActiveWindow?.packageName?.toString()?.let { activePkg ->
            AutoPictureMode.onForegroundApp(this, activePkg, null)
            com.liquidtv.launcher.data.YouTubeAdSkip.onApp(this, AutoPictureMode.screenApp)
        }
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
                "HOME" -> KeyEvent.KEYCODE_HOME
                else -> null
            }
            when (i?.getStringExtra("night")) {
                "on" -> PictureTuning.forceNight = true
                "off" -> PictureTuning.forceNight = false
                "auto" -> PictureTuning.forceNight = null
            }
            // Shows a card as the agents would: "notice" is its text, "ask" makes it a question.
            i?.getStringExtra("notice")?.let { text ->
                if (i.hasExtra("ask")) Notices.ask(this@RemoteButtonService, com.liquidtv.launcher.data.Consent.Topic.RESTART_APP, text, overShow = true) { Log.i("LiquidTV_Notices", "answered yes") }
                else Notices.tell(this@RemoteButtonService, "test:$text", text, Notices.Level.NOW)
                return
            }
            i?.getStringExtra("restart")?.let { com.liquidtv.launcher.data.AppDoctor.restart(this@RemoteButtonService, it); return }
            i?.getStringExtra("forgetPick")?.let {
                AutoPictureMode.forgetPick(this@RemoteButtonService, it)
                return
            }
            // tools/tvpicture writes its recipes into the User slot (= Music): "original" stops the Music
            // tuning from overwriting them seconds later; "expert" turns the tuning back on.
            i?.getStringExtra("musicTuning")?.let { v ->
                val original = v == "original"
                PictureTuning.setUsesOriginal(this@RemoteButtonService, PictureTuning.MUSIC, original, restoreUserValues = false)
                if (!original) PictureTuning.applyFor(this@RemoteButtonService, PictureTuning.MUSIC)
                return
            }
            if (i?.hasExtra("night") == true) {
                lastPhase = null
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
        noticePopup?.close()
        RuleKeeper.stop(this)
        com.liquidtv.launcher.data.YouTubeAdSkip.onApp(this, null)
        try { unregisterReceiver(pictureTestReceiver) } catch (_: Exception) { }
        if (activeInstance?.get() === this) activeInstance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val evt = event ?: return
        val pkg = evt.packageName?.toString()
        if (evt.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // Leaving the TV's settings: keep the owner's changes before the next app brings its own picture mode.
            if (pkg != null && pkg !in SETTINGS_UI_PACKAGES && foregroundPkg in SETTINGS_UI_PACKAGES) {
                com.liquidtv.launcher.data.SelfCheck.noteSettingsVisit(this, lastSettingsKeyMs)
                keepOwnerPicture()
            }
            AutoPictureMode.onForegroundApp(this, pkg, evt.className?.toString())
            com.liquidtv.launcher.data.YouTubeAdSkip.onApp(this, AutoPictureMode.screenApp)
            com.liquidtv.launcher.data.AppWatch.onWindow(this, pkg, evt.className?.toString(), evt.text)
            if (pkg != null) foregroundPkg = pkg
        }
        if (pendingPowerTarget != null && System.currentTimeMillis() < pendingPowerDeadline) {
            tryClickPendingPowerNode()
        }
        // Own-TV setup the owner started: read the Wireless debugging pairing code off the Settings screen.
        if (pkg != null && pkg.contains("settings") && com.liquidtv.launcher.data.SelfSetup.isWaiting()) {
            readSetupScreen()
        }
        if (pkg == KATNISS_PKG && evt.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            openGeminiVoice()
            return
        }
    }

    /** All text on screen (every window: the pairing dialog can sit above Settings). */
    private fun readSetupScreen() {
        val texts = ArrayList<String>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || texts.size > 400) return
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        try {
            val wins = windows
            if (wins.isNullOrEmpty()) walk(rootInActiveWindow, 0) else wins.forEach { walk(it.root, 0) }
        } catch (_: Exception) {
            return
        }
        com.liquidtv.launcher.data.SelfSetup.onScreenText(this, texts)
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        // Keys pressed in the TV's own settings screens: Friday treats picture changes after them as the owner's.
        if (foregroundPkg in SETTINGS_UI_PACKAGES) lastSettingsKeyMs = System.currentTimeMillis()
        val code = event.keyCode
        lastKeyMs = System.currentTimeMillis()
        if (code == KeyEvent.KEYCODE_HOME) com.liquidtv.launcher.data.AppWatch.onHomeKey(this)
        // A question from Jarvis and Friday: left, right, OK and Back answer it, the rest goes on.
        if (noticePopup?.handleKey(event) == true) return true
        // While the picture popup is open, the remote's D-pad / OK / Back drive it directly, so a
        // press can't be lost to the app behind it (e.g. when YouTube starts an ad and grabs focus).
        val openPopup = pictureModePopup
        if (openPopup != null && openPopup.isShowing &&
            code != KeyEvent.KEYCODE_MENU && code != KeyEvent.KEYCODE_SETTINGS &&
            openPopup.handleKey(event)
        ) return true
        // ☰ (menu / quick-settings / options) button on the remote: open / close the Picture Mode popup in any app.
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS ||
            code == KeyEvent.KEYCODE_TV_CONTENTS_MENU || code == KeyEvent.KEYCODE_TV_MEDIA_CONTEXT_MENU ||
            code == KeyEvent.KEYCODE_MEDIA_TOP_MENU
        ) {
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

    /** Everything on screen that belongs to the app [pkg]. */
    fun nodesOf(pkg: String): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || out.size > 500) return
            out.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        try {
            val roots = windows?.mapNotNull { it.root }.orEmpty().ifEmpty { listOfNotNull(rootInActiveWindow) }
            roots.filter { it.packageName?.toString() == pkg }.forEach { walk(it, 0) }
        } catch (_: Exception) {
        }
        return out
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
        /** The TV's settings app, where picture and sound values are changed by hand. */
        val SETTINGS_UI_PACKAGES = setOf("com.android.tv.settings")
        @Volatile var lastSettingsKeyMs = 0L
        /** The last press of any button on the remote. */
        @Volatile var lastKeyMs = 0L
        @Volatile var foregroundPkg: String = ""
        const val ACTION_OPEN_GEMINI = "com.liquidtv.launcher.ACTION_OPEN_GEMINI"
        private const val KATNISS_PKG = "com.google.android.katniss"
        private const val MTK_GOOGLE_SEARCH_KEYCODE = 261
        private const val MIC_LONG_PRESS_MS = 600L
        const val ACTION_SHOW_PICTURE_MODE = "com.liquidtv.launcher.SHOW_PICTURE_MODE"

        /**
         * Opens the picture-mode popup over whatever is on screen. False if the service is off.
         * [onBack] runs when the user leaves it with BACK (not after picking a mode, or on its own).
         */
        fun showPictureModePopup(onBack: (() -> Unit)? = null): Boolean {
            val svc = activeInstance?.get() ?: return false
            svc.showPictureModeOverlay(onBack)
            return true
        }
        @Volatile
        private var lastGeminiLaunchAtMs: Long = 0L

        @Volatile
        private var activeInstance: WeakReference<RemoteButtonService>? = null

        @Volatile
        private var pendingPowerTarget: String? = null

        @Volatile
        private var pendingPowerDeadline: Long = 0L

        fun isBound(): Boolean = activeInstance?.get() != null

        /** The running service, for work that has to go over other apps; null when it is off. */
        fun context(): android.content.Context? = activeInstance?.get()

        fun service(): RemoteButtonService? = activeInstance?.get()

        fun goHome(): Boolean = try {
            activeInstance?.get()?.performGlobalAction(GLOBAL_ACTION_HOME) == true
        } catch (_: Exception) {
            false
        }

        /** Shows one card over whatever is on screen (main thread). False when the service is off or a popup is open. */
        fun showNotice(text: String, buttons: List<String>, showMs: Long, closed: (Int) -> Unit): Boolean {
            val svc = activeInstance?.get() ?: return false
            if (svc.pictureModePopup?.isShowing == true) return false
            val p = svc.noticePopup ?: NoticePopup(svc).also { svc.noticePopup = it }
            return p.show(text, buttons, showMs, closed)
        }

        fun closeNotice() { activeInstance?.get()?.noticePopup?.close() }

        /** Re-enables the accessibility service when Android TV clears it after an update/reboot (uses WRITE_SECURE_SETTINGS). */
        fun ensureEnabled(context: android.content.Context): Boolean {
            if (isBound()) return true
            return try {
                val cr = context.contentResolver
                val key = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                val me = android.content.ComponentName(context, RemoteButtonService::class.java).flattenToString()
                val cur = android.provider.Settings.Secure.getString(cr, key).orEmpty()
                val parts = cur.split(':').filter { it.isNotBlank() }
                if (!parts.contains(me) && !parts.contains("${context.packageName}/.RemoteButtonService")) {
                    val next = (parts + me).distinct().joinToString(":")
                    android.provider.Settings.Secure.putString(cr, key, next)
                }
                android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                true
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Puts the TV to sleep (standby, like the remote's power key), not a full shutdown. False when
         * the service isn't running or Android refused.
         */
        fun sleepTv(): Boolean {
            val svc = activeInstance?.get() ?: return false
            if (android.os.Build.VERSION.SDK_INT < 28) return false
            return try {
                svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            } catch (_: Exception) {
                false
            }
        }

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
