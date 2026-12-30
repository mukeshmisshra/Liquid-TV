package com.liquidtv.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import com.liquidtv.launcher.data.PrefsManager
import com.liquidtv.launcher.ui.ThemePreset

/**
 * Tells other apps on the TV whether this launcher looks dark, so that they can match it (the Live TV app does).
 * Any app may ask; nothing else is shared and nothing can be changed.
 */
class ThemeProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "dark") return null
        val dark = PrefsManager(context ?: return null).getThemePreset() != ThemePreset.LIGHT
        return Bundle().apply { putBoolean("dark", dark) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
