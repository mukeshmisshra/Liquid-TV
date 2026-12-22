package com.liquidtv.launcher

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.liquidtv.launcher.data.AdBlockController
import com.liquidtv.launcher.data.AdBlockProfile
import com.liquidtv.launcher.data.PrefsManager
import com.liquidtv.launcher.data.SelfSetup
import com.liquidtv.launcher.ui.LiquidTheme

/**
 * "Set up this TV": one checklist that gives a new TV everything the developer's TV has, without a
 * computer. Each row shows ✓ when done; OK on a row does the next thing for it.
 */
class SetupActivity : Activity() {

    private lateinit var prefs: PrefsManager
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val rows = ArrayList<Row>()
    private val onSetupChange: () -> Unit = { runOnUiThread { refresh() } }

    private class Row(val view: LinearLayout, val mark: TextView, val title: TextView, val sub: TextView, val check: () -> Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        LiquidTheme.preset = prefs.getThemePreset()
        prefs.setSetupSeen()

        val root = FrameLayout(this).apply { setBackgroundColor(if (LiquidTheme.isJetBlack) 0xFF05070B.toInt() else 0xFFF2F5FA.toInt()) }
        val scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(96f)
            setPadding(padH, dp(44f), padH, dp(40f))
        }
        col.addView(text("Set up this TV", 30f, LiquidTheme.TEXT_PRIMARY, bold = true).apply { typeface = LiquidTheme.fontSemibold(this@SetupActivity) })
        col.addView(text("Do these once, top to bottom. Press OK on a row. LiquidTV then works like it does on the developer's TV.", 16f, LiquidTheme.TEXT_SECONDARY).apply {
            setPadding(0, dp(6f), 0, dp(18f))
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        status = text("", 16f, LiquidTheme.ACCENT_GOLD).apply { setPadding(dp(4f), dp(14f), 0, dp(10f)); visibility = View.GONE }
        col.addView(status)
        val done = button("Done") { finishSetup() }
        col.addView(done, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
        scroll.addView(col)
        root.addView(scroll)
        setContentView(root)

        addRow("Home app", "Press HOME and pick LiquidTV, then Always", ::isHomeApp) { openHomeChooser() }
        addRow("Weather, voice and alerts", "Allow location, microphone and notifications", ::hasRuntimePermissions) { askRuntimePermissions() }
        addRow("Remote helper", "Settings → Accessibility → LiquidTV → On (for the ☰ picture button and the next step)", ::hasRemoteHelper) { openAccessibility() }
        addRow("Full control", fullControlHint(), { SelfSetup.hasFullControl(this) }) { startFullControl() }
        addRow("Ad blocking", "Blocks ads in every app (HaGeZi Pro++). Needs Full control", { AdBlockController.currentProfile(this) != AdBlockProfile.OFF }) { turnOnAdBlock() }
        addRow("Gemini assistant (optional)", "Open Gemini on the top bar → 🔑 Key and add your own free key", { prefs.getGeminiApiKey().isNotBlank() }) {
            showStatus("Gemini: open Gemini on LiquidTV's top bar and press 🔑 Key. Free keys: aistudio.google.com/apikey")
        }
        refresh()
        rows.firstOrNull { !it.check() }?.view?.requestFocus() ?: done.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        SelfSetup.addListener(onSetupChange)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        SelfSetup.removeListener(onSetupChange)
    }

    // ---- checks ----

    private fun isHomeApp(): Boolean {
        val r = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        return r?.activityInfo?.packageName == packageName
    }

    private val runtimePerms: Array<String>
        get() = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

    private fun hasRuntimePermissions() = runtimePerms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun hasRemoteHelper(): Boolean {
        if (RemoteButtonService.isBound()) return true
        val me = ComponentName(this, RemoteButtonService::class.java).flattenToString()
        val on = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return on.split(':').any { it == me || it == "$packageName/.RemoteButtonService" }
    }

    private fun fullControlHint(): String = if (SelfSetup.canSelfSetup())
        "Lets LiquidTV block ads and fix things by itself, using the TV's Wireless debugging (no computer)"
    else
        "This TV is older than Android 11: needs a computer once (see the LiquidTV README on GitHub)"

    // ---- actions ----

    private fun openHomeChooser() {
        val ok = tryStart(Intent(Settings.ACTION_HOME_SETTINGS))
        if (!ok) showStatus("Press HOME on the remote, choose LiquidTV and then Always.")
    }

    private fun askRuntimePermissions() {
        val missing = runtimePerms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return refresh()
        requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun openAccessibility() {
        showStatus("Turn on LiquidTV in the list, then press BACK to come here.")
        tryStart(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun startFullControl() {
        if (SelfSetup.hasFullControl(this)) return refresh()
        if (!SelfSetup.canSelfSetup()) {
            return showStatus("This TV needs a computer once. On GitHub: mukeshmisshra/Liquid-TV → README → Full setup.")
        }
        if (!hasRemoteHelper()) {
            return showStatus("First turn on the Remote helper (the row above). LiquidTV uses it to read the pairing code.")
        }
        SelfSetup.start(this)
        val devOn = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        if (devOn) {
            showStatus("In Developer options: Wireless debugging → On → Pair device with pairing code. LiquidTV reads the code and comes back by itself.")
            if (!tryStart(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) tryStart(Intent(Settings.ACTION_SETTINGS))
        } else {
            showStatus("Turn on Developer options first: in About, press OK on Build 7 times. Then press OK on Full control again.")
            if (!tryStart(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) tryStart(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun turnOnAdBlock() {
        if (!SelfSetup.hasFullControl(this)) return showStatus("Ad blocking needs Full control first (the row above).")
        val ok = AdBlockController.applyProfile(this, prefs, AdBlockProfile.HAGEZI_PRO_PLUS)
        showStatus(if (ok) "Ad blocking is on (HaGeZi Pro++). Change it any time in Status → Ad blocking." else "Android refused the change. Try again.")
        refresh()
    }

    private fun finishSetup() {
        SelfSetup.cancel()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }

    // ---- view helpers ----

    private fun refresh() {
        for (r in rows) {
            val done = try { r.check() } catch (_: Exception) { false }
            r.mark.text = if (done) "✓" else "•"
            r.mark.setTextColor(if (done) LiquidTheme.ACCENT_GREEN else LiquidTheme.TEXT_MUTED)
            r.title.alpha = if (done) 0.75f else 1f
        }
        when (SelfSetup.step) {
            SelfSetup.Step.IDLE -> Unit
            SelfSetup.Step.DONE -> showStatus(SelfSetup.message, LiquidTheme.ACCENT_GREEN)
            SelfSetup.Step.FAILED -> showStatus(SelfSetup.message, LiquidTheme.ACCENT_ROSE)
            else -> showStatus(SelfSetup.message)
        }
    }

    private fun showStatus(msg: String, color: Int = LiquidTheme.ACCENT_GOLD) {
        if (msg.isBlank()) return
        status.text = msg
        status.setTextColor(color)
        status.visibility = View.VISIBLE
    }

    private fun addRow(title: String, sub: String, check: () -> Boolean, action: () -> Unit) {
        val mark = text("•", 24f, LiquidTheme.TEXT_MUTED, bold = true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(40f)
        }
        val t = text(title, 20f, LiquidTheme.TEXT_PRIMARY, bold = true)
        val s = text(sub, 14.5f, LiquidTheme.TEXT_SECONDARY).apply { setPadding(0, dp(2f), 0, 0) }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isDuplicateParentStateEnabled = true
            addView(t)
            addView(s)
        }
        // Black on the row's white focus pill, like every other button.
        mark.isDuplicateParentStateEnabled = true
        t.isDuplicateParentStateEnabled = true
        s.isDuplicateParentStateEnabled = true
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(dp(16f), dp(12f), dp(20f), dp(12f))
            background = LiquidTheme.focusStateBackground(
                LiquidTheme.glassDrawable(this@SetupActivity, 18f, focused = false),
                LiquidTheme.buttonFocusPill(this@SetupActivity, 18f)
            )
            addView(mark)
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener { action(); refresh() }
            setOnFocusChangeListener { v, f -> LiquidTheme.applyFocusSpring(v, f, targetScale = 1.02f, liftDp = 1f) }
        }
        list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })
        rows.add(Row(row, mark, t, s, check))
    }

    private fun button(label: String, onClick: () -> Unit) = text(label, 18f, LiquidTheme.TEXT_PRIMARY, bold = true).apply {
        isFocusable = true
        isClickable = true
        gravity = Gravity.CENTER
        setPadding(dp(34f), dp(12f), dp(34f), dp(12f))
        background = LiquidTheme.focusStateBackground(
            LiquidTheme.glassDrawable(this@SetupActivity, 24f, focused = false),
            LiquidTheme.buttonFocusPill(this@SetupActivity, 24f)
        )
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, f -> LiquidTheme.applyFocusSpring(v, f, targetScale = 1.05f) }
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = com.liquidtv.launcher.ui.InkTextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = LiquidTheme.labelFont(bold)
        includeFontPadding = false
        setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
    }

    private fun tryStart(i: Intent): Boolean = try {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }

    private fun dp(v: Float) = LiquidTheme.dp(this, v)

    companion object {
        private const val REQ_PERMS = 41
    }
}
