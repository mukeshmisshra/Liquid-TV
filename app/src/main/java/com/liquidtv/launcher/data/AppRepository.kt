package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.StatFs
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AppRepository(
    private val context: Context,
    private val prefs: PrefsManager
) {
    private val pm: PackageManager = context.packageManager

    private val excludedPackages = setOf(
        "com.cltv.fast" // Disabled on MTK board; Live TVˣ aborts with Non-MTK platform
    )

    private val streamingPackages = setOf(
        "com.netflix.ninja",
        "in.startv.hotstar",
        "com.amazon.amazonvideo.livingroom",
        "org.smarttube.beta",
        "com.google.android.youtube.tv",
        "com.google.android.youtube.tvmusic",
        "com.sonyliv",
        "app.netmirror.newtv",
        "com.mediatek.wwtv.tvcenter",
        "com.jio.media.stb.ondemand",
        "com.graymatrix.did",
        "com.apple.atve.androidtv.appletv",
        "com.disney.disneyplus",
        "com.cltv.fast"
    )

    suspend fun loadApps(includeDrawables: Boolean = true): List<AppEntry> = withContext(Dispatchers.IO) {
        val seen = HashSet<String>()
        val entries = ArrayList<AppEntry>()
        val pinned = prefs.getPinnedPackages()

        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        val resolved = ArrayList<ResolveInfo>()
        resolved.addAll(pm.queryIntentActivities(leanbackIntent, 0))
        resolved.addAll(pm.queryIntentActivities(launcherIntent, 0))

        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || excludedPackages.contains(pkg) || !seen.add(pkg)) continue
            val label = try {
                shownName(pkg, ri.loadLabel(pm).toString())
            } catch (_: Exception) {
                pkg
            }
            val banner = if (includeDrawables) {
                try {
                    ri.activityInfo.loadBanner(pm) ?: pm.getApplicationBanner(pkg)
                } catch (_: Exception) {
                    null
                }
            } else null
            // Only shown when there is no banner; loaded for every app, most were never drawn.
            val icon = if (includeDrawables && banner == null) {
                try {
                    ri.loadIcon(pm)
                } catch (_: Exception) {
                    null
                }
            } else null
            val appFlags = ri.activityInfo?.applicationInfo?.flags ?: 0
            val uninstallable = (appFlags and ApplicationInfo.FLAG_SYSTEM) == 0
            val cat = if (streamingPackages.contains(pkg)) AppCategory.STREAMING else AppCategory.TOOLS
            entries.add(
                AppEntry(
                    packageName = pkg,
                    label = label,
                    banner = banner,
                    icon = icon,
                    isFavorite = pinned.contains(pkg),
                    category = cat,
                    isUninstallable = uninstallable
                )
            )
        }

        val pinOrder = pinned.withIndex().associate { it.value to it.index }
        entries.sortWith(
            compareBy<AppEntry>(
                { !(it.isFavorite) },
                { pinOrder[it.packageName] ?: Int.MAX_VALUE },
                { it.label.lowercase() }
            )
        )
        entries
    }

    fun launchApp(packageName: String) {
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: if (packageName == LIVE_TV_PKG) {
                Intent(Intent.ACTION_MAIN).setComponent(
                    ComponentName(LIVE_TV_PKG, LIVE_TV_ACTIVITY)
                )
            } else {
                null
            }
            ?: return
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            context.startActivity(intent)
        } catch (_: Exception) {
            if (packageName == LIVE_TV_PKG) {
                try {
                    val fallback = Intent(Intent.ACTION_MAIN).apply {
                        setComponent(ComponentName(LIVE_TV_PKG, LIVE_TV_ACTIVITY))
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                    }
                    context.startActivity(fallback)
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        /** The TV's own tuner app calls itself "Live TV", like this launcher's tab with the internet channels. The owner's Live TV app keeps its name. */
        internal fun shownName(packageName: String, label: String): String =
            if (packageName != "app.livetv.home" && label.trim().equals("Live TV", ignoreCase = true)) "TV Tuner" else label

        private const val LIVE_TV_PKG = "com.mediatek.wwtv.tvcenter"
        private const val LIVE_TV_ACTIVITY = "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity"
    }

    fun openAppInfo(packageName: String) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun uninstallApp(packageName: String) {
        try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppInfo(packageName)
        }
    }

    fun openInputs() {
        val intents = listOf(
            Intent("com.android.tv.action.VIEW_INPUTS"),
            Intent(Intent.ACTION_MAIN).setComponent(
                ComponentName("com.mediatek.wwtv.tvcenter", "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity")
            )
        )
        tryIntents(intents)
    }

    fun openWifi() {
        tryIntents(
            listOf(
                Intent(Settings.ACTION_WIFI_SETTINGS),
                Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.connectivity.NetworkActivity")),
                Intent(Settings.ACTION_SETTINGS)
            )
        )
    }

    fun openSystemSettings() {
        tryIntents(
            listOf(
                Intent(Settings.ACTION_SETTINGS),
                Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings"))
            )
        )
    }

    fun openSettingsSection(section: String): String {
        when (section) {
            "SETTINGS_DISPLAY", "SETTINGS_SOUND" -> {
                tryIntents(
                    listOf(
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.device.displaysound.DisplaySoundActivity")),
                        Intent(Settings.ACTION_SOUND_SETTINGS),
                        Intent(Settings.ACTION_DISPLAY_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Display and Sound settings"
            }
            "SETTINGS_WIFI" -> {
                openWifi()
                return "Network and Wi-Fi settings"
            }
            "SETTINGS_BLUETOOTH" -> {
                tryIntents(
                    listOf(
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.accessories.BluetoothDevicePickerActivity")),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.accessories.AddAccessoryActivity")),
                        Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Bluetooth and Accessories settings"
            }
            "SETTINGS_STORAGE" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.device.StorageResetActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Storage settings"
            }
            "SETTINGS_APPS" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_APPLICATION_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.device.apps.AppsActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "App settings"
            }
            "SETTINGS_DATE_TIME" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_DATE_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.system.DateTimeActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Date and Time settings"
            }
            "SETTINGS_LANGUAGE" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_LOCALE_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.system.LanguageActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Language settings"
            }
            "SETTINGS_KEYBOARD" -> {
                tryIntents(
                    listOf(
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.inputmethod.KeyboardActivity")),
                        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Keyboard settings"
            }
            "SETTINGS_ACCESSIBILITY" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.oemlink.AccessibilitySettingsActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Accessibility settings"
            }
            "SETTINGS_SECURITY" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_SECURITY_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.system.SecurityActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Security and Privacy settings"
            }
            "SETTINGS_DEVELOPER" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.system.development.DevelopmentActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Developer options"
            }
            "SETTINGS_ABOUT" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.about.AboutActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "About TV settings"
            }
            "SETTINGS_DEFAULT_HOME" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_HOME_SETTINGS),
                        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Default Home Launcher settings"
            }
            "SETTINGS_DEFAULT_APPS" -> {
                tryIntents(
                    listOf(
                        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                        Intent(Settings.ACTION_APPLICATION_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "System Default Apps settings"
            }
            "SETTINGS_ACCOUNT" -> {
                tryIntents(
                    listOf(
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.google.android.tv.settings.AccountActivity")),
                        Intent(Settings.ACTION_SYNC_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Account settings"
            }
            "SETTINGS_AMBIENT" -> {
                tryIntents(
                    listOf(
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.google.android.tv.settings.AmbientActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Ambient Screen Saver settings"
            }
            "SETTINGS_ENERGY" -> {
                tryIntents(
                    listOf(
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.device.eco.EnergyModesActivity")),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                )
                return "Power and Energy settings"
            }
            else -> {
                openSystemSettings()
                return "TV settings"
            }
        }
    }

    fun storageSummary(): String {
        return try {
            val stat = StatFs(context.filesDir.absolutePath)
            val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(java.util.Locale.US, "%.1f GB free out of %.1f GB", freeGb, totalGb)
        } catch (_: Exception) {
            "Storage info unavailable"
        }
    }

    fun freeMemorySummary(): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val availMb = mi.availMem / (1024 * 1024)
        val totalMb = mi.totalMem / (1024 * 1024)
        return "${availMb}MB free / ${totalMb}MB"
    }

    /** Free memory in MB right now. */
    fun availMemMb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.availMem / (1024 * 1024)
    }

    /** True when Android reports low memory or less than a fifth of RAM is free. */
    fun isMemoryLow(): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.lowMemory || (mi.totalMem > 0 && mi.availMem * 5 < mi.totalMem)
    }

    /**
     * Closes background apps. Never the ones the owner said to keep. [gentle] (the agents, on their
     * own): not the app used last or ones that were opened again right after being closed either.
     */
    fun killBackgroundProcesses(apps: List<AppEntry>, gentle: Boolean = false): String {
        if (!TvSenses.canCloseApps) return freeMemorySummary()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val keep = OwnerRules.keptApps(context) + if (gentle) SelfRegret.leaveAlone(context) + setOfNotNull(AppWatch.lastUsedPkg) else emptySet()
        if (gentle) SelfRegret.onClosed(apps.map { it.packageName }.toSet() - keep)
        for (app in apps) {
            if (app.packageName != context.packageName && app.packageName !in keep) {
                try {
                    am.killBackgroundProcesses(app.packageName)
                } catch (_: Exception) {
                }
            }
        }
        return freeMemorySummary()
    }

    private fun tryIntents(intents: List<Intent>) {
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }
}
