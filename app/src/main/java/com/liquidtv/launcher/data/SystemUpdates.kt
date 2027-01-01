package com.liquidtv.launcher.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * LiquidTV leaves the TV's own system updates alone. Up to 1.7.8 it switched "Automatic system updates" off without
 * saying so, which kept security fixes away: on a TV that had such a version it is switched on again, once.
 */
object SystemUpdates {
    private const val SWITCHED_OFF = "ota_disable_automatic_update"

    /** [olderHadControl]: a version that could have switched them off ran here. Otherwise that was the owner's own doing. */
    fun shouldGiveBack(done: Boolean, olderHadControl: Boolean, switchedOff: Boolean): Boolean = !done && olderHadControl && switchedOff

    fun giveBackOnce(context: Context) {
        val kept = context.getSharedPreferences("system_updates", Context.MODE_PRIVATE)
        val done = kept.getBoolean("given_back", false)
        if (done) return
        try {
            val me = context.packageManager.getPackageInfo(context.packageName, 0)
            val control = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            val off = Settings.Global.getInt(context.contentResolver, SWITCHED_OFF, 0) == 1
            if (shouldGiveBack(done, me.lastUpdateTime > me.firstInstallTime && control, off)) Settings.Global.putInt(context.contentResolver, SWITCHED_OFF, 0)
            kept.edit().putBoolean("given_back", true).apply()
        } catch (_: Exception) {
            // Tried again the next time the home screen opens.
        }
    }
}
