package com.liquidtv.launcher.data

import org.json.JSONObject

/**
 * Where the owner was in the launcher. On a 1 GB TV Android often closes the launcher while a film
 * plays; coming back then started from the top of For You again.
 */
data class UiState(
    val tab: String,
    val trendingFilter: String,
    val appCategory: String,
    val liveFilter: String,
    val liveSearch: String?,
    /** The row or grid the remote was in, and the place in it; null when it was on a button. */
    val row: String?,
    val position: Int,
    /** When, on the clock that starts at switch-on: after a restart of the TV this place is no longer used. */
    val upMs: Long
) {
    fun toJson(): String = JSONObject().put("tab", tab).put("trending", trendingFilter).put("apps", appCategory).put("live", liveFilter)
        .put("search", liveSearch.orEmpty()).put("row", row.orEmpty()).put("pos", position).put("up", upMs).toString()

    /** Old places are not worth going back to: after a while the TV starts on For You. */
    fun isFresh(upNow: Long): Boolean = upNow - upMs in 0..KEEP_MS

    companion object {
        /** Longer than a film. */
        const val KEEP_MS = 4 * 3600_000L

        fun fromJson(s: String?): UiState? = try {
            if (s.isNullOrBlank()) null else JSONObject(s).let {
                UiState(
                    it.optString("tab"), it.optString("trending"), it.optString("apps"), it.optString("live"),
                    it.optString("search").ifBlank { null }, it.optString("row").ifBlank { null }, it.optInt("pos").coerceAtLeast(0), it.optLong("up")
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}
