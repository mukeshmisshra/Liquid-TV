package com.liquidtv.launcher.data

import android.content.Context
import android.net.ConnectivityManager

/**
 * Data-saver policy for background network work. When the TV is on a metered connection
 * (e.g. a phone hotspot) the agents and wallpaper rotation run far less often.
 */
object DataSaver {

    /** Background agent cycle spacing on a metered connection. */
    const val METERED_AGENT_INTERVAL_MS = 2 * 60 * 60_000L

    /** Wallpaper rotation spacing on a metered connection (unmetered keeps the 3 min rotation). */
    const val METERED_WALLPAPER_ROTATE_MS = 30 * 60_000L

    fun isMetered(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return try {
            cm.isActiveNetworkMetered
        } catch (_: Exception) {
            false
        }
    }
}
